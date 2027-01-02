#!/usr/bin/env python3
"""
CallShield Multi-Source Database Builder

Aggregates spam phone numbers from ALL available free public sources
and merges them into data/spam_numbers.json.

Sources:
  1. FTC Do Not Call API (api.ftc.gov) — DEMO_KEY, or FTC_API_KEY for a full window
  2. FCC Unwanted Calls Dataset (opendata.fcc.gov) — Socrata API, no key
  3. PhoneBlock.net community database — optional operator key for bulk
  4. Saracroche French telemarketing ranges — daily public JSON feed
  5. Nomorobo IRS callback-scam feed — optional carrier-authorized URL
  6. ToastedSpam US/Canada blocklist — HTTP-only, explicit opt-in
  7. Existing CallShield database — preserves community reports

Usage:
    python import_all_sources.py
    python import_all_sources.py --max 500000
    python import_all_sources.py --max 500000 --min-reports 2
"""

import csv
import hashlib
import io
import json
import re
import sys
import time
import argparse
import os
from datetime import datetime, timezone
from pathlib import Path
from collections import Counter
from phone_normalization import (
    normalize_nanp_number,
    validated_report_number,
)

from pipeline_io import atomic_write_json
from provider_lines import ProviderLinesError, load_provider_lines
from spam_shards import write_sharded_database
from source_registry import (
    attach_source_evidence,
    load_source_manifest,
    merge_evidence,
    refresh_evidence_expiry,
    source_evidence,
    source_snapshot,
)

try:
    import requests
except ImportError as exc:  # pragma: no cover - environment guard
    raise SystemExit(
        "requests is required. Install the pipeline dependencies: "
        "pip install -r scripts/requirements.txt"
    ) from exc

DATA_DIR = Path(__file__).parent.parent / "data"
DB_FILE = DATA_DIR / "spam_numbers.json"
SOURCE_MANIFEST_FILE = DATA_DIR / "source-manifest.json"
SOURCE_SNAPSHOT_FILE = DATA_DIR / "source-snapshot.json"
SOURCE_CURSOR_FILE = DATA_DIR / "source-cursors.json"
# Tracked, unlike the snapshot: the weekly liveness workflow reads it to tell
# when an upstream source has not been imported for longer than its manifest
# stale_after_days allows.
SOURCE_FRESHNESS_FILE = DATA_DIR / "source-freshness.json"
SOURCE_FRESHNESS_SCHEMA_VERSION = 2

PHONEBLOCK_BLOCKLIST_URL = "https://phoneblock.net/phoneblock/api/blocklist"
SARACROCHE_PREFIX_URL = "https://saracroche.org/api/v1/lists/french-list-arcep-operators"
PHONEBLOCK_MAX_LIMIT = 5000
NOMOROBO_MAX_RECORDS = 250000
FTC_PAGE_SIZE = 50
# api.ftc.gov gives the shared DEMO_KEY 10 requests a day (X-Ratelimit-Limit:
# 10, reset at 00:00 UTC). A run that asks for more never finishes, and a fetch
# that fails records nothing, so the freshness gate read FTC as never imported.
# Without a key of its own (FTC_API_KEY) a run stays inside that budget, with
# two requests to spare. FTC files thousands of complaints a day, far more than
# that budget, so a keyless run reads newest-first down to its cursor instead of
# resuming forward from it; resuming would fall further behind every day. What
# arrived between runs beyond the budget is skipped.
FTC_DEMO_KEY = "DEMO_KEY"
FTC_DEMO_KEY_REQUEST_BUDGET = 8
# A run stops once X-Ratelimit-Remaining says this many are left. DEMO_KEY's
# budget is shared with anything else on this address, and a key of its own
# has an hourly limit (api.data.gov gives new keys 1,000). A run that ran into
# a 429 instead recorded nothing and read as a failed import.
FTC_SPARE_REQUESTS = 2
# api.ftc.gov also limits pages per minute, and its headers never show it: on
# 2026-11-15 about half the pages of a keyed run sent 0.5s apart came back 429
# (Retry-After 25 to 59) while X-Ratelimit-Remaining still read 19,300. A page
# every 4 seconds, response time included, ran clean.
FTC_PAGE_INTERVAL = 3.0
# A key of its own reads forward from its cursor until the window is empty.
# Capped at 5,000 records, a run read about 14 hours of complaints (FTC
# publishes about 8,600 a day), so the cursor fell further behind every run:
# 2026-10-28, 10-29, 10-30 while the newest record stood at 11-12, and the
# liveness check flagged FTC as stale. This ceiling only bounds one run, at
# 5,000 requests. A run that reaches it keeps its place and the next resumes.
FTC_KEYED_MAX_RECORDS = 250_000
FTC_PROGRESS_EVERY = 10_000
# A month's backlog reads for hours, and until 2027-01-01 a run that was stopped
# part-way (the PC ran short of memory 83 minutes in) started over. Each piece
# is saved as it arrives, outside data/, and the next run reads on from the
# last one. None saves nothing.
FTC_PIECE_RECORDS = 5_000
FTC_PIECES_DIR: Path | None = (
    Path(os.environ.get("LOCALAPPDATA") or Path.home() / ".cache") / "CallShield" / "ftc-window"
)
# When api.ftc.gov still answers 429 after every retry, a longer wait usually
# clears it. The run gives up after this many waits with nothing read between.
FTC_PAUSE_SECONDS = 600
FTC_PAUSES = 3
FCC_PAGE_SIZE = 5000
SOURCE_CURSOR_SCHEMA_VERSION = 1
RETRYABLE_STATUS_CODES = {403, 429}
# A retry waits at least as long as the server's Retry-After asks, up to this.
MAX_RETRY_DELAY_SECONDS = 60


class SourceFetchResult(list[dict]):
    """List-compatible adapter result carrying a resumable high-water mark."""

    def __init__(
        self,
        entries: list[dict],
        *,
        cursor: dict[str, str] | None,
        complete: bool,
        error: str | None = None,
        records: int = 0,
    ) -> None:
        super().__init__(entries)
        self.cursor = cursor
        self.complete = complete
        self.error = error
        # How many records the source served, numbers that repeat included.
        self.records = records


def _cursor_key(timestamp: str, record_id: str) -> tuple[str, tuple[int, int | str]]:
    # Socrata ids are numbers. Compared as text, id 10000000 sorted before 9999999.
    rid = record_id or ""
    return timestamp or "", (0, int(rid)) if rid.isdigit() else (1, rid)


def _record_cursor(
    record: dict,
    *,
    timestamp_field: str,
) -> dict[str, str] | None:
    timestamp = str(record.get(timestamp_field, "") or "").strip()
    record_id = str(record.get("id", "") or "").strip()
    if not timestamp:
        return None
    try:
        parsed = datetime.fromisoformat(timestamp.replace("Z", "+00:00"))
    except ValueError:
        return None
    parsed = (parsed if parsed.tzinfo else parsed.replace(tzinfo=timezone.utc)).astimezone(timezone.utc)
    if parsed > datetime.now(timezone.utc):
        return None
    return {"timestamp": timestamp, "id": record_id}


def _valid_cursor(cursor: dict[str, str] | None) -> dict[str, str] | None:
    valid = _record_cursor(cursor, timestamp_field="timestamp") if cursor else None
    # The optional field names what the timestamp measures, so an old cursor on a
    # different field is never used to resume the new walk.
    if valid is not None and isinstance(cursor.get("field"), str):
        valid["field"] = cursor["field"]
    return valid


def _cursor_after(
    record: dict,
    cursor: dict[str, str] | None,
    *,
    timestamp_field: str,
) -> bool:
    candidate = _record_cursor(record, timestamp_field=timestamp_field)
    if candidate is None:
        return False
    if cursor is None:
        return True
    return _cursor_key(candidate["timestamp"], candidate["id"]) > _cursor_key(
        cursor.get("timestamp", ""),
        cursor.get("id", ""),
    )


def _max_cursor(
    records: list[dict],
    previous: dict[str, str] | None,
    *,
    timestamp_field: str,
) -> dict[str, str] | None:
    candidates = [
        candidate
        for record in records
        if (candidate := _record_cursor(record, timestamp_field=timestamp_field)) is not None
    ]
    if valid_previous := _valid_cursor(previous):
        candidates.append(valid_previous)
    return max(candidates, key=lambda item: _cursor_key(item["timestamp"], item["id"]), default=None)


def _get_with_backoff(
    url: str,
    *,
    params: dict | None = None,
    timeout: int,
    label: str,
    max_attempts: int = 4,
):
    """GET a public feed with bounded 403/429 backoff and no partial success."""

    for attempt in range(max_attempts):
        try:
            response = requests.get(url, params=params, timeout=timeout)
        except Exception as exc:
            return None, str(exc)
        if response.status_code not in RETRYABLE_STATUS_CODES:
            return response, None
        if attempt == max_attempts - 1:
            return None, f"{label} returned HTTP {response.status_code} after {max_attempts} attempts"
        retry_after = str((getattr(response, "headers", None) or {}).get("Retry-After", "")).strip()
        delay = min(
            MAX_RETRY_DELAY_SECONDS,
            max(5 * (2**attempt), int(retry_after) if retry_after.isdigit() else 0),
        )
        print(f"  {label} HTTP {response.status_code}; waiting {delay}s (retry {attempt + 1}/{max_attempts - 1})...")
        time.sleep(delay)
    return None, f"{label} request did not complete"


def load_source_cursors(path: Path = SOURCE_CURSOR_FILE) -> dict[str, dict[str, str]]:
    if not path.exists():
        return {}
    try:
        with path.open(encoding="utf-8") as cursor_file:
            payload = json.load(cursor_file)
        if payload.get("schema_version") != SOURCE_CURSOR_SCHEMA_VERSION:
            return {}
        sources = payload.get("sources", {})
        return {
            key: candidate
            for key, value in sources.items()
            if isinstance(key, str) and isinstance(value, dict)
            if (candidate := _valid_cursor(value)) is not None
        }
    except (OSError, ValueError, AttributeError):
        return {}


def save_source_cursors(
    cursors: dict[str, dict[str, str]],
    path: Path = SOURCE_CURSOR_FILE,
) -> None:
    atomic_write_json(
        path,
        {
            "schema_version": SOURCE_CURSOR_SCHEMA_VERSION,
            "sources": dict(sorted((key, candidate) for key, value in cursors.items() if (candidate := _valid_cursor(value)))),
        },
    )


def load_source_freshness(path: Path, field: str = "last_success") -> dict[str, str]:
    if not path.exists():
        return {}
    try:
        with path.open(encoding="utf-8") as freshness_file:
            payload = json.load(freshness_file)
        if payload.get("schema_version") not in (1, SOURCE_FRESHNESS_SCHEMA_VERSION):
            return {}
        return {
            key: value
            for key, value in payload.get(field, {}).items()
            if isinstance(key, str) and isinstance(value, str) and value.strip()
        }
    except (OSError, ValueError, AttributeError):
        return {}


def merge_source_freshness(previous: dict[str, str], source_stats: dict) -> dict[str, str]:
    """Each source's most recent successful import time.

    A source that was skipped or failed on this run keeps its earlier time: a
    run that did not fetch a source says nothing about how stale it is, and
    forgetting the time would make it look never imported.
    """
    merged = dict(previous)
    for source_id, stats in source_stats.items():
        success = stats.get("last_success_at") if isinstance(stats, dict) else None
        if isinstance(source_id, str) and isinstance(success, str) and success.strip():
            merged[source_id] = success
    return dict(sorted(merged.items()))


def merge_source_record_dates(previous: dict[str, str], source_stats: dict) -> dict[str, str]:
    merged = dict(previous)
    for source_id, stats in source_stats.items():
        record_date = stats.get("newest_record_date") if isinstance(stats, dict) else None
        if isinstance(source_id, str) and isinstance(record_date, str) and record_date > merged.get(source_id, ""):
            merged[source_id] = record_date
    return dict(sorted(merged.items()))


def save_source_freshness(
    last_success: dict[str, str], path: Path, newest_record_date: dict[str, str] | None = None
) -> None:
    atomic_write_json(
        path,
        {
            "schema_version": SOURCE_FRESHNESS_SCHEMA_VERSION,
            "last_success": dict(sorted(last_success.items())),
            "newest_record_date": dict(sorted((newest_record_date or {}).items())),
        },
    )


def _fetch_stats(result: SourceFetchResult, retrieved_at: str) -> dict:
    return {
        "status": "ok" if result.complete else "error",
        "accepted": len(result),
        "checksum": payload_checksum(result),
        "last_success_at": retrieved_at if result.complete else None,
        "last_failure_at": retrieved_at if not result.complete else None,
        "error": result.error,
        "cursor": result.cursor,
        "newest_record_date": result.cursor["timestamp"][:10] if result.complete and result.cursor else None,
    }


def payload_checksum(entries: list[dict]) -> str | None:
    """Return a stable checksum for the accepted adapter payload."""

    if not entries:
        return None
    encoded = json.dumps(entries, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


def normalize_phone(raw: str) -> str | None:
    return normalize_nanp_number(raw)


def normalize_external_phone(raw: str) -> str | None:
    """Normalize a source number without inventing a country code.

    US feeds commonly contain local 10-digit values, so ``normalize_phone``
    remains NANP-only for those sources.  Community feeds such as PhoneBlock
    publish explicit E.164 values; accepting those here lets the importer
    retain useful international evidence while still rejecting malformed
    numbers at the trust boundary.
    """
    value = str(raw or "").strip()
    if not value.startswith("+"):
        return normalize_phone(value)
    return validated_report_number(value)


# ── Source 1: FTC API ──────────────────────────────────────────────────
FTC_API_URL = "https://api.ftc.gov/v0/dnc-complaints"


def _failed_fetch(
    label: str,
    cursor: dict[str, str] | None,
    error: str,
) -> SourceFetchResult:
    print(f"  {label} unavailable; preserving the previous cursor ({error})")
    return SourceFetchResult([], cursor=cursor, complete=False, error=error)


def ftc_api_key() -> str:
    """The FTC_API_KEY environment variable, or api.data.gov's shared DEMO_KEY."""

    return os.environ.get("FTC_API_KEY", "").strip() or FTC_DEMO_KEY


def fetch_ftc(
    max_records: int = FTC_KEYED_MAX_RECORDS,
    cursor: dict[str, str] | None = None,
    api_key: str | None = None,
) -> SourceFetchResult:
    """Fetch a bounded FTC window and return a commit-safe high-water mark."""

    print("\n[FTC Do Not Call API]")
    key = api_key or ftc_api_key()
    if key == FTC_DEMO_KEY:
        budget = FTC_DEMO_KEY_REQUEST_BUDGET * FTC_PAGE_SIZE
        if max_records > budget:
            print(
                f"  DEMO_KEY allows 10 requests a day; using {FTC_DEMO_KEY_REQUEST_BUDGET} to fetch "
                f"{budget:,} records this run (set FTC_API_KEY for more)"
            )
            max_records = budget
    numbers: dict[str, dict] = {}
    cursor_records: list[dict] = []
    offset = 0
    records_fetched = 0
    previous_cursor = _valid_cursor(cursor)
    newest_first = previous_cursor is None or key == FTC_DEMO_KEY
    stop_error = None
    now = datetime.now(timezone.utc).replace(microsecond=0).isoformat()

    while records_fetched < max_records:
        page_size = min(FTC_PAGE_SIZE, max_records - records_fetched)
        params = {
            "api_key": key,
            "items_per_page": page_size,
            "offset": offset,
            "sort_order": "desc" if newest_first else "asc",
        }
        if previous_cursor:
            # The FTC API requires the two date filters together. Keep the
            # lower bound inclusive and filter the exact high-water tuple
            # locally so records sharing a timestamp are not lost.
            params["created_date_from"] = f'"{previous_cursor["timestamp"]}"'
            params["created_date_to"] = f'"{now}"'

        response, failure = _get_with_backoff(
            FTC_API_URL,
            params=params,
            timeout=30,
            label="FTC",
        )
        records = []
        if response is not None:
            try:
                response.raise_for_status()
                payload = response.json()
                records = payload.get("data", [])
                if not isinstance(records, list):
                    raise ValueError("FTC response data is not an array")
            except Exception as exc:
                failure = str(exc)
        elif not failure:
            failure = "request failed"
        if failure:
            # Read oldest-first, every record already in hand is older than the
            # page that failed, so keeping them and moving the cursor skips
            # nothing. A newest-first read leaves a gap behind it and keeps none.
            if newest_first or not records_fetched:
                return _failed_fetch("FTC", previous_cursor, failure)
            print(f"  FTC stopped after {records_fetched:,} records ({failure}); keeping them, the next run resumes from here")
            stop_error = failure
            break
        if not records:
            break

        records_fetched += len(records)
        for record in records:
            attrs = record.get("attributes", {}) or {}
            if not isinstance(attrs, dict):
                attrs = {}
            cursor_record = {
                "id": str(record.get("id", "") or ""),
                "created-date": str(attrs.get("created-date", "") or ""),
            }
            if not _cursor_after(
                cursor_record,
                previous_cursor,
                timestamp_field="created-date",
            ):
                continue
            if cursor_record.get("created-date"):
                cursor_records.append(cursor_record)

            phone = attrs.get("company-phone-number", "")
            normalized = normalize_external_phone(phone)
            if not normalized:
                continue

            subject = str(attrs.get("subject", "") or "").strip()
            is_robo = (
                str(attrs.get("recorded-message-or-robocall", "") or "").upper() == "Y"
                or str(attrs.get("is-robocall", "") or "").lower() in {"y", "yes", "true", "1"}
            )
            created_raw = str(attrs.get("created-date", "") or "")
            created = created_raw[:10]
            if not created:
                created = datetime.now(timezone.utc).strftime("%Y-%m-%d")
            description = f"FTC caller ID: {subject}" if subject else "FTC caller-ID complaint"
            if normalized in numbers:
                numbers[normalized]["reports"] += 1
                numbers[normalized]["first_seen"] = min(numbers[normalized]["first_seen"], created)
                numbers[normalized]["last_seen"] = max(numbers[normalized]["last_seen"], created)
                if description not in numbers[normalized]["description"]:
                    numbers[normalized]["description"] += f"; {description}"
            else:
                numbers[normalized] = {
                    "number": normalized,
                    "type": "robocall" if is_robo else "telemarketer",
                    "reports": 1,
                    "first_seen": created,
                    "last_seen": created,
                    "description": description,
                    "complaint_role": "caller_id",
                    "spoof_signal": "unverified_originating_number",
                }

        offset += len(records)
        if len(records) < page_size:
            break
        if records_fetched >= max_records:
            if not newest_first:
                print(
                    f"  Stopped at the {max_records:,}-record ceiling before the window was empty; "
                    "the next run resumes from here"
                )
            break
        remaining = str((getattr(response, "headers", None) or {}).get("X-Ratelimit-Remaining", "")).strip()
        if remaining.isdigit() and int(remaining) <= FTC_SPARE_REQUESTS:
            label = "DEMO_KEY" if key == FTC_DEMO_KEY else "The FTC key"
            print(f"  {label} has {remaining} requests left; stopping at {records_fetched:,} records")
            break
        if records_fetched % FTC_PROGRESS_EVERY < len(records):
            print(f"  ...{records_fetched:,} records read")
        time.sleep(FTC_PAGE_INTERVAL)

    next_cursor = _max_cursor(
        cursor_records,
        previous_cursor,
        timestamp_field="created-date",
    )
    print(f"  Fetched {len(numbers):,} unique numbers ({records_fetched:,} records)")
    return SourceFetchResult(
        list(numbers.values()),
        cursor=next_cursor,
        complete=True,
        error=stop_error,
        records=records_fetched,
    )


def _add_complaints(rows: dict[str, dict], more: list[dict]) -> None:
    """Add a later piece's numbers to the ones in hand, in place."""

    for row in more:
        have = rows.get(row["number"])
        if have is None:
            rows[row["number"]] = dict(row)
            continue
        have["reports"] += row["reports"]
        have["first_seen"] = min(have["first_seen"], row["first_seen"])
        have["last_seen"] = max(have["last_seen"], row["last_seen"])
        for part in row["description"].split("; "):
            if part not in have["description"]:
                have["description"] += f"; {part}"


def _saved_ftc_pieces(folder: Path, cursor: dict[str, str]) -> list[dict]:
    """The saved pieces that follow on from cursor, oldest first. Any others are deleted."""

    pieces: list[dict] = []
    for path in sorted(folder.glob("piece-*.json")):
        try:
            piece = json.loads(path.read_text(encoding="utf-8"))
            follows = piece["from"] == cursor and isinstance(piece["numbers"], list)
            reached = _valid_cursor(piece["cursor"])
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            follows, reached = False, None
        if not follows or reached is None:
            path.unlink(missing_ok=True)
            continue
        pieces.append(piece)
        cursor = reached
    return pieces


def fetch_ftc_window(
    max_records: int = FTC_KEYED_MAX_RECORDS,
    cursor: dict[str, str] | None = None,
) -> SourceFetchResult:
    """fetch_ftc, with every 5,000 records saved as they arrive.

    The pieces follow on from the stored cursor, so they're used until an
    import that finished has moved it past them.
    """

    at = _valid_cursor(cursor)
    if FTC_PIECES_DIR is None or at is None or ftc_api_key() == FTC_DEMO_KEY:
        return fetch_ftc(max_records=max_records, cursor=cursor)
    rows: dict[str, dict] = {}
    pieces = _saved_ftc_pieces(FTC_PIECES_DIR, at)
    for piece in pieces:
        _add_complaints(rows, piece["numbers"])
        at = _valid_cursor(piece["cursor"])
    if pieces:
        print(f"\n  {len(pieces)} saved FTC pieces read up to {at['timestamp']}; reading on from there")
    saved = len(pieces)
    left = max_records
    pauses = 0
    while left > 0:
        size = min(FTC_PIECE_RECORDS, left)
        got = fetch_ftc(max_records=size, cursor=at)
        left -= got.records
        moved = got.cursor is not None and got.cursor != at
        if moved:
            saved += 1
            atomic_write_json(
                FTC_PIECES_DIR / f"piece-{saved:04d}.json",
                {"from": at, "cursor": got.cursor, "numbers": list(got)},
                indent=0,
            )
            _add_complaints(rows, got)
            at = got.cursor
            pauses = 0
        if got.error and "429" in got.error and pauses < FTC_PAUSES:
            pauses += 1
            print(f"  FTC asked for a longer pause; waiting {FTC_PAUSE_SECONDS // 60} minutes")
            time.sleep(FTC_PAUSE_SECONDS)
            continue
        if got.error or got.records < size:
            break
        time.sleep(FTC_PAGE_INTERVAL)
    if not saved:
        return got
    print(f"  The FTC window holds {len(rows):,} unique numbers and ends at {at['timestamp']}")
    return SourceFetchResult(list(rows.values()), cursor=at, complete=True, error=got.error, records=max_records - left)


# ── Source 2: FCC Unwanted Calls (Socrata) ─────────────────────────────
FCC_API_URL = "https://opendata.fcc.gov/resource/vakf-fz8e.json"
# FCC publishes daily batches whose issue dates reach back months or years, and
# some rows carry typo dates in the future. A high-water mark on issue_date
# skipped every later batch dated below it (all 535 rows of the 2026-09-26
# batch), so the cursor tracks when a row landed in the dataset instead.
FCC_CURSOR_FIELD = ":created_at"


def later_cursor(stored: dict[str, str] | None, read: dict[str, str]) -> dict[str, str]:
    """The one further along, so a read that started back at the FTC's day never moves a cursor back."""

    kept = _valid_cursor(stored)
    if kept is None or kept.get("field") != read.get("field"):
        return read
    return max(kept, read, key=lambda item: _cursor_key(item["timestamp"], item["id"]))


def fcc_start_cursor(cursors: dict[str, dict[str, str]]) -> dict[str, str] | None:
    """Where the FCC read starts: its own cursor, or the FTC's day when that is older.

    A new number is added only when both agencies' complaints about it arrive in
    the same run. With the FTC a month behind and the FCC read on from its own
    cursor, the FCC half of that month was never in hand and its numbers were
    dropped. Reading FCC rows a second time changes nothing: counts keep the
    larger value.
    """

    fcc = _valid_cursor(cursors.get("fcc_complaints"))
    ftc = _valid_cursor(cursors.get("ftc_complaints"))
    if fcc is None or ftc is None or fcc.get("field") != FCC_CURSOR_FIELD:
        return cursors.get("fcc_complaints")
    ftc_day = ftc["timestamp"][:10]
    if ftc_day >= fcc["timestamp"][:10]:
        return fcc
    return {"timestamp": f"{ftc_day}T00:00:00.000Z", "id": "0", "field": FCC_CURSOR_FIELD}


def fetch_fcc(
    max_records: int = 50000,
    cursor: dict[str, str] | None = None,
) -> SourceFetchResult:
    """Fetch a bounded Socrata window while retaining both phone roles."""

    print("\n[FCC Unwanted Calls Dataset]")
    numbers: dict[tuple[str, str, str], dict] = {}
    cursor_records: list[dict] = []
    offset = 0
    records_fetched = 0
    previous = _valid_cursor(cursor)
    # A cursor from before the switch to :created_at measured issue_date and can't
    # resume this walk; start again from the newest rows instead.
    previous_cursor = previous if previous and previous.get("field") == FCC_CURSOR_FIELD else None
    upper_bound = datetime.now(timezone.utc).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%S")

    while records_fetched < max_records:
        batch = min(FCC_PAGE_SIZE, max_records - records_fetched)
        params = {
            "$select": f"*, {FCC_CURSOR_FIELD}",
            "$limit": batch,
            "$offset": offset,
            "$order": f"{FCC_CURSOR_FIELD} ASC, id ASC" if previous_cursor else f"{FCC_CURSOR_FIELD} DESC, id DESC",
            "$where": f"issue_date IS NOT NULL AND {FCC_CURSOR_FIELD} <= '{upper_bound}'",
        }
        if previous_cursor:
            # SoQL compares floating timestamps: drop the trailing Z.
            since = previous_cursor["timestamp"].removesuffix("Z")
            params["$where"] += f" AND {FCC_CURSOR_FIELD} >= '{since}'"

        response, error = _get_with_backoff(
            FCC_API_URL,
            params=params,
            timeout=60,
            label="FCC",
        )
        if response is None:
            return _failed_fetch("FCC", previous_cursor, error or "request failed")
        try:
            response.raise_for_status()
            records = response.json()
            if not isinstance(records, list):
                raise ValueError("FCC response is not an array")
        except Exception as exc:
            return _failed_fetch("FCC", previous_cursor, str(exc))
        if not records:
            break

        records_fetched += len(records)
        for record in records:
            record = record if isinstance(record, dict) else {}
            cursor_record = {
                "id": str(record.get("id", "") or ""),
                FCC_CURSOR_FIELD: str(record.get(FCC_CURSOR_FIELD, "") or ""),
            }
            if not _cursor_after(cursor_record, previous_cursor, timestamp_field=FCC_CURSOR_FIELD):
                continue
            cursor_records.append(cursor_record)
            # The issue date only decides whether a row is accepted: a missing or
            # future (typo) date is refused but no longer moves the cursor.
            issue_date_row = {"id": cursor_record["id"], "issue_date": str(record.get("issue_date", "") or "")}
            if _record_cursor(issue_date_row, timestamp_field="issue_date") is None:
                continue

            issue = str(record.get("issue", "Unwanted Calls") or "Unwanted Calls").strip()
            call_type = str(
                record.get("type_of_call_or_messge", record.get("type_of_call_or_message", "")) or ""
            ).strip()
            issue_context = " ".join(part for part in (issue, call_type) if part)
            issue_lower = issue_context.lower()
            date = str(record.get("issue_date", "") or "")[:10]
            if not date:
                date = datetime.now(timezone.utc).strftime("%Y-%m-%d")
            explicit_spoof = "spoof" in issue_lower

            spam_type = "robocall"
            if "telemarket" in issue_lower:
                spam_type = "telemarketer"
            elif "text" in issue_lower or "sms" in issue_lower:
                spam_type = "sms_spam"

            for field, role, default_signal, report_weight in (
                ("caller_id_number", "caller_id", "unverified_caller_id", 1),
                ("advertiser_business_phone_number", "callback_business", "callback_number_only", 0),
            ):
                normalized = normalize_external_phone(record.get(field, ""))
                if not normalized:
                    continue
                spoof_signal = "explicit_spoof_claim" if role == "caller_id" and explicit_spoof else default_signal
                effective_weight = 0 if spoof_signal == "explicit_spoof_claim" else report_weight
                key = (normalized, role, spoof_signal)
                description = f"FCC {role}: {issue or 'Unwanted Calls'}"
                if call_type:
                    description += f" ({call_type})"
                current = numbers.get(key)
                if current is None:
                    numbers[key] = {
                        "number": normalized,
                        "type": spam_type,
                        "reports": effective_weight,
                        "first_seen": date,
                        "last_seen": date,
                        "description": description,
                        "complaint_role": role,
                        "spoof_signal": spoof_signal,
                    }
                else:
                    current["reports"] += effective_weight
                    current["first_seen"] = min(current["first_seen"], date)
                    current["last_seen"] = max(current["last_seen"], date)
                    if description not in current["description"]:
                        current["description"] += f"; {description}"

        offset += len(records)
        if len(records) < batch:
            break
        if records_fetched >= max_records:
            break
        print(f"  {offset:,} records processed, {len(numbers):,} role-separated entries...")
        time.sleep(0.3)

    next_cursor = _max_cursor(
        cursor_records,
        previous_cursor,
        timestamp_field=FCC_CURSOR_FIELD,
    )
    if next_cursor is not None:
        next_cursor["field"] = FCC_CURSOR_FIELD
    print(f"  Fetched {len(numbers):,} role-separated entries ({records_fetched:,} records)")
    return SourceFetchResult(
        list(numbers.values()),
        cursor=next_cursor,
        complete=True,
    )


# ── Source 3: Nomorobo IRS callback-scam feed ─────────────────────────
def fetch_nomorobo_irs(
    feed_url: str | None = None,
    api_token: str | None = None,
    max_records: int = NOMOROBO_MAX_RECORDS,
) -> list[dict]:
    """Import a carrier-authorized Nomorobo IRS CSV feed when configured.

    Nomorobo distributes this callback-scam feed to approved carriers. The
    importer deliberately does not guess or scrape a private URL: operators
    pass the URL they received from Nomorobo, and an optional bearer token is
    read from the environment/CLI. A non-HTTPS URL is rejected because this
    data becomes a shipped hard-block list.
    """
    print("\n[Nomorobo IRS callback-scam feed]")
    if not feed_url:
        print("  Disabled (set --nomorobo-irs-url or NOMOROBO_IRS_FEED_URL)")
        return []
    if not feed_url.lower().startswith("https://"):
        print("  Skipped: Nomorobo feed URL must use HTTPS")
        return []

    headers = {"Accept": "text/csv, text/plain"}
    if api_token:
        headers["Authorization"] = f"Bearer {api_token}"
    try:
        response = requests.get(feed_url, headers=headers, timeout=90)
        if response.status_code in (401, 403):
            print("  Feed authorization rejected; skipped")
            return []
        response.raise_for_status()
        body = response.text
    except Exception as exc:
        print(f"  Error: {exc}")
        return []

    today = datetime.now().strftime("%Y-%m-%d")
    numbers = {}
    for row_index, row in enumerate(csv.reader(io.StringIO(body))):
        if row_index >= max_records:
            break
        # The IRS export has changed column names over time. Identify the
        # first plausible phone cell rather than depending on one schema.
        candidate = None
        for cell in row:
            value = str(cell or "").strip()
            if not value or not (value.startswith("+") or any(ch.isdigit() for ch in value)):
                continue
            normalized = normalize_external_phone(value)
            if normalized:
                candidate = normalized
                break
        if not candidate:
            continue
        description = "Nomorobo IRS callback-scam feed"
        row_text = " ".join(str(cell).lower() for cell in row)
        spam_type = "scam" if any(word in row_text for word in ("scam", "fraud", "irs")) else "robocall"
        if candidate in numbers:
            numbers[candidate]["reports"] += 1
            numbers[candidate]["last_seen"] = today
        else:
            numbers[candidate] = {
                "number": candidate,
                "type": spam_type,
                "reports": 3,
                "first_seen": today,
                "last_seen": today,
                "description": description,
            }

    print(f"  Fetched {len(numbers):,} numbers")
    return list(numbers.values())


# ── Source 3: PhoneBlock.net ───────────────────────────────────────────
def fetch_phoneblock(limit: int = 0, api_key: str | None = None) -> list[dict]:
    """Fetch PhoneBlock's public bulk list when the operator has access.

    PhoneBlock documents a versioned bulk endpoint, but current deployments
    require an API key/account for the download even though per-number lookups
    remain public.  Keep this source optional and fail closed on 401/403 so a
    scheduled import never replaces a healthy database with an empty snapshot.
    """
    print("\n[PhoneBlock.net Community Database]")
    if limit <= 0:
        print("  Bulk download disabled (use --phoneblock-limit to opt in)")
        print("  Per-number lookup remains available in-app without a bulk key")
        return []

    bounded_limit = min(limit, PHONEBLOCK_MAX_LIMIT)
    params = {"limit": bounded_limit}
    headers = {"Accept": "application/json"}
    if api_key:
        headers["Authorization"] = f"Bearer {api_key}"
    try:
        response = requests.get(
            PHONEBLOCK_BLOCKLIST_URL,
            params=params,
            headers=headers,
            timeout=60,
        )
        if response.status_code in (401, 403):
            print("  Bulk download requires PhoneBlock credentials; skipped")
            return []
        response.raise_for_status()
        payload = response.json()
    except Exception as exc:
        print(f"  Error: {exc}")
        return []

    rows = payload.get("numbers", []) if isinstance(payload, dict) else None
    if not isinstance(rows, list):
        print("  Error: response has no numbers array")
        return []

    numbers = {}
    for row in rows:
        if not isinstance(row, dict):
            continue
        normalized = normalize_external_phone(row.get("phone", ""))
        try:
            votes = int(row.get("votes", 0) or 0)
        except (TypeError, ValueError, OverflowError):
            continue
        if not normalized or votes <= 0:
            continue
        rating = str(row.get("rating", "unknown"))
        spam_type = "scam" if rating in {"G_FRAUD", "F_GAMBLE"} else "telemarketer"
        activity = row.get("lastActivity")
        date = datetime.now().strftime("%Y-%m-%d")
        if activity:
            try:
                date = datetime.fromtimestamp(int(activity) / 1000).strftime("%Y-%m-%d")
            except (TypeError, ValueError, OSError):
                pass
        numbers[normalized] = {
            "number": normalized,
            "type": spam_type,
            "reports": votes,
            "first_seen": date,
            "last_seen": date,
            "description": f"PhoneBlock: {rating} ({votes} votes)",
        }

    print(
        f"  Fetched {len(numbers):,} numbers from version "
        f"{payload.get('version', 'unknown')}"
    )
    return list(numbers.values())


def is_valid_saracroche_prefix(prefix: str) -> bool:
    """Accept only French E.164 prefixes within the feed's country allocation."""

    return re.fullmatch(r"\+33[1-9][0-9]{2,12}", str(prefix).strip()) is not None


def fetch_saracroche_prefixes() -> SourceFetchResult:
    """Fetch Saracroche's daily French telemarketing range feed.

    The endpoint publishes wildcard patterns such as ``33162######``.  The
    Android database has a safe, length-independent prefix matcher, so we
    retain only the fixed portion (the part before ``#``) and add the leading
    ``+`` required by the feed schema.  The source is intentionally range-only
    here: expanding 17M covered numbers into exact rows would make the APK and
    sync payload needlessly huge.
    """
    print("\n[Saracroche France telemarketing prefixes]")
    response, error = _get_with_backoff(
        SARACROCHE_PREFIX_URL,
        timeout=60,
        label="Saracroche",
    )
    if response is None:
        return _failed_fetch("Saracroche", None, error or "request failed")
    try:
        response.raise_for_status()
        payload = response.json()
    except Exception as exc:
        print(f"  Error: {exc}")
        return _failed_fetch("Saracroche", None, str(exc))
    patterns = payload.get("patterns", [])
    if not isinstance(patterns, list):
        return _failed_fetch("Saracroche", None, "patterns is not an array")

    prefixes = {}
    for row in patterns:
        if not isinstance(row, dict):
            continue
        if str(row.get("action", "block")).lower() != "block":
            continue
        pattern = str(row.get("pattern", "")).strip()
        fixed = pattern.split("#", 1)[0]
        prefix = f"+{fixed}"
        if not fixed.isdigit() or not is_valid_saracroche_prefix(prefix):
            continue
        name = str(row.get("name", "French telemarketing range")).strip()
        prefixes[prefix] = {
            "prefix": prefix,
            "type": "telemarketer",
            "description": f"Saracroche: {name}",
        }

    print(
        f"  Fetched {len(prefixes):,} prefixes covering "
        f"{payload.get('blocked_numbers_count', 'unknown')} numbers "
        f"(version {payload.get('version', 'unknown')})"
    )
    return SourceFetchResult(
        list(prefixes.values()),
        cursor=None,
        complete=True,
    )


# ── Source 4: ToastedSpam (US/Canada curated plain-text blocklist) ────
def fetch_toastedspam(allow_insecure: bool = False) -> list[dict]:
    print("\n[ToastedSpam US/Canada Blocklist]")
    # toastedspam.com serves no TLS (verified 2026-07-30: https -> connection
    # failure). A cleartext fetch feeding elevated-confidence rows into the
    # shipped database is an on-path poisoning vector — every line an
    # attacker injects becomes a hard-blocked number on every device. Only
    # fetch when the operator explicitly opts in on a trusted network.
    if not allow_insecure:
        print("  Skipped: HTTP-only source (no TLS). Re-run with --allow-insecure-sources on a trusted network to include it.")
        return []
    try:
        resp = requests.get("http://www.toastedspam.com/deny", timeout=30)
        if resp.status_code != 200:
            print(f"  HTTP {resp.status_code}, skipping")
            return []
    except Exception as e:
        print(f"  Error: {e}")
        return []

    numbers = {}
    for line in resp.text.splitlines():
        line = line.strip()
        if not line or line.startswith('#') or line.startswith(';') or line.startswith('//'):
            continue
        normalized = normalize_phone(line)
        if normalized and normalized not in numbers:
            numbers[normalized] = {
                "number": normalized,
                "type": "robocall",
                "reports": 2,  # Curated list = elevated confidence
                "first_seen": datetime.now().strftime("%Y-%m-%d"),
                "last_seen": datetime.now().strftime("%Y-%m-%d"),
                "description": "ToastedSpam community blocklist",
            }

    print(f"  Fetched {len(numbers):,} numbers")
    return list(numbers.values())


COMPLAINT_SOURCE_IDS = {"ftc_complaints", "fcc_complaints"}


def complaint_is_corroborated(entry: dict) -> bool:
    """Require independent, non-spoof complaint evidence for new rows."""

    complaint_evidence = [
        item
        for item in entry.get("evidence", [])
        if item.get("source_id") in COMPLAINT_SOURCE_IDS
    ]
    if not complaint_evidence:
        return True
    source_ids = {item.get("source_id") for item in complaint_evidence}
    roles = {item.get("complaint_role") for item in complaint_evidence}
    if len(source_ids) < 2 or "caller_id" not in roles:
        return False
    # An explicit spoof claim is useful context, but cannot promote a row on
    # its own. A second, non-spoof signal may corroborate the same number.
    return any(item.get("spoof_signal") != "explicit_spoof_claim" for item in complaint_evidence)


def merge_into_database(
    all_numbers: list[dict],
    min_reports: int = 1,
    prefixes: list[dict] | None = None,
    source_names: set[str] | None = None,
    source_stats: dict[str, dict] | None = None,
    refresh_prefix_sources: set[str] | None = None,
    provider_lines: frozenset[str] = frozenset(),
):
    """Merge numbers. min_reports filters low-confidence single-source entries.

    A number in provider_lines (a hospital's or nursing home's main line) is
    left out whatever lists it, and taken out when it's already there.
    """
    if DB_FILE.exists():
        with open(DB_FILE) as f:
            db = json.load(f)
    else:
        db = {
            "version": 1,
            "updated": datetime.now().strftime("%Y-%m-%d"),
            "description": "CallShield community spam number database",
            "sources": ["ftc_complaints", "fcc_complaints", "phoneblock", "toastedspam", "community_reports"],
            "numbers": [],
            "prefixes": [],
        }

    manifest = load_source_manifest(SOURCE_MANIFEST_FILE)
    legacy_retrieved_at = f"{db.get('updated', datetime.now().strftime('%Y-%m-%d'))}T00:00:00+00:00"
    for row in db["numbers"]:
        if not row.get("evidence"):
            row["evidence"] = [source_evidence(manifest, "github_database", row, retrieved_at=legacy_retrieved_at)]
    # Rows stamped before a manifest lifetime changed take the new lifetime, so
    # none of them stops blocking on the old one.
    expiry_refreshed = refresh_evidence_expiry(db["numbers"], manifest) + refresh_evidence_expiry(
        db.get("prefixes", []), manifest
    )
    if expiry_refreshed:
        print(f"  Evidence expiry recomputed on {expiry_refreshed:,} rows")

    existing = {n["number"]: n for n in db["numbers"] if n["number"] not in provider_lines}
    providers_removed = len(db["numbers"]) - len(existing)
    providers_refused = sum(entry["number"] in provider_lines for entry in all_numbers)
    if providers_removed or providers_refused:
        print(f"  Hospital and nursing home lines: {providers_removed} removed, {providers_refused} refused")
    all_numbers = [entry for entry in all_numbers if entry["number"] not in provider_lines]
    # Snapshot the pre-merge keys so the min_reports filter below can be
    # scoped to newly-added entries only. Rows already in the shipped
    # database (community reports land at reports=1) must survive a rerun.
    pre_existing = set(existing)

    added = 0
    updated = 0
    for entry in all_numbers:
        num = entry["number"]
        if num in existing:
            # Snapshot semantics (max, not +=): reruns re-fetch overlapping
            # source windows, and accumulation inflates counts without bound —
            # see update_ftc.py merge_into_database for the full rationale.
            changed = False
            reports = max(existing[num].get("reports", 0), entry["reports"])
            if reports != existing[num].get("reports", 0):
                existing[num]["reports"] = reports
                changed = True
            if entry.get("last_seen", "") > existing[num].get("last_seen", ""):
                existing[num]["last_seen"] = entry["last_seen"]
                changed = True
            if entry.get("first_seen", "9999") < existing[num].get("first_seen", "9999"):
                existing[num]["first_seen"] = entry["first_seen"]
                changed = True
            merged_evidence = merge_evidence(existing[num].get("evidence"), entry.get("evidence"))
            if merged_evidence != existing[num].get("evidence", []):
                existing[num]["evidence"] = merged_evidence
                changed = True
            description = entry.get("description", "")
            if description and description not in existing[num].get("description", ""):
                existing[num]["description"] = (
                    f"{existing[num].get('description', '')}; {description}"
                ).strip("; ")
                changed = True
            if changed:
                updated += 1
        else:
            existing[num] = entry
            added += 1

    # Persist source evidence even when the data payload is unchanged. A
    # successful no-op import is still useful: it proves the feeds were
    # reachable and keeps freshness visible to release review tooling.
    # Both records sit beside DB_FILE, as the shards do, so a caller that
    # points DB_FILE at a scratch directory cannot overwrite the real ones.
    output_dir = DB_FILE.parent
    atomic_write_json(
        output_dir / SOURCE_SNAPSHOT_FILE.name,
        source_snapshot(manifest, source_stats or {}),
    )
    freshness_file = output_dir / SOURCE_FRESHNESS_FILE.name
    save_source_freshness(
        merge_source_freshness(load_source_freshness(freshness_file), source_stats or {}),
        freshness_file,
        merge_source_record_dates(
            load_source_freshness(freshness_file, "newest_record_date"), source_stats or {}
        ),
    )

    # Apply min_reports filter to NEWLY-ADDED entries only. Applying it to the
    # whole merged dict deleted every community-reported row (they are written
    # at reports=1 by merge_community_reports.py) on the documented no-flag
    # regen, because --min-reports defaults to 2.
    filtered = 0
    filtered_uncorroborated = 0
    before = len(existing)
    retained = {}
    for key, value in existing.items():
        if key in pre_existing:
            retained[key] = value
            continue
        if not complaint_is_corroborated(value):
            filtered_uncorroborated += 1
            continue
        if value.get("reports", 0) < min_reports:
            continue
        retained[key] = value
    existing = retained
    filtered = before - len(existing)
    if filtered:
        print(
            f"  Filtered {filtered:,} new entries below min_reports={min_reports} "
            f"or without independent complaint corroboration "
            f"({filtered_uncorroborated:,} uncorroborated)"
        )

    existing_prefixes = {p["prefix"]: p for p in db.get("prefixes", []) if p.get("prefix")}
    prefix_added = 0
    prefix_updated = 0
    prefix_removed = 0
    incoming_prefixes = {}
    for entry in prefixes or []:
        entry_source_ids = {
            str(item.get("source_id", ""))
            for item in entry.get("evidence", [])
            if item.get("source_id")
        }
        prefix = entry.get("prefix", "")
        if not prefix:
            continue
        if "saracroche_prefixes" in entry_source_ids and not is_valid_saracroche_prefix(prefix):
            continue
        incoming_prefixes[prefix] = entry

    def prefix_source_ids(entry: dict) -> set[str]:
        source_ids = {
            str(item.get("source_id", ""))
            for item in entry.get("evidence", [])
            if item.get("source_id")
        }
        # Prefixes shipped before source evidence was added are still safely
        # attributable from their stable legacy description.
        if str(entry.get("description", "")).startswith("Saracroche:"):
            source_ids.add("saracroche_prefixes")
        return source_ids

    refreshable_sources = set(refresh_prefix_sources or {})
    if "saracroche_prefixes" in refreshable_sources and not incoming_prefixes:
        # An empty successful response is not enough evidence to erase a
        # regional blocklist; retain the last known good range set.
        refreshable_sources.remove("saracroche_prefixes")
    for prefix, entry in list(existing_prefixes.items()):
        if (
            "saracroche_prefixes" in refreshable_sources
            and "saracroche_prefixes" in prefix_source_ids(entry)
            and prefix not in incoming_prefixes
        ):
            del existing_prefixes[prefix]
            prefix_removed += 1

    for entry in incoming_prefixes.values():
        prefix = entry["prefix"]
        if prefix in existing_prefixes:
            before = existing_prefixes[prefix].copy()
            existing_prefixes[prefix].update(
                {
                    key: value
                    for key, value in entry.items()
                    if value not in (None, "")
                }
            )
            if existing_prefixes[prefix] != before:
                prefix_updated += 1
        else:
            existing_prefixes[prefix] = entry
            prefix_added += 1

    db["numbers"] = list(existing.values())
    db["prefixes"] = list(existing_prefixes.values())
    # Bump the published version only on a real change: the app re-downloads
    # the whole database whenever it moves.
    if (
        added == 0
        and updated == 0
        and providers_removed == 0
        and filtered == 0
        and prefix_added == 0
        and prefix_updated == 0
        and prefix_removed == 0
        and expiry_refreshed == 0
    ):
        write_sharded_database(db, DB_FILE.parent)
        print("No changes — database version left at", db.get("version", 0))
        return
    db["version"] = db.get("version", 0) + 1
    db["updated"] = datetime.now().strftime("%Y-%m-%d")
    db["sources"] = sorted(
        set(db.get("sources", []))
        | (source_names or {"ftc_complaints", "fcc_complaints", "toastedspam", "community_reports"})
    )
    db["numbers"].sort(key=lambda x: x.get("reports", 0), reverse=True)
    db["prefixes"].sort(key=lambda x: x.get("prefix", ""))

    atomic_write_json(DB_FILE, db)
    write_sharded_database(db, DB_FILE.parent)

    print(f"\n{'='*50}")
    print(f"Database updated:")
    # `added` counted every new number before the corroboration filter ran;
    # the 2026-09-25 run printed "Added: 294,619" while the total stood still.
    print(f"  Added:   {added - filtered:,}")
    print(f"  Updated: {updated:,}")
    print(f"  Prefixes added:   {prefix_added:,}")
    print(f"  Prefixes updated: {prefix_updated:,}")
    print(f"  Prefixes expired:  {prefix_removed:,}")
    print(f"  Total:   {len(db['numbers']):,}")
    print(f"  Size:    {DB_FILE.stat().st_size / 1024:.1f} KB")
    print(f"  Version: {db['version']}")

    types = Counter(n["type"] for n in db["numbers"])
    print(f"\nBy type:")
    for t, count in types.most_common():
        print(f"  {t}: {count:,}")

    print(f"\nTop 10:")
    for n in db["numbers"][:10]:
        print(f"  {n['number']} — {n['reports']} reports — {n['description'][:50]}")


def main():
    parser = argparse.ArgumentParser(description="Import spam numbers from all sources")
    parser.add_argument("--max", type=int, default=500000, help="Max records to fetch from FCC")
    parser.add_argument("--min-reports", type=int, default=2, help="Minimum reports to include a number (default: 2)")
    parser.add_argument(
        "--phoneblock-limit",
        type=int,
        default=0,
        help="Opt into PhoneBlock bulk download (1-5000; credentials may be required)",
    )
    parser.add_argument(
        "--phoneblock-api-key",
        default=None,
        help="Optional PhoneBlock API key (prefer PHONEBLOCK_API_KEY env var)",
    )
    parser.add_argument(
        "--include-saracroche",
        action="store_true",
        help="Import Saracroche's French telemarketing prefix feed (CC BY-NC-SA)",
    )
    parser.add_argument(
        "--nomorobo-irs-url",
        default=None,
        help="Carrier-authorized Nomorobo IRS CSV URL (prefer NOMOROBO_IRS_FEED_URL)",
    )
    parser.add_argument(
        "--nomorobo-irs-token",
        default=None,
        help="Optional bearer token for the Nomorobo IRS feed (prefer NOMOROBO_IRS_TOKEN)",
    )
    parser.add_argument(
        "--allow-insecure-sources",
        action="store_true",
        help="Include HTTP-only sources (ToastedSpam). Only use on a trusted network.",
    )
    args = parser.parse_args()

    print("=" * 50)
    print("CallShield Multi-Source Database Builder")
    print("=" * 50)

    # Before any source is read, so a stop here leaves every cursor where it was.
    try:
        provider_lines = load_provider_lines()
    except ProviderLinesError as error:
        raise SystemExit(f"ERROR: {error}") from error

    all_numbers = []
    source_stats: dict[str, dict] = {}
    manifest = load_source_manifest(SOURCE_MANIFEST_FILE)
    retrieved_at = datetime.now(timezone.utc).replace(microsecond=0).isoformat()

    # Source 1: FTC
    cursors = load_source_cursors()
    next_cursors = dict(cursors)

    ftc = fetch_ftc_window(
        max_records=min(args.max, FTC_KEYED_MAX_RECORDS),
        cursor=cursors.get("ftc_complaints"),
    )
    attach_source_evidence(ftc, manifest, "ftc_complaints", retrieved_at=retrieved_at)
    all_numbers.extend(ftc)
    source_stats["ftc_complaints"] = _fetch_stats(ftc, retrieved_at)

    # Source 2: FCC (biggest source — pull up to --max records)
    fcc = fetch_fcc(max_records=args.max, cursor=fcc_start_cursor(cursors))
    attach_source_evidence(fcc, manifest, "fcc_complaints", retrieved_at=retrieved_at)
    all_numbers.extend(fcc)
    source_stats["fcc_complaints"] = _fetch_stats(fcc, retrieved_at)
    if fcc.complete and fcc.cursor:
        next_cursors["fcc_complaints"] = later_cursor(cursors.get("fcc_complaints"), fcc.cursor)
    # A new number needs both agencies in one run, so without the FCC's half the
    # FTC window is read again next time instead of being passed over.
    if ftc.complete and ftc.cursor and fcc.complete:
        next_cursors["ftc_complaints"] = ftc.cursor

    # Source 3: PhoneBlock (per-number lookup — seed only, real-time in app)
    pb = fetch_phoneblock(
        limit=args.phoneblock_limit,
        api_key=args.phoneblock_api_key or os.environ.get("PHONEBLOCK_API_KEY"),
    )
    attach_source_evidence(pb, manifest, "phoneblock_bulk", retrieved_at=retrieved_at)
    all_numbers.extend(pb)
    source_stats["phoneblock_bulk"] = {
        "status": "ok" if pb else "not_requested",
        "accepted": len(pb),
        "checksum": payload_checksum(pb),
        "last_success_at": retrieved_at if pb else None,
    }

    nomorobo = fetch_nomorobo_irs(
        feed_url=args.nomorobo_irs_url or os.environ.get("NOMOROBO_IRS_FEED_URL"),
        api_token=args.nomorobo_irs_token or os.environ.get("NOMOROBO_IRS_TOKEN"),
    )
    attach_source_evidence(nomorobo, manifest, "nomorobo_irs", retrieved_at=retrieved_at)
    all_numbers.extend(nomorobo)
    source_stats["nomorobo_irs"] = {
        "status": "ok" if nomorobo else "not_requested",
        "accepted": len(nomorobo),
        "checksum": payload_checksum(nomorobo),
        "last_success_at": retrieved_at if nomorobo else None,
    }

    if args.include_saracroche:
        saracroche_prefixes = fetch_saracroche_prefixes()
        attach_source_evidence(saracroche_prefixes, manifest, "saracroche_prefixes", retrieved_at=retrieved_at)
        source_stats["saracroche_prefixes"] = _fetch_stats(saracroche_prefixes, retrieved_at)
    else:
        saracroche_prefixes = SourceFetchResult([], cursor=None, complete=False)
        source_stats["saracroche_prefixes"] = {
            "status": "not_requested",
            "accepted": 0,
            "checksum": None,
            "last_success_at": None,
        }

    # Source 4: ToastedSpam
    ts = fetch_toastedspam(allow_insecure=args.allow_insecure_sources)
    attach_source_evidence(ts, manifest, "toastedspam", retrieved_at=retrieved_at)
    all_numbers.extend(ts)
    source_stats["toastedspam"] = {
        "status": "ok" if ts else "not_requested",
        "accepted": len(ts),
        "checksum": payload_checksum(ts),
        "last_success_at": retrieved_at if ts else None,
    }

    # Deduplicate across all sources (accumulate reports)
    deduped = {}
    for n in all_numbers:
        num = n["number"]
        if num in deduped:
            deduped[num]["reports"] += n["reports"]
            if n.get("first_seen", "") < deduped[num].get("first_seen", "9999"):
                deduped[num]["first_seen"] = n["first_seen"]
            if n.get("last_seen", "") > deduped[num].get("last_seen", ""):
                deduped[num]["last_seen"] = n["last_seen"]
            description = n.get("description", "")
            if description and description not in deduped[num].get("description", ""):
                deduped[num]["description"] = (
                    f"{deduped[num].get('description', '')}; {description}"
                ).strip("; ")
            deduped[num]["evidence"] = merge_evidence(deduped[num].get("evidence"), n.get("evidence"))
        else:
            deduped[num] = n

    print(f"\nTotal unique numbers from all sources: {len(deduped):,}")
    source_names = {
        "ftc_complaints",
        "fcc_complaints",
        "toastedspam",
        "community_reports",
    }
    if pb:
        source_names.add("phoneblock_bulk")
    if nomorobo:
        source_names.add("nomorobo_irs")
    if saracroche_prefixes:
        source_names.add("saracroche_prefixes")
    merge_into_database(
        list(deduped.values()),
        min_reports=args.min_reports,
        prefixes=saracroche_prefixes,
        source_names=source_names,
        source_stats=source_stats,
        refresh_prefix_sources={"saracroche_prefixes"}
        if args.include_saracroche and saracroche_prefixes.complete
        else set(),
        provider_lines=provider_lines,
    )
    save_source_cursors(next_cursors)
    print("\nDone! Commit and push to update the live database.")


if __name__ == "__main__":
    main()

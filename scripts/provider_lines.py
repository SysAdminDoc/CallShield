"""The main lines of US hospitals and nursing homes, which no CallShield feed may list.

Scammers put hospital numbers on their caller ID, people complain about the
number they saw, and the hospital's own line ends up in the complaint data. In
January 2027 the database held three hospitals and a nursing home that way, so
their calls never rang. A call about a relative has to ring.

Medicare publishes the main phone number of every hospital and nursing home it
pays. This module downloads both files and hands out their numbers; the import,
the merge and the hot list leave those numbers out on every run.

The files name no license, so nothing from them is committed. The copy sits in
this machine's own cache, outside the repository, and is fetched again after
REFRESH_DAYS. When that download fails the saved copy is used and its age is
printed. With no copy at all the caller stops, since a run that can't tell a
hospital from a robocaller must not publish new rows.
"""

from __future__ import annotations

import csv
import io
import json
import os
import urllib.parse
import urllib.request
from collections.abc import Callable
from datetime import datetime, timezone
from pathlib import Path

from phone_normalization import normalize_nanp_number
from pipeline_io import atomic_write_json

CATALOG_URL = "https://data.cms.gov/provider-data/api/1/metastore/schemas/dataset/items/"
CATALOG_HOST = "data.cms.gov"
PHONE_COLUMN = "Telephone Number"
# Dataset id, what it lists, and the fewest numbers a whole copy can hold. On
# 2027-01-01 they held 5,394 and 14,621; a file cut short must not pass as one.
DATASETS = (
    ("xubh-q36u", "hospitals", 4_000),
    ("4pq5-n9py", "nursing homes", 10_000),
)
# Medicare replaces the files about once a month.
REFRESH_DAYS = 7
MAX_FILE_BYTES = 64 * 1024 * 1024
TIMEOUT_SECONDS = 120

# A saved copy to use as it is, with no download. For tests.
COPY_ENV = "CALLSHIELD_PROVIDER_LINES_FILE"
CACHE_FILE = Path(os.environ.get("LOCALAPPDATA") or Path.home() / ".cache") / "CallShield" / "provider-lines.json"


class ProviderLinesError(RuntimeError):
    """No usable copy of the provider lines, so nothing new may be published."""


def _fetch(url: str) -> bytes:
    with urllib.request.urlopen(url, timeout=TIMEOUT_SECONDS) as response:
        body = response.read(MAX_FILE_BYTES + 1)
    if len(body) > MAX_FILE_BYTES:
        raise ValueError(f"{url} is over {MAX_FILE_BYTES:,} bytes")
    return body


def _file_url(catalog: bytes) -> str:
    """The CSV's address in a dataset's catalog entry. It changes with every release."""
    for item in json.loads(catalog).get("distribution") or []:
        url = str(item.get("downloadURL", ""))
        parts = urllib.parse.urlsplit(url)
        if parts.scheme == "https" and parts.hostname == CATALOG_HOST and parts.path.endswith(".csv"):
            return url
    raise ValueError(f"the catalog entry names no CSV on {CATALOG_HOST}")


def _numbers(csv_bytes: bytes, what: str, fewest: int) -> set[str]:
    rows = csv.DictReader(io.StringIO(csv_bytes.decode("utf-8-sig", "replace")))
    if PHONE_COLUMN not in (rows.fieldnames or []):
        raise ValueError(f"the {what} file has no {PHONE_COLUMN!r} column")
    numbers = {number for row in rows if (number := normalize_nanp_number(row[PHONE_COLUMN] or ""))}
    if len(numbers) < fewest:
        raise ValueError(f"the {what} file holds {len(numbers):,} numbers, fewer than {fewest:,}")
    return numbers


def _read_copy(path: Path) -> tuple[frozenset[str], datetime] | None:
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
        numbers = frozenset(number for number in payload["numbers"] if isinstance(number, str))
        fetched_at = datetime.fromisoformat(payload["fetched_at"]).astimezone(timezone.utc)
    except (OSError, ValueError, KeyError, TypeError):
        return None
    return (numbers, fetched_at) if numbers else None


def load_provider_lines(
    *,
    cache_file: Path | None = None,
    fetch: Callable[[str], bytes] = _fetch,
    now: datetime | None = None,
) -> frozenset[str]:
    """Every hospital and nursing home line, in E.164. Raises ProviderLinesError when there's no copy to go by."""
    fixed = os.environ.get(COPY_ENV) if cache_file is None else None
    path = Path(fixed) if fixed else cache_file or CACHE_FILE
    saved = _read_copy(path)
    if fixed:
        if saved is None:
            raise ProviderLinesError(f"{path} is no copy of the hospital and nursing home lines")
        return saved[0]

    now = now or datetime.now(timezone.utc)
    age = (now - saved[1]).days if saved else None
    if saved and 0 <= age < REFRESH_DAYS:
        return saved[0]
    try:
        numbers: set[str] = set()
        for dataset, what, fewest in DATASETS:
            numbers |= _numbers(fetch(_file_url(fetch(CATALOG_URL + dataset))), what, fewest)
    except (OSError, ValueError, AttributeError) as error:
        if saved is None:
            raise ProviderLinesError(
                f"Medicare's hospital and nursing home lines couldn't be downloaded ({error}) and there is no saved "
                f"copy in {path}. Nothing new is published without them"
            ) from error
        print(
            f"Medicare's hospital and nursing home lines couldn't be downloaded ({error}). "
            f"Using the copy from {saved[1].date().isoformat()}, {age} day(s) old."
        )
        return saved[0]
    atomic_write_json(
        path,
        {"fetched_at": now.replace(microsecond=0).isoformat(), "numbers": sorted(numbers)},
        indent=0,
    )
    print(f"Downloaded {len(numbers):,} hospital and nursing home lines from Medicare.")
    return frozenset(numbers)

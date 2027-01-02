#!/usr/bin/env python3
"""
CallShield Hot List Generator

Generates data/hot_numbers.json — a lightweight list of the top numbers
reported by the community in the last 24 hours. The Android app syncs
this every 30 minutes so users get protection against trending spam numbers
hours before the nightly full-database merge.

Run locally BEFORE merge_community_reports.py — the merge deletes the pending
report files this generator reads. See data/README.md for the regen sequence.
Sealed reports are opened with the private key (--seal-key, see report_seal.py).
"""

import argparse
import json
import os
import sys
from datetime import datetime, timezone, timedelta
from pathlib import Path
from phone_normalization import bare_digit_misreading, validated_report_number

from pipeline_io import (
    FeedCollapseError,
    atomic_write_json,
    ensure_feed_not_collapsed,
    published_clear_flag,
    parse_cleared_feeds,
    report_queue_digest,
)
from provider_lines import ProviderLinesError, load_provider_lines
from report_dedup import (
    BURST_DUPLICATE_SECONDS,
    MAX_DEVICES_PER_GROUP,
    busiest_day_reporters,
    counted_reporter,
    find_burst_duplicates,
    find_resent_reports,
    parse_reported_at,
    reporter_day_key,
    validated_report_id,
)
from report_holds import HELD_NUMBERS_FILENAME, flood_candidates, flood_report, load_held_numbers, reporter_day
from report_seal import DEFAULT_PRIVATE_KEY, KEY_ENV, ReportOpener, SealError

REPO_DATA_DIR = Path(__file__).parent.parent / "data"
DATA_DIR = Path(os.environ.get("CALLSHIELD_DATA_DIR", REPO_DATA_DIR))
REPORTS_DIR = Path(os.environ.get("CALLSHIELD_REPORTS_DIR", DATA_DIR / "reports"))
DB_FILE = DATA_DIR / "spam_numbers.json"
HOT_LIST_FILE = DATA_DIR / "hot_numbers.json"
HOT_RANGES_FILE = DATA_DIR / "hot_ranges.json"

HOT_LIST_SIZE = 500
HOT_WINDOW_HOURS = 24
MIN_REPORTS_HOT = 4
MIN_REPORTERS_HOT = 3
MIN_REPORT_SPAN_MINUTES = 120
CAMPAIGN_THRESHOLD = 4
CAMPAIGN_REPORTS_PER_NUMBER = 5
CAMPAIGN_REPORTERS_PER_NUMBER = 4
CAMPAIGN_MIN_UNION_REPORTERS = 6
CAMPAIGN_MIN_SPAN_MINUTES = 240
MAX_NEW_CAMPAIGN_RANGES = 5



def current_time_utc() -> datetime:
    override = os.environ.get("CALLSHIELD_NOW")
    if override:
        # A fixed clock is for tests. Devices refuse a feed stamped older than
        # the one they hold, so a publish carrying a past value is refused as
        # a replay, and a future one blocks every genuine feed until it passes.
        if DATA_DIR.resolve() == REPO_DATA_DIR.resolve():
            raise SystemExit(
                "CALLSHIELD_NOW is for tests. Unset it, or point CALLSHIELD_DATA_DIR at a scratch directory."
            )
        return datetime.fromisoformat(override.replace("Z", "+00:00")).astimezone(timezone.utc)
    return datetime.now(timezone.utc)


def npanxx_of(number: str) -> str:
    """Return the NPA-NXX of a NANP number, or '' for non-NANP input.

    Only +1 numbers have an NPA-NXX. Taking "the first 6 digits" of an
    international number would key the range on its country-code digits —
    inert against the actual foreign campaign (the app matches on
    last-10-digits-first-6) AND colliding with a real US exchange, so three
    hot +44 303 1xx numbers would have flagged every legit caller in
    443-031 (Maryland)."""
    digits = "".join(ch for ch in number if "0" <= ch <= "9")
    if digits.startswith('1') and len(digits) == 11:
        digits = digits[1:]
    elif len(digits) != 10:
        return ""
    return digits[:6] if len(digits) >= 6 else ""


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--allow-collapse",
        action="store_true",
        help="publish a smaller/empty feed after verifying the source or an intentional clear",
    )
    parser.add_argument(
        "--cleared",
        metavar="FEEDS",
        help=(
            "comma-separated feeds whose emptiness is deliberate (numbers, ranges). "
            "Only these are published with cleared=true, which tells every device to "
            "drop its local rows for that feed. An empty feed not named here is "
            "refused unless the feed it replaces was already cleared, because phones "
            "treat an empty feed without cleared=true as an outage."
        ),
    )
    parser.add_argument(
        "--allow-floods",
        action="store_true",
        help="publish even when the flood check lists numbers that aren't held, once a review found real reporters",
    )
    parser.add_argument(
        "--seal-key",
        metavar="PATH",
        help=f"the private key that opens sealed reports (default: {KEY_ENV}, else {DEFAULT_PRIVATE_KEY})",
    )
    args = parser.parse_args(argv)
    try:
        cleared_feeds = parse_cleared_feeds(args.cleared, known=frozenset({"numbers", "ranges"}))
    except ValueError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    print("=== CallShield Hot List Generator ===\n")

    now = current_time_utc()
    cutoff = now - timedelta(hours=HOT_WINDOW_HOURS)
    input_report_digest = report_queue_digest(REPORTS_DIR)

    # ── Tally reports from pending report files ────────────────────────
    # Collected first, then collapsed, because near-simultaneous duplicates have
    # to be recognised against the other reports for the same number rather than
    # in file-glob order.
    pending: list[tuple[str, datetime, str, str, str, tuple[str, str]]] = []
    report_ids: list[tuple[str, datetime, str]] = []
    # Read before the queue, so a hold file that doesn't check out stops the
    # run instead of being skipped like one unreadable report.
    held_numbers = load_held_numbers(DATA_DIR, now.date().isoformat())
    held_reports = 0
    # A hospital's or nursing home's main line never trends, however many report it.
    try:
        provider_lines = load_provider_lines()
    except ProviderLinesError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    provider_reports = 0
    # Every queued report, any vote or age, for the flood check below.
    flood_pairs: list[tuple[str, tuple | None]] = []

    opener = ReportOpener(args.seal_key)
    if REPORTS_DIR.exists():
        for report_file in REPORTS_DIR.glob("*.json"):
            try:
                report = opener.read(report_file)

                number = validated_report_number(report.get("number", ""))
                if number:
                    flood_pairs.append((number, reporter_day(report)))
                spam_type = report.get("type", "unknown")
                if not number or spam_type == "not_spam":
                    continue
                if number in held_numbers:
                    held_reports += 1
                    continue
                if number in provider_lines:
                    provider_reports += 1
                    continue

                reported_at_str = report.get("reported_at", "")
                reported_at = parse_reported_at(reported_at_str)
                # Every report without an app id counts as one reporter, so they
                # collapse below as one reporter's same-day duplicates.
                identity = counted_reporter(report)
                if identity is None:
                    continue
                if reported_at is None or reported_at < cutoff or reported_at > now + timedelta(minutes=5):
                    continue

                pending.append((number, reported_at, reported_at_str, spam_type, report_file.name, identity))
                report_ids.append((validated_report_id(report.get("report_id")), reported_at, report_file.name))
            except SealError as error:
                # Without the key a sealed queue can't be counted, so nothing is published.
                print(f"ERROR: {error}", file=sys.stderr)
                return 2
            except Exception as e:
                print(f"  Skipping {report_file.name}: {e}")

    if held_reports:
        print(f"  Set aside {held_reports} report(s) for numbers in {HELD_NUMBERS_FILENAME}")
    if provider_reports:
        print(f"  Left out {provider_reports} report(s) for hospital and nursing home lines")
    if not args.allow_floods:
        flood_message = flood_report(flood_candidates(flood_pairs), held_numbers)
        if flood_message:
            print(flood_message, file=sys.stderr)
            return 2

    # Reports stored before 2026-10-30 may carry a bare foreign number read as
    # +1 (see bare_digit_misreading); the merge drops the same ones.
    db_numbers: set[str] = set()
    if DB_FILE.exists():
        with open(DB_FILE) as f:
            db_numbers = {str(entry.get("number", "")) for entry in json.load(f).get("numbers", [])}
    known_numbers = db_numbers | {entry[0] for entry in pending}
    files_with_id = {token for report_id, _, token in report_ids if report_id}
    misread = {
        entry[4]
        for entry in pending
        if entry[0] not in db_numbers
        and bare_digit_misreading(
            entry[0], known_numbers, entry[4] in files_with_id, entry[1].astimezone(timezone.utc).date().isoformat()
        )
    }
    if misread:
        print(f"  Dropped {len(misread)} report(s) for +1 numbers that read as bare foreign numbers")
        pending = [entry for entry in pending if entry[4] not in misread]

    # A report the app sent twice under one id is one reporter, even when the
    # resend came from another network and so from another reporter bucket.
    resent_reports = find_resent_reports(report_ids)
    if resent_reports:
        print(f"  Collapsed {len(resent_reports)} resent report(s) carrying an id already counted")
        pending = [entry for entry in pending if entry[4] not in resent_reports]

    # Repeat submissions for the same number seconds apart are one reporter, not
    # velocity — see report_dedup for why the Worker cannot be relied on here.
    burst_duplicates = find_burst_duplicates(
        (number, reported_at, token) for number, reported_at, _, _, token, _ in pending
    )

    velocity: dict[str, dict] = {}
    seen_reporter_days: set[tuple[str, str, str]] = set()
    collapsed_identity = 0
    collapsed_group = 0
    for number, reported_at, reported_at_str, spam_type, token, identity in sorted(
        pending, key=lambda entry: (entry[1], entry[4])
    ):
        if token in burst_duplicates:
            continue
        group, device = identity
        day_key = reporter_day_key(device, reported_at)
        identity_key = (number, *day_key) if day_key is not None else None
        if identity_key is None or identity_key in seen_reporter_days:
            collapsed_identity += 1
            continue
        # A /48 counts for at most MAX_DEVICES_PER_GROUP devices per number, so a
        # delegated prefix rotating /64s can't pose as a crowd.
        counted_devices = velocity.get(number, {}).get("_devices_by_group", {}).get(group, set())
        if device not in counted_devices and len(counted_devices) >= MAX_DEVICES_PER_GROUP:
            collapsed_group += 1
            continue
        seen_reporter_days.add(identity_key)
        dated_identity = (day_key[1], identity)
        entry = velocity.get(number)
        if entry is None:
            velocity[number] = {
                "number": number,
                "type": spam_type,
                # `reports` is the count WITHIN the window — that is what
                # "hot" means. Lifetime totals live in total_reports.
                "reports": 1,
                "total_reports": 0,
                "first_seen": reported_at_str,
                "last_seen": reported_at_str,
                "description": "Trending community report",
                "_reporters": {dated_identity},
                "_devices_by_group": {group: {device}},
                "_times": [reported_at],
            }
        else:
            entry["reports"] += 1
            entry["_reporters"].add(dated_identity)
            entry["_devices_by_group"].setdefault(group, set()).add(device)
            entry["_times"].append(reported_at)
            if reported_at_str > entry["last_seen"]:
                entry["last_seen"] = reported_at_str
            if reported_at_str and reported_at_str < entry["first_seen"]:
                entry["first_seen"] = reported_at_str

    if burst_duplicates:
        print(
            f"  Collapsed {len(burst_duplicates)} burst-duplicate report(s) filed within "
            f"{BURST_DUPLICATE_SECONDS}s of a counted report for the same number"
        )
    if collapsed_identity:
        print(f"  Collapsed {collapsed_identity} same-reporter daily duplicate(s)")
    if collapsed_group:
        print(f"  Collapsed {collapsed_group} report(s) past {MAX_DEVICES_PER_GROUP} devices from one /48 for a number")

    # ── Also include high-velocity numbers from main DB with recent last_seen ──
    if DB_FILE.exists():
        with open(DB_FILE) as f:
            db = json.load(f)

        today = now.strftime("%Y-%m-%d")
        yesterday = (now - timedelta(days=1)).strftime("%Y-%m-%d")

        for entry in db.get("numbers", []):
            last_seen = entry.get("last_seen", "")
            # Include DB numbers updated today or yesterday with 5+ total reports.
            # A plain string compare (`last_seen >= yesterday`) also passes
            # corrupt future dates like "2915-10-15", which would permanently
            # pin garbage rows to the hot list — bound both ends and require a
            # real calendar date.
            if not (yesterday <= last_seen <= today):
                continue
            try:
                datetime.strptime(last_seen[:10], "%Y-%m-%d")
            except ValueError:
                continue
            if entry.get("reports", 0) >= 5:
                num = validated_report_number(entry.get("number", ""))
                if not num:
                    continue
                # Record the lifetime total separately. Adding it to `reports`
                # made an old high-count row that happened to be touched
                # yesterday outrank a genuine burst, and could crowd real
                # trending numbers out of the top-N entirely.
                if num in velocity:
                    velocity[num]["total_reports"] = entry.get("reports", 0)

    # ── Filter and rank ───────────────────────────────────────────────
    hot_internal = []
    for entry in velocity.values():
        times = entry.get("_times", [])
        reporters = entry.get("_reporters", set())
        if not times:
            continue
        span_minutes = int((max(times) - min(times)).total_seconds() // 60)
        entry["distinct_reporters"] = busiest_day_reporters(reporters)
        entry["report_span_minutes"] = span_minutes
        if (
            entry["reports"] >= MIN_REPORTS_HOT
            and entry["distinct_reporters"] >= MIN_REPORTERS_HOT
            and span_minutes >= MIN_REPORT_SPAN_MINUTES
        ):
            hot_internal.append(entry)
    # Rank by in-window velocity first; lifetime total only breaks ties.
    hot_internal.sort(key=lambda x: (x.get("reports", 0), x.get("total_reports", 0)), reverse=True)
    hot_internal = hot_internal[:HOT_LIST_SIZE]
    hot = [
        {key: value for key, value in entry.items() if not key.startswith("_")}
        for entry in hot_internal
    ]

    # ── Write hot_numbers.json ────────────────────────────────────────
    # No schema_version here: the app tells this file from community_watch.json,
    # which also lists "numbers", by that key's absence.
    output = {
        "generated": now.isoformat(),
        "window_hours": HOT_WINDOW_HOURS,
        "min_reports": MIN_REPORTS_HOT,
        "min_distinct_reporters": MIN_REPORTERS_HOT,
        "min_report_span_minutes": MIN_REPORT_SPAN_MINUTES,
        "count": len(hot),
        "numbers": hot,
    }

    # ── Campaign detection: NPA-NXX clustering ────────────────────────
    # When CAMPAIGN_THRESHOLD or more qualifying numbers from one NPA-NXX are hot,
    # a robocaller is likely running a campaign across that exchange. Flag the
    # entire range so the Android app can score calls from it even if the
    # specific number hasn't been reported yet.
    npanxx_entries: dict[str, list[dict]] = {}
    for entry in hot_internal:
        if (
            entry["reports"] < CAMPAIGN_REPORTS_PER_NUMBER
            or busiest_day_reporters(entry["_reporters"]) < CAMPAIGN_REPORTERS_PER_NUMBER
            or entry["report_span_minutes"] < CAMPAIGN_MIN_SPAN_MINUTES
        ):
            continue
        npanxx = npanxx_of(entry.get("number", ""))
        if npanxx:
            npanxx_entries.setdefault(npanxx, []).append(entry)

    hot_ranges = []
    for npanxx, entries in sorted(npanxx_entries.items(), key=lambda item: -len(item[1])):
        # The cap applies across the range too, so one /48 can't fill the union.
        union_reporters = busiest_day_reporters(set().union(*(entry["_reporters"] for entry in entries)))
        if len(entries) < CAMPAIGN_THRESHOLD or union_reporters < CAMPAIGN_MIN_UNION_REPORTERS:
            continue
        hot_ranges.append(
            {
                "npanxx": npanxx,
                "count": len(entries),
                "distinct_reporters": union_reporters,
            }
        )
        if len(hot_ranges) >= MAX_NEW_CAMPAIGN_RANGES:
            break

    ranges_output = {
        "generated": now.isoformat(),
        "input_report_digest": input_report_digest,
        "threshold": CAMPAIGN_THRESHOLD,
        "min_reports_per_number": CAMPAIGN_REPORTS_PER_NUMBER,
        "min_distinct_reporters_per_number": CAMPAIGN_REPORTERS_PER_NUMBER,
        "min_union_reporters": CAMPAIGN_MIN_UNION_REPORTERS,
        "count": len(hot_ranges),
        "ranges": hot_ranges,
    }
    output["input_report_digest"] = input_report_digest

    try:
        ensure_feed_not_collapsed(
            HOT_LIST_FILE,
            output,
            item_key="numbers",
            absolute_floor=1,
            previous_ratio=0.10,
            allow_collapse=args.allow_collapse,
        )
        ensure_feed_not_collapsed(
            HOT_RANGES_FILE,
            ranges_output,
            item_key="ranges",
            absolute_floor=0,
            previous_ratio=0.10,
            allow_collapse=args.allow_collapse,
        )
        # Tell the client whether an empty feed is a decision or an accident. It
        # keeps its local rows unless the feed says it was cleared on purpose, and
        # an empty feed that doesn't say so is refused before either file changes.
        numbers_cleared = published_clear_flag(
            HOT_LIST_FILE, output, item_key="numbers", approved="numbers" in cleared_feeds
        )
        ranges_cleared = published_clear_flag(
            HOT_RANGES_FILE, ranges_output, item_key="ranges", approved="ranges" in cleared_feeds
        )
    except FeedCollapseError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    output["cleared"] = numbers_cleared
    ranges_output["cleared"] = ranges_cleared

    # Validate both outputs before replacing either one, so a collapse in the
    # range feed cannot leave the number feed from a newer, unmergeable run.
    atomic_write_json(HOT_LIST_FILE, output)
    atomic_write_json(HOT_RANGES_FILE, ranges_output)

    print(f"Hot list: {len(hot)} numbers in last {HOT_WINDOW_HOURS}h")
    print(f"Written to: {HOT_LIST_FILE}")

    if hot:
        print("\nTop 5 trending:")
        for entry in hot[:5]:
            print(f"  {entry['number']} — {entry['reports']} reports — {entry.get('description','')[:40]}")

    # ── Velocity spike alert (print for CI log visibility) ───────────
    spikes = [v for v in hot if v.get("reports", 0) >= 10]
    if spikes:
        print(f"\nWARNING: VELOCITY SPIKES ({len(spikes)} numbers with 10+ reports in 24h):")
        for s in spikes[:10]:
            print(f"  {s['number']} — {s['reports']} reports")

    print(f"\nHot campaign ranges: {len(hot_ranges)} NPA-NXX prefixes with {CAMPAIGN_THRESHOLD}+ distinct numbers")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

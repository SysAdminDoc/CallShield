#!/usr/bin/env python3
"""Regression tests for the report-queue liveness gate."""

import json
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

from pipeline_liveness import (
    CATALOG_STALE_DAYS,
    EVIDENCE_EXPIRY_WARNING_DAYS,
    MAX_QUEUE_AGE_DAYS,
    MAX_QUEUE_DEPTH,
    MIN_BUCKET_SAMPLE,
    check_catalog_upstreams,
    evaluate_catalog_staleness,
    evaluate_evidence_expiry,
    evaluate_queue_health,
    EXIT_WARNING,
    SOURCE_STALE_WARNING_DAYS,
    evaluate_source_freshness,
    github_repo_from_homepage,
    load_database_updated,
    load_queue,
    row_expiry_epoch_ms,
    warn_source_staleness,
)

BUCKET = "0123456789abcdef"
BASE = datetime(2026, 9, 4, 12, 0, 0, tzinfo=timezone.utc)


def report(offset_days: float = 0.0, bucket: str | None = BUCKET) -> dict:
    entry = {
        "number": "+15125550100",
        "type": "spam",
        "reported_at": (BASE - timedelta(days=offset_days)).isoformat().replace("+00:00", "Z"),
        "source": "community_app",
    }
    if bucket is not None:
        entry["reporter_bucket"] = bucket
    return entry


def main() -> None:
    # ── an empty queue is healthy, not suspicious ────────────────────────
    assert evaluate_queue_health([], "2026-09-04") == []
    # Even with no database date to compare against.
    assert evaluate_queue_health([], None) == []

    # ── a small, fresh, bucketed queue is healthy ────────────────────────
    healthy = [report(offset_days=i * 0.1) for i in range(MAX_QUEUE_DEPTH)]
    assert evaluate_queue_health(healthy, "2026-09-04") == [], evaluate_queue_health(healthy, "2026-09-04")

    # ── depth: one past the cap trips it ─────────────────────────────────
    deep = [report(offset_days=i * 0.1) for i in range(MAX_QUEUE_DEPTH + 1)]
    problems = evaluate_queue_health(deep, "2026-09-04")
    assert len(problems) == 1, problems
    assert "report queue holds" in problems[0], problems

    # Unreadable files still count toward depth: they occupy the queue and the
    # merge has to deal with them.
    problems = evaluate_queue_health(healthy, "2026-09-04", unreadable=1)
    assert len(problems) == 1, problems
    assert f"holds {MAX_QUEUE_DEPTH + 1} files" in problems[0], problems

    # ── age: the database moved on while a report sat unconsumed ─────────
    left_behind = [report(offset_days=MAX_QUEUE_AGE_DAYS + 1)]
    updated = (BASE + timedelta(days=1)).date().isoformat()
    problems = evaluate_queue_health(left_behind, updated)
    assert len(problems) == 1, problems
    assert "older than the published database" in problems[0], problems
    # The message must not claim a cause it cannot know. A completed merge
    # always empties the queue, so "a merge ran and left it behind" was wrong:
    # any database write moves `updated`, including an importer run.
    assert "a merge ran" not in problems[0], problems

    # A report that arrived after the last merge is pending, not stale.
    assert evaluate_queue_health([report(offset_days=0)], "2026-08-24") == []

    # An unreadable or missing database date cannot judge age, and must not
    # raise on data the caller does not control.
    assert evaluate_queue_health([report(offset_days=400)], None) == []
    assert evaluate_queue_health([report(offset_days=400)], "not a date") == []
    assert evaluate_queue_health([report(offset_days=400)], 20260824) == []

    # ── reporter identity ────────────────────────────────────────────────
    # Bucket-less reports are a supported input - the merge admits them at
    # reports:1 and simply never counts them as independent evidence. A
    # handful must not fail the build for every contributor.
    for count in range(1, MIN_BUCKET_SAMPLE):
        few = [report(offset_days=i * 0.1, bucket=None) for i in range(count)]
        assert evaluate_queue_health(few, "2026-09-04") == [], (count, evaluate_queue_health(few, "2026-09-04"))

    # At the sample size the proportion starts to mean something.
    sample = [report(offset_days=i * 0.1, bucket=None) for i in range(MIN_BUCKET_SAMPLE)]
    problems = evaluate_queue_health(sample, "2026-09-04")
    assert len(problems) == 1, problems
    assert "reporter_bucket" in problems[0], problems

    # Exactly half is enough; below half is not.
    half = [report(bucket=BUCKET if i % 2 == 0 else None) for i in range(MIN_BUCKET_SAMPLE)]
    assert evaluate_queue_health(half, "2026-09-04") == []
    third = [report(bucket=BUCKET if i % 3 == 0 else None) for i in range(MIN_BUCKET_SAMPLE + 2)]
    assert len(evaluate_queue_health(third, "2026-09-04")) == 1

    # A malformed bucket is not a bucket.
    malformed = [report(bucket="short") for _ in range(MIN_BUCKET_SAMPLE)]
    assert len(evaluate_queue_health(malformed, "2026-09-04")) == 1

    # Corrupt files say nothing about whether the Worker writes buckets, so
    # they must stay out of the coverage ratio. Ten good bucketed reports plus
    # twenty unreadable files is a depth problem, never an identity one.
    problems = evaluate_queue_health(
        [report(offset_days=i * 0.1) for i in range(MIN_BUCKET_SAMPLE)],
        "2026-09-04",
        unreadable=20,
    )
    assert len(problems) == 1, problems
    assert "reporter_bucket" not in problems[0], problems

    # ── the live 2026-09-05 incident ─────────────────────────────────────
    incident = [report(offset_days=i * 0.05, bucket=None) for i in range(267)]
    problems = evaluate_queue_health(incident, "2026-08-24")
    assert len(problems) == 2, problems
    assert any("report queue holds 267" in p for p in problems), problems
    assert any("reporter_bucket" in p for p in problems), problems

    # ── loaders degrade instead of raising ───────────────────────────────
    assert load_queue("no/such/directory") == ([], 0)
    assert load_database_updated("no/such/file.json") is None

    with tempfile.TemporaryDirectory() as directory:
        queue = Path(directory)
        (queue / "good.json").write_text(json.dumps(report()), encoding="utf-8")
        (queue / "truncated.json").write_text('{"number": "+1512', encoding="utf-8")
        # A JSON document that is valid but not an object is not a report.
        (queue / "array.json").write_text("[]", encoding="utf-8")
        # Only *.json is queue content; the rejected/ subdirectory is not.
        (queue / "notes.txt").write_text("ignore me", encoding="utf-8")
        (queue / "rejected").mkdir()
        (queue / "rejected" / "quarantined.json").write_text("{}", encoding="utf-8")

        loaded, unreadable = load_queue(queue)
        assert len(loaded) == 1, loaded
        assert unreadable == 2, unreadable

    scheduled_checks()
    print("pipeline_liveness tests passed")


def scheduled_checks() -> None:
    """The --scheduled mode: queue age against the clock, and source freshness."""
    # ── the 2026-09-05 second stall: invisible to the database-relative check ──
    # Every report queued after the 09-05 drain is newer than the database, so
    # the age check measured against it can never fire.
    queued_since_drain = [report(offset_days=-i * 0.1) for i in range(5)]
    assert evaluate_queue_health(queued_since_drain, "2026-09-04") == []
    now = BASE + timedelta(days=16)
    problems = evaluate_queue_health(queued_since_drain, "2026-09-04", now=now)
    assert len(problems) == 1 and "has waited 16 days" in problems[0], problems

    # A fresh queue measured against the clock is fine.
    assert evaluate_queue_health(queued_since_drain, "2026-09-04", now=BASE + timedelta(days=MAX_QUEUE_AGE_DAYS)) == []

    # ── depth between manual drains (issue #25) ──────────────────────────
    # About twenty reports arrive a day, so three days after a drain the queue
    # is deep without being stuck. Against the clock, age is the stall signal;
    # the depth cap stays for the gate run right after a drain.
    busy = [report(offset_days=3 - i * 0.05) for i in range(60)]
    assert evaluate_queue_health(busy, "2026-09-01", now=BASE) == []
    problems = evaluate_queue_health(busy, "2026-09-01")
    assert len(problems) == 1 and "report queue holds 60 files," in problems[0], problems

    # Files the clock can't date are the one thing depth still covers there.
    undated = [dict(report(), reported_at="") for _ in range(MAX_QUEUE_DEPTH)]
    assert evaluate_queue_health(undated, "2026-09-01", now=BASE) == []
    problems = evaluate_queue_health(undated, "2026-09-01", unreadable=1, now=BASE)
    assert len(problems) == 1, problems
    assert f"holds {MAX_QUEUE_DEPTH + 1} files with no readable report time" in problems[0], problems
    # Dated reports beside them don't add to it.
    assert evaluate_queue_health(undated + busy, "2026-09-01", now=BASE) == []

    # ── upstream source freshness ────────────────────────────────────────
    manifest = {
        "sources": [
            {"id": "ftc_complaints", "cadence": "daily", "stale_after_days": 14},
            {"id": "toastedspam", "cadence": "weekly", "stale_after_days": 30},
            # No timetable, so nothing to fall behind.
            {"id": "phoneblock_bulk", "cadence": "on demand", "stale_after_days": 30},
            {"id": "community_reports", "cadence": "continuous", "stale_after_days": 90},
        ]
    }
    fresh = {
        "last_success": {
            "ftc_complaints": (BASE - timedelta(days=3)).isoformat(),
            "toastedspam": (BASE - timedelta(days=29)).isoformat(),
        },
        "newest_record_date": {"ftc_complaints": (BASE - timedelta(days=3)).date().isoformat()},
    }
    assert evaluate_source_freshness(manifest, fresh, BASE) == []

    stale = {
        "last_success": fresh["last_success"],
        "newest_record_date": {"ftc_complaints": "2026-08-01T21:51:56-04:00"},
    }
    problems = evaluate_source_freshness(manifest, stale, BASE)
    assert len(problems) == 1 and problems[0].startswith("ftc_complaints newest record is from 2026-08-02"), problems

    # A source that has never been recorded is stale, not "unknown and fine".
    problems = evaluate_source_freshness(manifest, {"last_success": {}}, BASE)
    assert sorted(p.split(" ")[0] for p in problems) == ["ftc_complaints", "toastedspam"], problems
    # Nor does a missing or unreadable record file hide it.
    assert len(evaluate_source_freshness(manifest, None, BASE)) == 2
    # An unreadable manifest is a failure: passing would switch the check off.
    problems = evaluate_source_freshness(None, fresh, BASE)
    assert len(problems) == 1 and "source-manifest.json is missing or unreadable" in problems[0], problems

    # An opt-in source isn't required until it has been imported, and once it
    # has, the message names the flag that refreshes it.
    opt_in = {"sources": [{"id": "saracroche_prefixes", "cadence": "daily", "stale_after_days": 14, "import_flag": "--include-saracroche"}]}
    assert evaluate_source_freshness(opt_in, {"last_success": {}}, BASE) == []
    problems = evaluate_source_freshness(opt_in, {"last_success": {"saracroche_prefixes": "2026-08-01T00:00:00+00:00"}}, BASE)
    assert len(problems) == 1 and problems[0].endswith("import_all_sources.py --include-saracroche"), problems

    # A capitalised cadence is still a timetable, and an unusable limit is reported, not skipped.
    odd = {"sources": [{"id": "a", "cadence": "Daily", "stale_after_days": 14}, {"id": "b", "cadence": "weekly", "stale_after_days": "30"}]}
    problems = evaluate_source_freshness(odd, {"last_success": {}}, BASE)
    assert [p.split(" ")[0] for p in problems] == ["a", "b"], problems
    assert "stale_after_days" in problems[1], problems

    # The real manifest after the documented default import (no opt-in flags)
    # passes. It used to demand the two opt-in sources and could never go green.
    real_manifest = json.loads((Path(__file__).resolve().parent.parent / "data" / "source-manifest.json").read_text(encoding="utf-8"))
    default_import = {
        "last_success": {"ftc_complaints": BASE.isoformat(), "fcc_complaints": BASE.isoformat()},
        "newest_record_date": {"ftc_complaints": BASE.date().isoformat(), "fcc_complaints": BASE.date().isoformat()},
    }
    assert evaluate_source_freshness(real_manifest, default_import, BASE) == []
    # The merge never stamps community reports, and that's fine: the real
    # manifest gives them a continuous cadence, so this check doesn't age them
    # however old the stamp is. A stalled report queue is evaluate_queue_health's.
    default_import["last_success"]["community_reports"] = (BASE - timedelta(days=120)).isoformat()
    assert evaluate_source_freshness(real_manifest, default_import, BASE) == []
    assert warn_source_staleness(real_manifest, default_import, BASE) == []
    default_import["newest_record_date"]["fcc_complaints"] = "2026-08-01"
    problems = evaluate_source_freshness(real_manifest, default_import, BASE)
    assert len(problems) == 1 and problems[0].startswith("fcc_complaints newest record is from 2026-08-01"), problems

    source_warning_checks()
    evidence_expiry_checks()
    check_scheduled_switch()
    check_scheduled_warning()
    check_catalog_staleness()


def source_warning_checks() -> None:
    """A source a week from its limit warns without failing; past the limit it fails instead."""
    assert SOURCE_STALE_WARNING_DAYS == 7
    manifest = {
        "sources": [
            {"id": "ftc_complaints", "cadence": "daily", "stale_after_days": 14},
            {"id": "toastedspam", "cadence": "weekly", "stale_after_days": 30, "import_flag": "--allow-insecure-sources"},
        ]
    }

    def ftc_aged(days: float) -> dict:
        return {"newest_record_date": {"ftc_complaints": (BASE - timedelta(days=days)).isoformat()}}

    assert warn_source_staleness(manifest, ftc_aged(6), BASE) == []
    for days in (7, 13, 14):
        warnings = warn_source_staleness(manifest, ftc_aged(days), BASE)
        assert len(warnings) == 1, (days, warnings)
        assert warnings[0].startswith(f"ftc_complaints newest record is from {(BASE - timedelta(days=days)).date().isoformat()}"), warnings
        if days == 14:
            assert warnings[0].endswith("limit after 2026-09-04 - run scripts/import_all_sources.py"), warnings
        assert evaluate_source_freshness(manifest, ftc_aged(days), BASE) == [], days
    stale = ftc_aged(15)
    assert warn_source_staleness(manifest, stale, BASE) == []
    assert len(evaluate_source_freshness(manifest, stale, BASE)) == 1

    # A 30-day source warns from day 23, by its last import, naming its flag.
    imported = ftc_aged(0)
    imported["last_success"] = {"toastedspam": (BASE - timedelta(days=22)).isoformat()}
    assert warn_source_staleness(manifest, imported, BASE) == []
    imported["last_success"]["toastedspam"] = (BASE - timedelta(days=23)).isoformat()
    warnings = warn_source_staleness(manifest, imported, BASE)
    assert len(warnings) == 1 and warnings[0].startswith("toastedspam was last imported"), warnings
    assert warnings[0].endswith("--allow-insecure-sources"), warnings

    # A limit of a week or less warns from its halfway point, not the day it was imported.
    short = {"sources": [{"id": "ftc_complaints", "cadence": "daily", "stale_after_days": 6}]}
    assert warn_source_staleness(short, ftc_aged(0), BASE) == []
    assert warn_source_staleness(short, ftc_aged(2), BASE) == []
    assert len(warn_source_staleness(short, ftc_aged(3), BASE)) == 1

    # A broken manifest stays a failure and adds no warnings.
    assert warn_source_staleness(None, ftc_aged(10), BASE) == []


def check_scheduled_warning() -> None:
    """A source close to its limit exits with EXIT_WARNING and says so; nothing else fails."""
    import contextlib
    import io

    import pipeline_liveness as liveness

    saved = (liveness.REPORTS_DIR, liveness.DB_FILE, liveness.MANIFEST_FILE, liveness.FRESHNESS_FILE)
    with tempfile.TemporaryDirectory() as directory:
        data = Path(directory)
        (data / "reports").mkdir()
        today = datetime.now(timezone.utc)
        (data / "spam_numbers.json").write_text(json.dumps({"updated": today.date().isoformat(), "numbers": []}), encoding="utf-8")
        (data / "source-manifest.json").write_text(
            json.dumps({"sources": [{"id": "ftc_complaints", "cadence": "daily", "stale_after_days": 14}]}),
            encoding="utf-8",
        )
        aged = (today - timedelta(days=9)).date().isoformat()
        (data / "source-freshness.json").write_text(json.dumps({"newest_record_date": {"ftc_complaints": aged}}), encoding="utf-8")
        liveness.REPORTS_DIR = data / "reports"
        liveness.DB_FILE = data / "spam_numbers.json"
        liveness.MANIFEST_FILE = data / "source-manifest.json"
        liveness.FRESHNESS_FILE = data / "source-freshness.json"
        try:
            output = io.StringIO()
            with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
                assert liveness.main(["--scheduled"]) == EXIT_WARNING, output.getvalue()
            assert "close to stale" in output.getvalue() and f"newest record is from {aged}" in output.getvalue(), output.getvalue()

            # Without --scheduled there's no clock, so nothing to warn about.
            with contextlib.redirect_stdout(io.StringIO()):
                assert liveness.main([]) == 0
        finally:
            liveness.REPORTS_DIR, liveness.DB_FILE, liveness.MANIFEST_FILE, liveness.FRESHNESS_FILE = saved


def evidence_row(expires_in_days: float | None, *, number: str = "+15125550100") -> dict:
    evidence = [{"source_id": "github_database", "retrieved_at": BASE.isoformat()}]
    if expires_in_days is not None:
        evidence[0]["expires_at_epoch_ms"] = int((BASE + timedelta(days=expires_in_days)).timestamp() * 1000)
    return {"number": number, "evidence": evidence}


def evidence_expiry_checks() -> None:
    """Rows whose evidence runs out stop blocking on phones, so the weekly run says so first."""
    # The 2026-09-28 shape: every row due to lapse within the month.
    database = {
        "numbers": [evidence_row(11), evidence_row(25, number="+15125550101"), evidence_row(400, number="+15125550102")],
        "prefixes": [{"prefix": "+33162", "evidence": [{"expires_at_epoch_ms": int((BASE + timedelta(days=12)).timestamp() * 1000)}]}],
    }
    problems = evaluate_evidence_expiry(database, BASE)
    assert len(problems) == 2, problems
    assert problems[0].startswith("2 published numbers stop blocking on phones from 2026-09-15"), problems
    assert problems[1].startswith("1 published ranges stop blocking on phones from 2026-09-16"), problems

    # A row blocks while any record is live, as it does in the app: a record
    # lapsing in 5 days doesn't matter when another runs 400.
    mixed = evidence_row(400)
    mixed["evidence"].append({"source_id": "fcc_complaints", "expires_at_epoch_ms": int((BASE + timedelta(days=5)).timestamp() * 1000)})
    assert evaluate_evidence_expiry({"numbers": [mixed]}, BASE) == []
    mixed["evidence"][0]["expires_at_epoch_ms"] = int((BASE + timedelta(days=9)).timestamp() * 1000)
    assert "from 2026-09-13" in evaluate_evidence_expiry({"numbers": [mixed]}, BASE)[0]
    shared_expiry_fixture_checks()

    # Stamps count in every form the app's Moshi reads as a Long.
    for stamp in (2106000000000, 2106000000000.0, "2106000000000", "2.106e12"):
        assert row_expiry_epoch_ms({"evidence": [{"expires_at_epoch_ms": stamp}]}) == 2106000000000, stamp
    for stamp in (None, True, "soon", 2106000000000.5):
        assert row_expiry_epoch_ms({"evidence": [{"expires_at_epoch_ms": stamp}]}) is None, stamp

    # Already expired rows match nothing on phones, so they count too.
    assert "from 2026-09-01" in evaluate_evidence_expiry({"numbers": [evidence_row(-3)]}, BASE)[0]

    # Healthy: far-off expiry, no expiry at all, the warning edge, and no rows.
    assert evaluate_evidence_expiry({"numbers": [evidence_row(400), evidence_row(None)], "prefixes": []}, BASE) == []
    assert evaluate_evidence_expiry({"numbers": [evidence_row(EVIDENCE_EXPIRY_WARNING_DAYS + 1)]}, BASE) == []
    assert len(evaluate_evidence_expiry({"numbers": [evidence_row(EVIDENCE_EXPIRY_WARNING_DAYS)]}, BASE)) == 1
    assert evaluate_evidence_expiry({"updated": "2026-09-04"}, BASE) == []

    # An unreadable database fails the check rather than switching it off.
    problems = evaluate_evidence_expiry(None, BASE)
    assert len(problems) == 1 and "can't be checked" in problems[0], problems


def shared_expiry_fixture_checks() -> None:
    """The app's row expiry test reads the same cases, so the two can't drift."""
    fixture = json.loads((Path(__file__).parent / "evidence_expiry_fixtures.json").read_text(encoding="utf-8"))
    assert len(fixture["cases"]) >= 5
    for case in fixture["cases"]:
        row = case["row"]
        expiry = case["row_expires_at_epoch_ms"]
        assert row_expiry_epoch_ms(row) == expiry, case["name"]
        for check in case["checks"]:
            clock = datetime.fromisoformat(check["at"].replace("Z", "+00:00"))
            assert int(clock.timestamp() * 1000) == check["at_epoch_ms"], case["name"]
            assert check["blocks"] == (expiry is None or expiry > check["at_epoch_ms"]), (case["name"], check)
            reported = evaluate_evidence_expiry({"numbers": [row]}, clock)
            # A row that no longer blocks is always reported; one live past the
            # warning window never is.
            horizon = int((clock + timedelta(days=EVIDENCE_EXPIRY_WARNING_DAYS)).timestamp() * 1000)
            if not check["blocks"]:
                assert len(reported) == 1, (case["name"], check)
            elif expiry is None or expiry > horizon:
                assert reported == [], (case["name"], check)


def check_scheduled_switch() -> None:
    """Only --scheduled measures the queue against the clock and checks upstream freshness.

    verifyPipelineTests runs main() without the flag inside `check`, where a
    clock would fail every later build of an old tag.
    """
    import contextlib
    import io

    import pipeline_liveness as liveness

    saved = (liveness.REPORTS_DIR, liveness.DB_FILE, liveness.MANIFEST_FILE, liveness.FRESHNESS_FILE)
    with tempfile.TemporaryDirectory() as directory:
        data = Path(directory)
        (data / "reports").mkdir()
        month_ago = datetime.now(timezone.utc) - timedelta(days=30)
        queued = {"number": "+15125550100", "type": "spam", "reported_at": month_ago.isoformat(), "reporter_bucket": BUCKET}
        (data / "reports" / "15125550100_1.json").write_text(json.dumps(queued), encoding="utf-8")
        expiring = int((datetime.now(timezone.utc) + timedelta(days=3)).timestamp() * 1000)
        (data / "spam_numbers.json").write_text(
            json.dumps(
                {
                    "updated": month_ago.date().isoformat(),
                    "numbers": [{"number": "+15125550100", "evidence": [{"expires_at_epoch_ms": expiring}]}],
                }
            ),
            encoding="utf-8",
        )
        (data / "source-manifest.json").write_text(
            json.dumps({"sources": [{"id": "ftc_complaints", "cadence": "daily", "stale_after_days": 14}]}),
            encoding="utf-8",
        )
        liveness.REPORTS_DIR = data / "reports"
        liveness.DB_FILE = data / "spam_numbers.json"
        liveness.MANIFEST_FILE = data / "source-manifest.json"
        liveness.FRESHNESS_FILE = data / "source-freshness.json"
        try:
            quiet = io.StringIO()
            with contextlib.redirect_stdout(quiet), contextlib.redirect_stderr(quiet):
                assert liveness.main([]) == 0, quiet.getvalue()

            scheduled = io.StringIO()
            with contextlib.redirect_stdout(scheduled), contextlib.redirect_stderr(scheduled):
                assert liveness.main(["--scheduled"]) == 1
            report = scheduled.getvalue()
            assert "has waited 30 days" in report, report
            assert "ftc_complaints (daily source) has no record date" in report, report
            assert "1 published numbers stop blocking on phones" in report, report
        finally:
            liveness.REPORTS_DIR, liveness.DB_FILE, liveness.MANIFEST_FILE, liveness.FRESHNESS_FILE = saved


def check_catalog_staleness() -> None:
    """Catalog upstreams older than the review window emit warnings, never hard offline failures."""
    assert github_repo_from_homepage("https://github.com/symbuzzer/Turkish-Spam-Numbers") == "symbuzzer/Turkish-Spam-Numbers"
    assert github_repo_from_homepage("https://github.com/jhonsu01/OpenCallShield/") == "jhonsu01/OpenCallShield"
    assert github_repo_from_homepage("https://listahu.org") is None
    assert github_repo_from_homepage("https://github.com/owner/repo/tree/main") is None
    assert github_repo_from_homepage(None) is None

    catalog = {
        "version": 1,
        "revision": 2,
        "lists": [
            {"id": "fresh-co", "homepage": "https://github.com/example/fresh"},
            {"id": "stale-tr", "homepage": "https://github.com/example/stale"},
            {"id": "non-github-py", "homepage": "https://listahu.org"},
            {"id": "unreachable-cl", "homepage": "https://github.com/example/unreachable"},
        ],
    }
    pushed = {
        "example/fresh": BASE - timedelta(days=30),
        "example/stale": BASE - timedelta(days=CATALOG_STALE_DAYS + 12),
        "example/unreachable": None,
    }
    warnings = evaluate_catalog_staleness(catalog, pushed, BASE, max_age_days=CATALOG_STALE_DAYS)
    assert len(warnings) == 1, warnings
    assert "stale-tr" in warnings[0] and "example/stale" in warnings[0], warnings
    assert f"{CATALOG_STALE_DAYS + 12} days ago" in warnings[0], warnings

    # Configurable window: raising the window past the push age clears the warning.
    assert evaluate_catalog_staleness(catalog, pushed, BASE, max_age_days=CATALOG_STALE_DAYS + 20) == []

    # A list whose entry already says when it stopped is named again only when it moves or gets too old.
    def stopped_list_warnings(age_days: int, said_days: int) -> list[str]:
        said = (BASE - timedelta(days=said_days)).date().isoformat()
        entry = {"id": "quiet-tr", "homepage": "https://github.com/example/quiet", "last_updated": said}
        ages = {"example/quiet": BASE - timedelta(days=age_days)}
        return evaluate_catalog_staleness({"lists": [entry]}, ages, BASE)

    assert stopped_list_warnings(CATALOG_STALE_DAYS + 30, CATALOG_STALE_DAYS + 30) == []
    assert "pushed again" in stopped_list_warnings(3, 150)[0]
    assert "take it out" in stopped_list_warnings(366, 366)[0]

    # A list whose entry already says when it stopped is named again only when it moves or gets too old.
    def stopped_list_warnings(age_days: int, said_days: int) -> list[str]:
        said = (BASE - timedelta(days=said_days)).date().isoformat()
        entry = {"id": "quiet-tr", "homepage": "https://github.com/example/quiet", "last_updated": said}
        ages = {"example/quiet": BASE - timedelta(days=age_days)}
        return evaluate_catalog_staleness({"lists": [entry]}, ages, BASE)

    assert stopped_list_warnings(CATALOG_STALE_DAYS + 30, CATALOG_STALE_DAYS + 30) == []
    assert "pushed again" in stopped_list_warnings(3, 150)[0]
    assert "take it out" in stopped_list_warnings(366, 366)[0]

    # check_catalog_upstreams queries each unique GitHub repo once via the injected fetcher.
    seen: list[str] = []

    def fake_fetcher(repo: str, token: str | None = None):
        seen.append(repo)
        return pushed.get(repo)

    fetched_warnings = check_catalog_upstreams(catalog, BASE, max_age_days=CATALOG_STALE_DAYS, fetcher=fake_fetcher)
    assert seen == ["example/fresh", "example/stale", "example/unreachable"], seen
    assert fetched_warnings == warnings


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Regression tests for sealed community reports and the sealed pending ledger."""

from __future__ import annotations

import contextlib
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

import report_seal  # noqa: E402
from pipeline_io import report_queue_digest  # noqa: E402
from report_dedup import parse_reported_at  # noqa: E402
from test_report_pipeline import (  # noqa: E402
    BASE_DAY,
    BUCKETS,
    PENDING_FILE,
    SCRIPTS_DIR,
    SEAL_KEY_PATH,
    SEAL_OPENER,
    SEAL_PUBLIC_KEY,
    TIMES,
    read_pending,
    run_script,
    run_script_result,
    seed_reports,
    write_json,
    write_pending,
    write_report,
)


def other_private_key():
    from cryptography.hazmat.primitives.asymmetric import rsa

    return rsa.generate_private_key(public_exponent=65537, key_size=report_seal.KEY_BITS)


def seal_file(path: Path, public_key=SEAL_PUBLIC_KEY) -> dict:
    """Seal a plain report file in place, as the Worker stores it now. Returns the report."""
    report = json.loads(path.read_text(encoding="utf-8"))
    path.write_text(json.dumps(report_seal.seal(report, public_key), indent=2), encoding="utf-8")
    return report


def stderr_lines(result: subprocess.CompletedProcess) -> list[str]:
    return [line for line in result.stderr.splitlines() if line.strip()]


def check_seal_round_trip() -> None:
    report = {
        "number": "+12122340181",
        "type": "spam",
        "reported_at": "2026-12-12T20:00:00.000Z",
        "source": "community_app",
        "reporter_bucket": BUCKETS[0],
    }
    envelope = report_seal.seal(report, SEAL_PUBLIC_KEY)
    assert list(envelope) == ["sealed", "alg", "key_id", "reported_at", "wrapped_key", "iv", "data"], list(envelope)
    assert envelope["alg"] == "RSA-OAEP-256+A256GCM"
    assert envelope["key_id"] == report_seal.key_id_for(SEAL_PUBLIC_KEY) == SEAL_OPENER.key_id
    assert envelope["reported_at"] == report["reported_at"]
    assert report_seal.is_sealed(envelope) and not report_seal.is_sealed(report)
    assert "2122340181" not in json.dumps(envelope), envelope
    assert report_seal.open_report(envelope, SEAL_OPENER.key) == report
    # A plain report passes through untouched.
    assert SEAL_OPENER.open(report) is report
    # Each seal has its own key and IV.
    again = report_seal.seal(report, SEAL_PUBLIC_KEY)
    assert again["iv"] != envelope["iv"] and again["wrapped_key"] != envelope["wrapped_key"]
    # Something without a reported_at, like the ledger, has none in the clear.
    assert "reported_at" not in report_seal.seal({"numbers": {}}, SEAL_PUBLIC_KEY)

    # Altered data is an unreadable file, which the readers quarantine.
    altered = dict(envelope, data=envelope["data"][:-4] + ("AAAA" if not envelope["data"].endswith("AAAA") else "BBBB"))
    try:
        report_seal.open_report(altered, SEAL_OPENER.key)
    except report_seal.SealedFileError as error:
        assert isinstance(error, ValueError)
    else:
        raise AssertionError("altered data opened")


def check_wrong_key_is_an_error_naming_the_key_id() -> None:
    other = other_private_key()
    other_id = report_seal.key_id_for(other.public_key())
    envelope = report_seal.seal({"number": "+12122340182", "reported_at": TIMES[0]}, other.public_key())
    try:
        SEAL_OPENER.open(envelope, "r_other.json")
    except report_seal.SealKeyMismatch as error:
        assert not isinstance(error, ValueError), "a key mismatch must not read as one unreadable file"
        assert other_id in str(error) and "r_other.json" in str(error), str(error)
    else:
        raise AssertionError("a report sealed with another key opened")

    # The merge stops on it instead of quarantining the report or skipping it.
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        seed_reports(data_dir)
        run_script("extract_spam_domains.py", data_dir)
        run_script("generate_hot_list.py", data_dir)
        stranger = data_dir / "reports" / "r_stranger.json"
        write_json(stranger, envelope)
        # The feeds stand for this queue, so the merge goes on to read it.
        for feed in ("hot_numbers.json", "hot_ranges.json", "spam_domains.json"):
            payload = json.loads((data_dir / feed).read_text(encoding="utf-8"))
            payload["input_report_digest"] = report_queue_digest(data_dir / "reports")
            write_json(data_dir / feed, payload)
        database = (data_dir / "spam_numbers.json").read_bytes()
        result = run_script_result("merge_community_reports.py", data_dir)
        assert result.returncode != 0, result.stdout
        assert other_id in result.stderr and "r_stranger.json" in result.stderr, result.stderr
        assert stranger.exists(), "the merge moved a report it couldn't open"
        assert not (data_dir / "reports" / "rejected").exists(), "the merge quarantined a report sealed with another key"
        assert (data_dir / "spam_numbers.json").read_bytes() == database, "the merge wrote the database"
        assert not (data_dir / PENDING_FILE).exists(), "the merge wrote the ledger"


def promotable_reports(data_dir: Path) -> None:
    """A number three reporters sent on one day, with a report a day earlier: it passes the quorum."""
    day_before = (datetime.fromisoformat(TIMES[0]) - timedelta(days=1)).isoformat()
    for index, (bucket, reported_at) in enumerate(
        [(BUCKETS[3], day_before), (BUCKETS[0], TIMES[0]), (BUCKETS[1], TIMES[1]), (BUCKETS[2], TIMES[2])]
    ):
        write_report(data_dir, f"quorum_{index}.json", "+13129870555", bucket, reported_at, report_type="robocall")


def drain_outputs(data_dir: Path) -> dict:
    run_script("extract_spam_domains.py", data_dir)
    run_script("generate_hot_list.py", data_dir)
    merge = run_script_result("merge_community_reports.py", data_dir)
    assert merge.returncode == 0, merge.stderr
    load = lambda name: json.loads((data_dir / name).read_text(encoding="utf-8"))  # noqa: E731
    return {
        "database": load("spam_numbers.json")["numbers"],
        "hot_numbers": load("hot_numbers.json")["numbers"],
        "hot_ranges": load("hot_ranges.json")["ranges"],
        "domains": load("spam_domains.json")["domains"],
        "domain_review": load("spam_domains_review.json")["candidates"],
        "watch": load("community_watch.json")["numbers"],
        "merged_ids": load("merged_report_ids.json")["ids"],
        "pending": read_pending(data_dir)["numbers"],
        "summary": [line for line in merge.stdout.splitlines() if line.startswith("Merged:")],
        "queue_left": sorted(path.name for path in (data_dir / "reports").glob("*.json"))
        if (data_dir / "reports").exists()
        else [],
    }


def check_sealed_and_plain_reports_merge_alike() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        plain_dir, mixed_dir = Path(tmp) / "plain" / "data", Path(tmp) / "mixed" / "data"
        seed_reports(plain_dir)
        promotable_reports(plain_dir)
        # A copy, so both queues carry the same random report ids.
        shutil.copytree(plain_dir, mixed_dir)
        files = sorted((mixed_dir / "reports").glob("*.json"))
        for path in files[::2]:
            seal_file(path)
        assert sum(report_seal.is_sealed(json.loads(p.read_text(encoding="utf-8"))) for p in files) == len(files[::2])

        plain, mixed = drain_outputs(plain_dir), drain_outputs(mixed_dir)
        assert any(row["number"] == "+13129870555" for row in plain["database"]), plain["database"]
        assert plain["hot_numbers"], "the fixture puts numbers on the hot list"
        for name in plain:
            assert plain[name] == mixed[name], f"{name} differs:\nplain {plain[name]}\nmixed {mixed[name]}"
        assert not (mixed_dir / "reports" / "rejected").exists(), "a sealed report was quarantined"


def check_pending_ledger_round_trip_and_conversion() -> None:
    ledger = {
        "schema_version": 1,
        "retention_days": 30,
        "watch_retention_days": 90,
        "numbers": {
            "+12122340405": {
                "published": False,
                "entry": {
                    "number": "+12122340405",
                    "type": "phishing",
                    "reports": 0,
                    "first_seen": BASE_DAY,
                    "last_seen": BASE_DAY,
                    "description": "Community reported",
                    "sources": ["community"],
                },
                "events": [{"key": "id:3f1c9a52-7d4e-4b8a-9c1d-2e5f6a7b8c9d", "day": BASE_DAY, "bucket": BUCKETS[0], "count": 1}],
                "watch_events": [{"day": BASE_DAY, "bucket": BUCKETS[0], "device": BUCKETS[0]}],
                "not_spam_days": [],
            }
        },
    }
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        write_pending(data_dir, ledger)
        sealed = json.loads((data_dir / PENDING_FILE).read_text(encoding="utf-8"))
        assert report_seal.is_sealed(sealed) and "reported_at" not in sealed, sealed
        assert read_pending(data_dir) == ledger

    # The ledger is deflated before it's sealed, and one sealed before that still opens.
    rows = {f"+1212234{index:04d}": ledger["numbers"]["+12122340405"] for index in range(2000)}
    big = dict(ledger, numbers=rows)
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        write_pending(data_dir, big)
        path = data_dir / PENDING_FILE
        small = path.stat().st_size
        assert read_pending(data_dir) == big
        old = report_seal.seal(big, SEAL_PUBLIC_KEY)
        assert "zip" not in old, "only the ledger is compressed"
        write_json(path, old)
        assert read_pending(data_dir) == big
        assert small * 5 < path.stat().st_size, (small, path.stat().st_size)

    database = {"version": 1, "updated": BASE_DAY, "sources": ["community_reports"], "numbers": [], "prefixes": []}
    # With the key and without it: the first merge seals a plain ledger and removes it.
    for key_available in (True, False):
        with tempfile.TemporaryDirectory() as tmp:
            data_dir = Path(tmp) / "data"
            write_json(data_dir / "spam_numbers.json", database)
            plain = data_dir / report_seal.LEGACY_PENDING_FILENAME
            write_json(plain, ledger)
            env = {} if key_available else {report_seal.KEY_ENV: str(Path(tmp) / "no-key.pem")}
            result = run_script_result("merge_community_reports.py", data_dir, env_extra=env)
            assert result.returncode == 0, result.stderr
            assert not plain.exists(), "the plain ledger is still there"
            converted = read_pending(data_dir)["numbers"]
            assert converted["+12122340405"]["events"] == ledger["numbers"]["+12122340405"]["events"], converted

    # A plain ledger beside the sealed one is stale: the sealed one is read, the plain one removed.
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        write_json(data_dir / "spam_numbers.json", database)
        write_pending(data_dir, ledger)
        stale = json.loads(json.dumps(ledger))
        stale["numbers"]["+12122340406"] = stale["numbers"].pop("+12122340405")
        write_json(data_dir / report_seal.LEGACY_PENDING_FILENAME, stale)
        run_script("merge_community_reports.py", data_dir)
        assert set(read_pending(data_dir)["numbers"]) == {"+12122340405"}

    # No public key to seal with: the merge stops before it writes anything.
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        write_json(data_dir / "spam_numbers.json", database)
        plain = data_dir / report_seal.LEGACY_PENDING_FILENAME
        write_json(plain, ledger)
        public_file = data_dir / report_seal.PUBLIC_KEY_FILENAME
        public_file.write_text("# report_seal.py keygen prints what goes here\n", encoding="utf-8")
        before = plain.read_bytes()
        result = run_script_result("merge_community_reports.py", data_dir)
        assert result.returncode != 0, result.stdout
        assert len(stderr_lines(result)) == 1 and str(public_file) in result.stderr, result.stderr
        assert plain.read_bytes() == before and not (data_dir / PENDING_FILE).exists()

    # A tracked public key that isn't the private key's would seal a ledger nobody can open.
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        write_json(data_dir / "spam_numbers.json", database)
        write_pending(data_dir, ledger)
        public_file = data_dir / report_seal.PUBLIC_KEY_FILENAME
        public_file.write_text(report_seal.public_key_lines(other_private_key().public_key()), encoding="utf-8")
        before = (data_dir / PENDING_FILE).read_bytes()
        result = run_script_result("merge_community_reports.py", data_dir)
        assert result.returncode != 0, result.stdout
        assert str(public_file) in result.stderr, result.stderr
        assert (data_dir / PENDING_FILE).read_bytes() == before


def sealed_queue(reports_dir: Path, count: int, reported_at: str) -> None:
    reports_dir.mkdir(parents=True, exist_ok=True)
    for index in range(count):
        report = {
            "number": f"+1212234{index:04d}",
            "type": "spam",
            "reported_at": reported_at,
            "source": "community_app",
            "reporter_bucket": BUCKETS[index % len(BUCKETS)],
        }
        write_json(reports_dir / f"r_{index}.json", report_seal.seal(report, SEAL_PUBLIC_KEY))


def check_liveness_needs_no_key() -> None:
    import pipeline_liveness

    now = datetime.now(timezone.utc)
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        sealed_queue(data_dir / "reports", 12, now.isoformat())
        # Run without the key and without `cryptography`, as the weekly workflow does.
        env = os.environ.copy()
        env["CALLSHIELD_DATA_DIR"] = str(data_dir)
        env[report_seal.KEY_ENV] = str(Path(tmp) / "no-key.pem")
        code = (
            "import runpy, sys; sys.modules['cryptography'] = None; "
            f"sys.path.insert(0, {str(SCRIPTS_DIR)!r}); sys.argv = ['pipeline_liveness.py']; "
            f"runpy.run_path({str(SCRIPTS_DIR / 'pipeline_liveness.py')!r}, run_name='__main__')"
        )
        result = subprocess.run([sys.executable, "-c", code], env=env, text=True, capture_output=True, check=False)
        assert result.returncode == 0, result.stdout + result.stderr
        assert "12 file(s) pending" in result.stdout, result.stdout

        # The clock still ages a sealed queue by its clear reported_at.
        old = Path(tmp) / "old"
        sealed_queue(old, 3, (now - timedelta(days=30)).isoformat())
        reports, unreadable = pipeline_liveness.load_queue(old)
        assert unreadable == 0 and len(reports) == 3
        problems = pipeline_liveness.evaluate_queue_health(reports, None, unreadable, now=now)
        assert any("has waited 30 days" in problem for problem in problems), problems


def check_queue_digest_and_dedup_need_no_key() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        reports_dir = Path(tmp) / "reports"
        sealed_queue(reports_dir, 2, TIMES[0])
        first = report_queue_digest(reports_dir)
        envelope = json.loads((reports_dir / "r_0.json").read_text(encoding="utf-8"))
        assert parse_reported_at(envelope["reported_at"]) == datetime.fromisoformat(TIMES[0])
        sealed_queue(reports_dir, 2, TIMES[1])
        assert report_queue_digest(reports_dir) != first, "the digest didn't see a sealed file change"


def check_readers_stop_without_the_key() -> None:
    import probe_live_sources

    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        seed_reports(data_dir)
        sealed = sorted((data_dir / "reports").glob("*.json"))[0]
        seal_file(sealed)
        missing = Path(tmp) / "no-key.pem"
        no_key = {report_seal.KEY_ENV: str(missing)}
        for script, output in (("extract_spam_domains.py", "spam_domains.json"), ("generate_hot_list.py", "hot_numbers.json")):
            result = run_script_result(script, data_dir, env_extra=no_key)
            assert result.returncode != 0, f"{script} ran without the key: {result.stdout}"
            lines = stderr_lines(result)
            assert len(lines) == 1 and str(missing) in lines[0] and sealed.name in lines[0], (script, result.stderr)
            assert not (data_dir / output).exists(), f"{script} published without the key"

        # The merge too, once the feeds are current.
        run_script("extract_spam_domains.py", data_dir)
        run_script("generate_hot_list.py", data_dir)
        database = (data_dir / "spam_numbers.json").read_bytes()
        result = run_script_result("merge_community_reports.py", data_dir, env_extra=no_key)
        assert result.returncode != 0, result.stdout
        lines = stderr_lines(result)
        assert len(lines) == 1 and str(missing) in lines[0], result.stderr
        assert (data_dir / "spam_numbers.json").read_bytes() == database and sealed.exists()
        assert not (data_dir / PENDING_FILE).exists()

        # --seal-key names the key on the command line.
        result = run_script_result(
            "merge_community_reports.py", data_dir, ["--seal-key", str(SEAL_KEY_PATH)], env_extra=no_key
        )
        assert result.returncode == 0, result.stderr
        assert not sealed.exists(), "the merge didn't take the sealed report off the queue"

        # The live-source probe's pending sample reads the ledger, now sealed.
        saved = probe_live_sources.DATA
        probe_live_sources.DATA = data_dir
        try:
            errors = io.StringIO()
            with contextlib.redirect_stderr(errors), contextlib.redirect_stdout(io.StringIO()):
                code = probe_live_sources.main(["--sample", "--seal-key", str(missing)])
            assert code != 0 and str(missing) in errors.getvalue(), errors.getvalue()
            records = probe_live_sources.pending_ledger(report_seal.ReportOpener(SEAL_KEY_PATH))
            assert set(records) == set(read_pending(data_dir)["numbers"]), records
        finally:
            probe_live_sources.DATA = saved


def check_keygen() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        target = Path(tmp) / "nested" / "report-seal-private.pem"
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            assert report_seal.main(["keygen", "--out-private", str(target)]) == 0
        lines = out.getvalue().splitlines()
        assert [line.split(":", 1)[0] for line in lines] == ["key_id", "public_key"], lines
        assert "PRIVATE" not in out.getvalue()
        key = report_seal.load_private_key(target)
        assert key.key_size == 3072
        public_file = Path(tmp) / "report-seal-public.txt"
        public_file.write_text(out.getvalue(), encoding="utf-8")
        public_key, key_id = report_seal.read_public_key_file(public_file)
        assert key_id == lines[0].split(": ")[1] == report_seal.key_id_for(key.public_key())
        if os.name != "nt":
            assert (target.stat().st_mode & 0o777) == 0o600, oct(target.stat().st_mode)

        # `public` prints the same lines from the private key.
        again = io.StringIO()
        with contextlib.redirect_stdout(again):
            assert report_seal.main(["public", "--seal-key", str(target)]) == 0
        assert again.getvalue() == out.getvalue()

        # Never over an existing key.
        before = target.read_bytes()
        with contextlib.redirect_stderr(io.StringIO()) as errors:
            assert report_seal.main(["keygen", "--out-private", str(target)]) == 2
        assert "already exists" in errors.getvalue() and target.read_bytes() == before

        # A key_id line that doesn't match its key is refused.
        public_file.write_text(f"key_id: 0000000000000000\n{lines[1]}\n", encoding="utf-8")
        try:
            report_seal.read_public_key_file(public_file)
        except report_seal.SealError as error:
            assert "0000000000000000" in str(error)
        else:
            raise AssertionError("a wrong key_id line was accepted")


def check_reseal_moves_the_queue_to_a_new_key() -> None:
    new = other_private_key()
    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp) / "data"
        reports = data_dir / "reports"
        sealed_queue(reports, 3, TIMES[0])
        plain = reports / "r_plain.json"
        write_json(plain, {"number": "+12122340183", "reported_at": TIMES[0]})
        ledger = {"numbers": {"+12122340184": {"reports": 1}}}
        report_seal.write_pending_ledger(data_dir, ledger, SEAL_PUBLIC_KEY)
        sealed = [path for path in sorted(reports.glob("*.json")) if path != plain]
        opened = {path.name: SEAL_OPENER.read(path) for path in sealed}
        plain_before = plain.read_bytes()

        # One file neither key opens stops it before a byte is written.
        stranger = reports / "r_stranger.json"
        write_json(stranger, report_seal.seal({"number": "+12122340185"}, other_private_key().public_key()))
        before = {path.name: path.read_bytes() for path in reports.glob("*.json")}
        try:
            report_seal.reseal(data_dir, SEAL_OPENER.key, new)
        except report_seal.SealError as error:
            assert "r_stranger.json" in str(error), str(error)
        else:
            raise AssertionError("a file neither key opens was passed over")
        assert {path.name: path.read_bytes() for path in reports.glob("*.json")} == before
        stranger.unlink()

        # A run cut off after its first file picks up the rest.
        write_json(sealed[0], report_seal.seal(opened[sealed[0].name], new.public_key()))
        assert report_seal.reseal(data_dir, SEAL_OPENER.key, new) == (3, 1)
        for path in sealed:
            envelope = json.loads(path.read_text(encoding="utf-8"))
            assert report_seal.open_report(envelope, new) == opened[path.name]
            assert envelope["reported_at"] == opened[path.name]["reported_at"]
        envelope = json.loads((data_dir / PENDING_FILE).read_text(encoding="utf-8"))
        assert envelope["zip"] == report_seal.ZIP_DEFLATE and report_seal.open_report(envelope, new) == ledger
        assert plain.read_bytes() == plain_before
        assert report_seal.reseal(data_dir, SEAL_OPENER.key, new) == (0, 4)


CHECKS = [
    check_seal_round_trip,
    check_wrong_key_is_an_error_naming_the_key_id,
    check_sealed_and_plain_reports_merge_alike,
    check_pending_ledger_round_trip_and_conversion,
    check_liveness_needs_no_key,
    check_queue_digest_and_dedup_need_no_key,
    check_readers_stop_without_the_key,
    check_keygen,
    check_reseal_moves_the_queue_to_a_new_key,
]


def main() -> int:
    failed = 0
    for check in CHECKS:
        try:
            check()
        except Exception as error:  # noqa: BLE001 - report every check, then fail
            failed += 1
            print(f"FAIL {check.__name__}: {type(error).__name__}: {str(error)[:600]}")
        else:
            print(f"ok   {check.__name__}")
    print(f"{len(CHECKS) - failed} of {len(CHECKS)} checks passed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

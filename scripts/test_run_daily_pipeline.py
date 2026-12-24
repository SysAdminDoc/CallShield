#!/usr/bin/env python3
"""Tests for run_daily_pipeline.py: fake pipeline scripts, a real git clone and remote in a temp folder."""

from __future__ import annotations

import contextlib
import io
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from datetime import date
from pathlib import Path
from unittest import mock

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa

import feed_signing
import report_seal
import run_daily_pipeline as daily

TODAY = date(2026, 12, 24)
IMPORT = "import_all_sources.py"
HOT_LIST = "generate_hot_list.py"
DOMAINS = "extract_spam_domains.py"
MERGE = "merge_community_reports.py"
SIGN = "feed_signing.py"
SIGN_TEST = "test_feed_signing.py"
FULL_ORDER = [IMPORT, HOT_LIST, DOMAINS, MERGE, SIGN, SIGN_TEST]

FLOOD_LINES = [
    "=== Merge Community Reports ===",
    "Found 14 report files",
    "Flood check: 2 number(s) were sent together with other numbers by the same reporters,",
    "the shape a script leaves. Nothing was written.",
    "  +902129191500: 4 reporters, who also sent +902322412065 by 2",
    "  +902322412065: 4 reporters, who also sent +902129191500 by 2",
    "Hold them in data/spam_numbers_held.json and rerun, or rerun with --allow-floods if real people sent them.",
]


def pem(key) -> bytes:
    return key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
    )


def git(folder: Path, *args: str) -> str:
    done = subprocess.run(["git", *args], cwd=folder, capture_output=True, encoding="utf-8", check=False)
    if done.returncode != 0:
        raise AssertionError(f"git {' '.join(args)}: {done.stderr}")
    return done.stdout.strip()


def write(path: Path, content: object) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    text = content if isinstance(content, str) else json.dumps(content, indent=2)
    path.write_bytes((text + "\n").encode("utf-8"))


class FakeScripts:
    """Stands in for the pipeline scripts, writing the kinds of files each one writes."""

    def __init__(self, root: Path) -> None:
        self.root = root
        self.calls: list[tuple[str, tuple[str, ...]]] = []
        self.interpreters: set[str] = set()
        # script name -> (exit code, lines), or a function returning that pair
        self.results: dict[str, object] = {}
        self.reports_seen: list[str] = []

    @property
    def names(self) -> list[str]:
        return [name for name, _ in self.calls]

    def __call__(self, command: list[str], cwd: Path, emit) -> tuple[int, list[str]]:
        script = Path(command[1])
        self.interpreters.add(command[0])
        self.calls.append((script.name, tuple(command[2:])))
        assert Path(cwd) == self.root and script.parent == self.root / "scripts", command
        result = self.results.get(script.name)
        if callable(result):
            result = result()
        if result is None:
            self.write_outputs(script.name)
            result = (0, [f"{script.name} is done"])
        for line in result[1]:
            emit(line)
        return result[0], list(result[1])

    def write_outputs(self, name: str) -> None:
        data = self.root / "data"
        if name == IMPORT:
            self.import_succeeds("ftc_complaints", "fcc_complaints")
        elif name == HOT_LIST:
            write(data / "hot_numbers.json", {"generated": "today", "numbers": []})
        elif name == DOMAINS:
            write(data / "spam_domains.json", {"generated": "today", "domains": []})
        elif name == MERGE:
            for report in sorted((data / "reports").glob("*.json")):
                self.reports_seen.append(report.name)
                report.unlink()
            write(data / "spam_numbers.manifest.json", {"version": 8})
        elif name == SIGN:
            write(data / "hot_numbers.json.sig", "signature of today's hot list")

    def import_succeeds(self, *sources: str) -> None:
        data = self.root / "data"
        write(data / "spam_numbers.json", {"version": 8, "numbers": ["new"]})
        freshness = json.loads((data / "source-freshness.json").read_text(encoding="utf-8"))
        freshness["last_success"].update({source: "2026-12-24T06:00:00+00:00" for source in sources})
        write(data / "source-freshness.json", freshness)


class DailyRunTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.key_folder = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.key_folder.cleanup)
        folder = Path(cls.key_folder.name)
        cls.feed_key = folder / "feed.pem"
        cls.seal_key = folder / "seal.pem"
        cls.feed_key.write_bytes(pem(ec.generate_private_key(ec.SECP256R1())))
        cls.seal_key.write_bytes(pem(rsa.generate_private_key(public_exponent=65537, key_size=report_seal.KEY_BITS)))

    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name).resolve()
        self.log_file = self.folder / "logs" / "daily.log"
        self.origin = self.folder / "origin.git"
        self.folder.joinpath("origin.git").mkdir()
        git(self.origin, "init", "--quiet", "--bare", "--initial-branch=master")
        self.root = self.clone("clone")
        write(self.root / "app/Main.kt", "fun main() = Unit")
        write(self.root / "data/spam_numbers.json", {"version": 7, "numbers": []})
        write(self.root / "data/spam_numbers.manifest.json", {"version": 7})
        write(self.root / "data/hot_numbers.json", {"generated": "yesterday", "numbers": []})
        write(self.root / "data/spam_domains.json", {"generated": "yesterday", "domains": []})
        self.set_freshness("2026-12-23T06:00:00+00:00")
        write(self.root / "data/reports/r_first.json", {"sealed": 1})
        git(self.root, "add", "app", "data")
        git(self.root, "commit", "--quiet", "-m", "base")
        git(self.root, "push", "--quiet", "origin", "HEAD:refs/heads/master")
        self.scripts = FakeScripts(self.root)
        self.waits: list[float] = []
        environment = mock.patch.dict(
            os.environ, {feed_signing.KEY_ENV: str(self.feed_key), report_seal.KEY_ENV: str(self.seal_key)}
        )
        environment.start()
        self.addCleanup(environment.stop)

    def clone(self, name: str) -> Path:
        folder = self.folder / name
        settings = ("user.name=Tester", "user.email=tester@example.invalid", "core.autocrlf=false", "commit.gpgsign=false")
        options = [part for setting in settings for part in ("--config", setting)]
        git(self.folder, "clone", "--quiet", *options, str(self.origin), name)
        if not git(folder, "branch", "--list", "master"):
            git(folder, "symbolic-ref", "HEAD", "refs/heads/master")
        return folder

    def set_freshness(self, saracroche: str | None) -> None:
        last_success = {"fcc_complaints": "2026-12-19T00:00:32+00:00", "ftc_complaints": "2026-12-19T00:00:32+00:00"}
        if saracroche is not None:
            last_success["saracroche_prefixes"] = saracroche
        write(self.root / "data/source-freshness.json", {"schema_version": 2, "last_success": last_success})

    def commit_and_push(self, message: str = "setup") -> None:
        git(self.root, "commit", "--quiet", "--all", "-m", message)
        git(self.root, "push", "--quiet", "origin", "HEAD:refs/heads/master")

    def report_arrives(self, name: str) -> None:
        """The Worker commits a report on GitHub, which this clone hasn't seen."""
        worker = self.folder / "worker"
        if not worker.exists():
            self.clone("worker")
        git(worker, "pull", "--quiet", "--ff-only", "origin", "master")
        write(worker / f"data/reports/{name}", {"sealed": 1})
        git(worker, "add", "data/reports")
        git(worker, "commit", "--quiet", "-m", "Community report")
        git(worker, "push", "--quiet", "origin", "HEAD:refs/heads/master")

    def run_daily(self, *args: str) -> tuple[int, str]:
        with contextlib.redirect_stdout(io.StringIO()):
            code = daily.main(
                ["--log", str(self.log_file), *args],
                root=self.root,
                run_script=self.scripts,
                sleep=self.waits.append,
                today=TODAY,
            )
        log = self.log_file.read_text(encoding="utf-8") if self.log_file.exists() else ""
        return code, log

    def head(self) -> str:
        return git(self.root, "rev-parse", "HEAD")

    def published(self) -> str:
        return git(self.origin, "rev-parse", "master")

    def published_files(self) -> set[str]:
        return set(git(self.origin, "ls-tree", "-r", "--name-only", "master").splitlines())

    def assert_nothing_committed(self, before: str) -> None:
        self.assertEqual(before, self.head())
        self.assertEqual(before, self.published())

    # What a good run does

    def test_the_steps_run_in_order_and_one_data_commit_is_pushed(self) -> None:
        before = self.head()
        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertEqual(FULL_ORDER, self.scripts.names)
        self.assertEqual({sys.executable}, self.scripts.interpreters)
        self.assertEqual(("sign",), dict(self.scripts.calls)[SIGN])
        self.assertEqual(self.head(), self.published())
        self.assertEqual(before, git(self.root, "rev-parse", "HEAD^"))
        subject = git(self.root, "log", "-1", "--format=%s")
        self.assertEqual("data: refresh FCC and FTC and merge the report queue (database v8)", subject)
        changed = git(self.root, "show", "--name-only", "--format=", "HEAD").splitlines()
        self.assertIn("data/spam_numbers.json", changed)
        self.assertIn("data/hot_numbers.json.sig", changed)
        self.assertIn("data/reports/r_first.json", changed)
        self.assertTrue(all(path.startswith("data/") for path in changed), changed)
        self.assertEqual("", git(self.root, "status", "--porcelain"))

    def test_the_import_never_gets_a_record_limit(self) -> None:
        self.run_daily()
        self.assertEqual((), dict(self.scripts.calls)[IMPORT])

    def test_work_outside_data_is_neither_committed_nor_touched(self) -> None:
        write(self.root / "app/Main.kt", "fun main() = println(1)")
        write(self.root / "app/Staged.kt", "class Staged")
        git(self.root, "add", "app/Staged.kt")
        self.report_arrives("r_second.json")

        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertEqual(self.head(), self.published())
        self.assertNotIn("app/Staged.kt", self.published_files())
        self.assertEqual(
            ["A  app/Staged.kt", "M app/Main.kt"],
            sorted(line.strip() for line in git(self.root, "status", "--porcelain").splitlines()),
        )
        self.assertIn("println(1)", (self.root / "app/Main.kt").read_text(encoding="utf-8"))

    def test_reports_that_reached_github_are_fetched_before_the_first_step(self) -> None:
        self.report_arrives("r_second.json")
        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertEqual(["r_first.json", "r_second.json"], self.scripts.reports_seen)

    def test_no_import_skips_only_the_import(self) -> None:
        code, log = self.run_daily("--no-import")

        self.assertEqual(0, code, log)
        self.assertEqual(FULL_ORDER[1:], self.scripts.names)
        self.assertEqual(
            "data: merge the report queue (database v8)", git(self.root, "log", "-1", "--format=%s")
        )

    def test_no_push_commits_and_the_next_run_publishes_both(self) -> None:
        before = self.published()
        code, log = self.run_daily("--no-push")
        self.assertEqual(0, code, log)
        self.assertEqual(before, self.published())
        self.assertEqual(before, git(self.root, "rev-parse", "HEAD^"))

        self.report_arrives("r_second.json")
        code, log = self.run_daily("--no-import")
        self.assertEqual(0, code, log)
        self.assertEqual(self.head(), self.published())
        subjects = git(self.origin, "log", "--format=%s", f"{before}..master").splitlines()
        self.assertEqual(3, len(subjects), subjects)
        self.assertEqual(2, sum(subject.startswith("data:") for subject in subjects), subjects)

    # Saracroche's ten days

    def test_saracroche_joins_the_import_once_it_is_ten_days_old(self) -> None:
        for last_import, expected in (
            ("2026-12-15T23:59:59+00:00", ()),
            ("2026-12-14T23:59:59+00:00", ("--include-saracroche",)),
            ("2026-11-01T00:00:00+00:00", ("--include-saracroche",)),
            ("not a date", ("--include-saracroche",)),
            (None, ("--include-saracroche",)),
        ):
            with self.subTest(last_import=last_import):
                self.set_freshness(last_import)
                step = daily.pipeline_steps(self.root / "data", TODAY, with_import=True)[0]
                self.assertEqual((IMPORT, expected), (step.script, step.args))

    def test_the_run_itself_applies_the_ten_day_rule(self) -> None:
        self.set_freshness("2026-12-14T06:00:00+00:00")
        self.commit_and_push()
        self.scripts.results[IMPORT] = lambda: (
            self.scripts.import_succeeds("fcc_complaints", "ftc_complaints", "saracroche_prefixes"),
            (0, []),
        )[1]
        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertEqual(("--include-saracroche",), dict(self.scripts.calls)[IMPORT])
        self.assertIn("refresh FCC, FTC and Saracroche and merge", git(self.root, "log", "-1", "--format=%s"))

    # An import that loses the network

    def test_an_import_stopped_by_a_429_goes_on_to_the_next_steps(self) -> None:
        self.scripts.results[IMPORT] = (
            1,
            ["Traceback (most recent call last):", "requests.exceptions.HTTPError: 429 Client Error: Too Many Requests"],
        )
        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertEqual(FULL_ORDER, self.scripts.names)
        self.assertEqual("data: merge the report queue (database v8)", git(self.root, "log", "-1", "--format=%s"))

    def test_a_source_that_did_not_answer_is_named_and_left_out_of_the_subject(self) -> None:
        # The importer itself exits 0 when the FTC runs out: it keeps the cursor and reads on.
        def ftc_unavailable():
            self.scripts.import_succeeds("fcc_complaints")
            return 0, ["  FTC unavailable; preserving the previous cursor (FTC returned HTTP 429 after 4 attempts)"]

        self.scripts.results[IMPORT] = ftc_unavailable
        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertIn("Not refreshed: FTC", log)
        self.assertIn("data: refresh FCC and merge", git(self.root, "log", "-1", "--format=%s"))

    def test_an_import_that_fails_for_another_reason_stops_the_run(self) -> None:
        before = self.head()
        for lines in (["KeyError: 'numbers'"], ["429 rows read", *["later"] * 20, "MemoryError"]):
            with self.subTest(lines=lines):
                self.scripts.calls.clear()
                self.scripts.results[IMPORT] = (1, lines)
                code, log = self.run_daily()
                self.assertEqual(1, code)
                self.assertEqual([IMPORT], self.scripts.names)
                self.assertIn("Stopped: import_all_sources.py failed (exit 1)", log)
                self.assert_nothing_committed(before)

    def test_a_network_failure_after_the_import_wrote_something_stops_the_run(self) -> None:
        def half_written():
            write(self.root / "data/spam_numbers.json", {"version": 8})
            return 1, ["ConnectionError: Max retries exceeded"]

        before = self.head()
        self.scripts.results[IMPORT] = half_written
        code, log = self.run_daily()

        self.assertEqual(1, code)
        self.assertEqual([IMPORT], self.scripts.names)
        self.assert_nothing_committed(before)

    # Stops before the commit

    def test_a_flood_stop_from_the_merge_commits_nothing_and_logs_the_numbers(self) -> None:
        before = self.head()
        self.scripts.results[MERGE] = (2, FLOOD_LINES)
        code, log = self.run_daily()

        self.assertEqual(2, code)
        self.assertEqual([IMPORT, HOT_LIST, DOMAINS, MERGE], self.scripts.names)
        self.assert_nothing_committed(before)
        self.assertEqual("", git(self.root, "diff", "--cached", "--name-only"))
        verdict = log[log.index("Stopped: ") :]
        self.assertIn("merge_community_reports.py", verdict)
        self.assertIn("+902129191500: 4 reporters", verdict)
        self.assertIn("+902322412065: 4 reporters", verdict)

    def test_a_flood_stop_from_the_hot_list_ends_the_run_there(self) -> None:
        before = self.head()
        self.scripts.results[HOT_LIST] = (2, FLOOD_LINES)
        code, log = self.run_daily()

        self.assertEqual(2, code)
        self.assertEqual([IMPORT, HOT_LIST], self.scripts.names)
        self.assert_nothing_committed(before)
        self.assertIn("+902129191500: 4 reporters", log[log.index("Stopped: ") :])

    def test_a_refused_empty_feed_says_why(self) -> None:
        reason = "ERROR: refusing to collapse hot_numbers.json: 0 numbers would replace 3; minimum is 1."
        self.scripts.results[HOT_LIST] = (2, ["=== CallShield Hot List Generator ===", reason])
        code, log = self.run_daily()

        self.assertEqual(2, code)
        self.assertIn(reason, log[log.index("Stopped: ") :])

    def test_any_failing_step_stops_before_the_commit_and_is_named(self) -> None:
        before = self.head()
        for failing in (HOT_LIST, DOMAINS, MERGE, SIGN, SIGN_TEST):
            with self.subTest(failing=failing):
                self.scripts.calls.clear()
                self.scripts.results = {failing: (1, ["Traceback", "ValueError: broken"])}
                code, log = self.run_daily()
                self.assertEqual(1, code)
                self.assertEqual(FULL_ORDER[: FULL_ORDER.index(failing) + 1], self.scripts.names)
                self.assertIn(f"Stopped: {failing} failed (exit 1)", log)
                self.assert_nothing_committed(before)
                # What the earlier steps wrote stays for a person to look at.
                self.assertNotEqual("", git(self.root, "status", "--porcelain", "--", "data"))
                git(self.root, "checkout", "--quiet", "--", "data")
                git(self.root, "clean", "--quiet", "--force", "--", "data")

    def test_dry_run_prints_the_plan_and_runs_nothing(self) -> None:
        before = self.head()
        write(self.root / "data/hot_numbers.json", {"dirty": True})
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed), mock.patch.object(subprocess, "Popen", side_effect=AssertionError):
            code = daily.main(["--dry-run"], root=self.root, run_script=self.scripts, today=TODAY)

        self.assertEqual(0, code)
        self.assertEqual([], self.scripts.calls)
        self.assert_nothing_committed(before)
        positions = [printed.getvalue().index(name) for name in FULL_ORDER]
        self.assertEqual(sorted(positions), positions)

    # Refusals at the start

    def assert_refused(self, *expected: str) -> None:
        before = self.head()
        published = self.published()
        code, log = self.run_daily()
        self.assertEqual(1, code)
        self.assertEqual([], self.scripts.calls)
        self.assertEqual((before, published), (self.head(), self.published()))
        for text in expected:
            self.assertIn(text, log)

    def test_changes_under_data_refuse_the_run(self) -> None:
        write(self.root / "data/hot_numbers.json", {"edited": True})
        self.assert_refused("data/hot_numbers.json")

    def test_a_staged_or_new_file_under_data_refuses_the_run(self) -> None:
        write(self.root / "data/spam_numbers_held.json", {"held": []})
        self.assert_refused("data/spam_numbers_held.json")
        git(self.root, "add", "data/spam_numbers_held.json")
        self.assert_refused("data/spam_numbers_held.json")

    def test_an_untracked_report_does_not_refuse_the_run_and_is_not_committed(self) -> None:
        write(self.root / "data/reports/rejected/r_broken.json", "not json")
        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertNotIn("data/reports/rejected/r_broken.json", self.published_files())

    def test_a_missing_key_refuses_the_run_and_is_named(self) -> None:
        missing = str(self.folder / "nowhere.pem")
        with mock.patch.dict(os.environ, {feed_signing.KEY_ENV: missing}):
            self.assert_refused("feed signing key", missing)
        self.log_file.unlink()
        with mock.patch.dict(os.environ, {report_seal.KEY_ENV: missing}):
            self.assert_refused("report seal key", missing)
        self.assertNotIn("feed signing key", self.log_file.read_text(encoding="utf-8"))

    def test_another_branch_refuses_the_run(self) -> None:
        git(self.root, "checkout", "--quiet", "-b", "feature")
        self.assert_refused("master")

    def test_a_file_being_edited_that_github_changed_too_refuses_the_run(self) -> None:
        self.clone("other")
        write(self.folder / "other/app/Main.kt", "fun main() = println(2)")
        git(self.folder / "other", "commit", "--quiet", "--all", "-m", "feat: print two")
        git(self.folder / "other", "push", "--quiet", "origin", "HEAD:refs/heads/master")
        write(self.root / "app/Main.kt", "fun main() = println(1)")

        self.assert_refused("app/Main.kt")
        self.assertIn("println(1)", (self.root / "app/Main.kt").read_text(encoding="utf-8"))

    def test_unpushed_work_outside_data_refuses_the_run(self) -> None:
        write(self.root / "app/Main.kt", "fun main() = TODO()")
        git(self.root, "commit", "--quiet", "--all", "-m", "feat: half done")
        self.assert_refused("feat: half done")

    def test_a_fresh_lock_refuses_and_a_stale_one_is_taken_over(self) -> None:
        lock = self.root / ".git" / daily.LOCK_NAME
        lock.write_text("someone else", encoding="utf-8")
        self.assert_refused(daily.LOCK_NAME)
        self.assertEqual("someone else", lock.read_text(encoding="utf-8"))

        old = time.time() - daily.LOCK_FRESH_SECONDS - 60
        os.utime(lock, (old, old))
        code, log = self.run_daily()
        self.assertEqual(0, code, log)
        self.assertFalse(lock.exists())

    def test_the_lock_is_gone_after_a_stopped_run(self) -> None:
        self.scripts.results[HOT_LIST] = (1, [])
        self.run_daily()
        self.assertFalse((self.root / ".git" / daily.LOCK_NAME).exists())

    # Publishing while reports keep arriving

    def push_fails_first(self, times: int):
        """A report lands between this run's fetch and its push, `times` times over."""
        real = daily.Git.run
        remaining = [times]

        def run(repo, *args, **kwargs):
            if args[0] == "push" and remaining[0]:
                remaining[0] -= 1
                self.report_arrives(f"r_race{remaining[0]}.json")
            return real(repo, *args, **kwargs)

        return mock.patch.object(daily.Git, "run", autospec=True, side_effect=run)

    def test_a_report_that_arrives_mid_run_goes_under_the_data_commit(self) -> None:
        def merge_while_a_report_arrives():
            self.scripts.write_outputs(MERGE)
            self.report_arrives("r_late.json")
            return 0, []

        self.scripts.results[MERGE] = merge_while_a_report_arrives
        code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertEqual(self.head(), self.published())
        subjects = git(self.origin, "log", "-2", "--format=%s", "master").splitlines()
        self.assertEqual("Community report", subjects[1])
        self.assertIn("data/reports/r_late.json", self.published_files())
        self.assertNotIn("data/reports/r_first.json", self.published_files())
        self.assertTrue((self.root / "data/reports/r_late.json").is_file())
        self.assertEqual("", git(self.root, "status", "--porcelain"))
        self.assertEqual("Tester <tester@example.invalid>", git(self.root, "log", "-1", "--format=%an <%ae>"))
        stored = subprocess.run(["git", "cat-file", "commit", "HEAD"], cwd=self.root, capture_output=True, check=True)
        self.assertNotIn(b"\r", stored.stdout)

    def test_a_push_that_loses_the_race_is_retried(self) -> None:
        with self.push_fails_first(2):
            code, log = self.run_daily()

        self.assertEqual(0, code, log)
        self.assertEqual(2, len(self.waits))
        self.assertEqual(self.head(), self.published())
        self.assertLessEqual({"data/reports/r_race0.json", "data/reports/r_race1.json"}, self.published_files())

    def test_a_push_that_never_lands_keeps_the_commit_and_fails(self) -> None:
        with self.push_fails_first(daily.PUSH_ATTEMPTS):
            code, log = self.run_daily()

        self.assertEqual(1, code)
        self.assertEqual(daily.PUSH_ATTEMPTS - 1, len(self.waits))
        self.assertIn("Stopped: the push", log)
        self.assertTrue(git(self.root, "log", "-1", "--format=%s").startswith("data:"))
        self.assertEqual("", git(self.root, "status", "--porcelain"))

    def test_a_conflicting_change_on_github_stops_the_push_and_leaves_the_clone_alone(self) -> None:
        def someone_else_publishes():
            self.scripts.write_outputs(SIGN_TEST)
            other = self.clone("other")
            write(other / "data/hot_numbers.json", {"generated": "elsewhere"})
            git(other, "commit", "--quiet", "--all", "-m", "data: another run")
            git(other, "push", "--quiet", "origin", "HEAD:refs/heads/master")
            return 0, []

        self.scripts.results[SIGN_TEST] = someone_else_publishes
        code, log = self.run_daily()

        self.assertEqual(1, code)
        self.assertIn("data/hot_numbers.json", log[log.index("Stopped: ") :])
        self.assertEqual("data: another run", git(self.origin, "log", "-1", "--format=%s", "master"))
        self.assertTrue(git(self.root, "log", "-1", "--format=%s").startswith("data: refresh"))
        self.assertEqual("", git(self.root, "status", "--porcelain"))
        self.assertEqual("master", git(self.root, "symbolic-ref", "--short", "HEAD"))

    # The log

    def test_a_key_in_a_source_error_never_reaches_the_log(self) -> None:
        self.scripts.results[IMPORT] = (
            1,
            ["ConnectionError: Max retries exceeded with url: /v0/dnc-complaints?api_key=abc123SECRET&offset=50"],
        )
        _, log = self.run_daily()

        self.assertIn("Max retries exceeded", log)
        self.assertNotIn("abc123SECRET", log)

    def test_the_log_is_appended_to(self) -> None:
        write(self.log_file, "yesterday's run")
        _, log = self.run_daily("--no-import")
        self.assertTrue(log.startswith("yesterday's run"))
        self.assertIn("merge_community_reports.py is done", log)

    def test_an_unexpected_error_is_logged(self) -> None:
        def broken():
            raise RuntimeError("disk on fire")

        self.scripts.results[HOT_LIST] = broken
        code, log = self.run_daily()
        self.assertEqual(1, code)
        self.assertIn("RuntimeError: disk on fire", log)


class RunScriptTest(unittest.TestCase):
    def test_output_is_passed_on_line_by_line_with_the_exit_code(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            script = Path(folder) / "child.py"
            script.write_text(
                "import sys\nprint('+905 \u0130stanbul \u2014 \u202a\u4e2d')\nprint('to stderr', file=sys.stderr)\nsys.exit(2)\n",
                encoding="utf-8",
            )
            seen: list[str] = []
            code, lines = daily.run_script([sys.executable, str(script)], Path(folder), seen.append)

        self.assertEqual(2, code)
        self.assertEqual(["+905 \u0130stanbul \u2014 \u202a\u4e2d", "to stderr"], lines)
        self.assertEqual(lines, seen)


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Run the daily data pipeline and publish what it wrote.

Phones poll the hot list every 30 minutes, but the feeds change only when the
import, the generators, the merge and the signing run in the right order on the
machine that holds the keys. This is that order as one command, so Windows Task
Scheduler can run it (see register-daily-pipeline.ps1):

  1. import_all_sources.py       FTC and FCC in one run, plus Saracroche when its
                                 last import is ten or more days old
  2. generate_hot_list.py
  3. extract_spam_domains.py
  4. merge_community_reports.py
  5. feed_signing.py sign
  6. test_feed_signing.py
  7. commit data/ with a `data:` subject and push

    python scripts/run_daily_pipeline.py                # the whole run
    python scripts/run_daily_pipeline.py --dry-run      # print the plan, run nothing
    python scripts/run_daily_pipeline.py --no-import    # skip step 1
    python scripts/run_daily_pipeline.py --no-push      # commit, but don't publish

The clone is brought up to origin/master before step 1, because the Worker
commits reports on GitHub and the hot list counts only the last 24 hours.

A source that answers 429 or drops the network ends only its own part of the
import: its cursor stays saved and the run goes on. Exit code 2 from the hot
list or the merge (their flood check, or a feed they refuse to empty) ends the
run with exit code 2, and any other failing step ends it with 1. Either way
nothing is committed or pushed, and what the earlier steps wrote stays in data/
for a person to look at. Until that's committed or put back, the next run
refuses to start.

It never stashes and never resets. The commit goes on top of origin/master the
way a rebase would put it, but the clone moves only once GitHub has taken the
push, and files being edited outside data/ stay as they are.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import time
import traceback
from collections.abc import Callable
from dataclasses import dataclass
from datetime import date, datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REMOTE = "origin"
BRANCH = "master"
UPSTREAM = f"refs/remotes/{REMOTE}/{BRANCH}"

IMPORT = "import_all_sources.py"
HOT_LIST = "generate_hot_list.py"
MERGE = "merge_community_reports.py"
# Exit code 2 from these is a refusal to publish, not a crash.
REFUSING_STEPS = frozenset({HOT_LIST, MERGE})

SARACROCHE_EVERY_DAYS = 10
SOURCE_LABELS = {"fcc_complaints": "FCC", "ftc_complaints": "FTC", "saracroche_prefixes": "Saracroche"}

LOCK_NAME = "callshield-daily-pipeline.lock"
# A keyed FTC catch-up can read for nearly six hours. A lock older than this was
# left by a run that was killed. register-daily-pipeline.ps1 ends the task at
# the same age.
LOCK_FRESH_SECONDS = 12 * 60 * 60

# The Worker commits a report every few minutes, so a push can lose the race.
PUSH_ATTEMPTS = 5
PUSH_RETRY_SECONDS = 10

# The last lines of an import that died because a source or the network did.
NETWORK_FAILURE = re.compile(
    r"\b429\b|Too Many Requests|ConnectionError|ConnectionReset|ConnectTimeout|ReadTimeout|TimeoutError|timed out"
    r"|Max retries exceeded|getaddrinfo failed|Name or service not known|RemoteDisconnected|ChunkedEncodingError"
    r"|SSLError",
    re.IGNORECASE,
)
# A failed request names its URL, and the FTC's carries the key.
API_KEY_IN_URL = re.compile(r"(api_key=)[^&\s'\")]+", re.IGNORECASE)

# Without this flag every child opens a console window when the task runs the
# command with pythonw.exe.
NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)

ScriptRunner = Callable[[list[str], Path, Callable[[str], None]], "tuple[int, list[str]]"]


class Stopped(Exception):
    """The run can't go on. Nothing more is written, committed or pushed."""

    def __init__(self, reason: str, code: int = 1) -> None:
        super().__init__(reason)
        self.code = code


@dataclass(frozen=True)
class Step:
    script: str
    does: str
    args: tuple[str, ...] = ()

    def __str__(self) -> str:
        return " ".join((self.script, *self.args))


class Log:
    """Prints each line and appends it to the log file. pythonw.exe has no stdout to print to."""

    def __init__(self, path: Path | None) -> None:
        self._file = None
        if path is not None:
            path.parent.mkdir(parents=True, exist_ok=True)
            self._file = path.open("a", encoding="utf-8", errors="backslashreplace")

    def raw(self, line: str) -> None:
        line = API_KEY_IN_URL.sub(r"\1***", line)
        for stream in (sys.stdout, self._file):
            if stream is not None:
                print(line, file=stream, flush=True)

    def say(self, text: str) -> None:
        self.raw(f"[{datetime.now().astimezone().isoformat(timespec='seconds')}] {text}")

    def close(self) -> None:
        if self._file is not None:
            self._file.close()


def run_script(command: list[str], cwd: Path, emit: Callable[[str], None]) -> tuple[int, list[str]]:
    """Run one pipeline script, passing its output on as it comes. Returns the exit code and the lines."""
    # The scripts print names from the reports and feeds. Into a pipe, Windows
    # would encode them as cp1252 and stop at the first one it can't.
    environment = {**os.environ, "PYTHONIOENCODING": "utf-8:backslashreplace", "PYTHONUNBUFFERED": "1"}
    lines: list[str] = []
    with subprocess.Popen(
        command,
        cwd=cwd,
        env=environment,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        encoding="utf-8",
        errors="backslashreplace",
        creationflags=NO_WINDOW,
    ) as process:
        try:
            for line in process.stdout or ():
                lines.append(line.rstrip("\r\n"))
                emit(lines[-1])
        except BaseException:
            process.kill()
            raise
    return process.returncode, lines


class Git:
    """Git in one clone, set up to fail where it would otherwise wait for an answer."""

    def __init__(self, root: Path) -> None:
        self.root = root
        self.environment = {
            **os.environ,
            "GIT_TERMINAL_PROMPT": "0",
            "GCM_INTERACTIVE": "never",
            "GIT_ASK_YESNO": "false",
            "GIT_ADVICE": "0",
            "GIT_LITERAL_PATHSPECS": "1",
        }

    def run(
        self, *args: str, stdin: str = "", environment: dict[str, str] | None = None
    ) -> subprocess.CompletedProcess[str]:
        # Bytes both ways: text mode would write a commit message with CRLF line ends on Windows.
        done = subprocess.run(
            ["git", *args],
            cwd=self.root,
            env={**self.environment, **(environment or {})},
            input=stdin.encode("utf-8", "surrogateescape"),
            capture_output=True,
            creationflags=NO_WINDOW,
            check=False,
        )
        printed, complained = (stream.decode("utf-8", "surrogateescape") for stream in (done.stdout, done.stderr))
        return subprocess.CompletedProcess(done.args, done.returncode, printed, complained)

    def out(self, *args: str, stdin: str = "", environment: dict[str, str] | None = None) -> str:
        done = self.run(*args, stdin=stdin, environment=environment)
        if done.returncode != 0:
            raise Stopped(f"git {args[0]} failed: {_complaint(done)}")
        return done.stdout.removesuffix("\n")

    def data_changes(self) -> list[str]:
        """Paths under data/ that differ from HEAD, leaving out report files git doesn't track."""
        listing = self.out("status", "--porcelain=v1", "-z", "--no-renames", "--untracked-files=all", "--", "data")
        entries = [(entry[:2], entry[3:]) for entry in listing.split("\0") if entry]
        return [path for state, path in entries if not (state == "??" and path.startswith("data/reports/"))]


def _complaint(done: subprocess.CompletedProcess[str]) -> str:
    return (done.stderr or done.stdout).strip() or f"exit code {done.returncode}"


def _read_json(path: Path) -> dict:
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return payload if isinstance(payload, dict) else {}


def last_imports(data_dir: Path) -> dict[str, str]:
    """When each source was last imported, from data/source-freshness.json."""
    recorded = _read_json(data_dir / "source-freshness.json").get("last_success")
    return recorded if isinstance(recorded, dict) else {}


def saracroche_due(data_dir: Path, today: date) -> bool:
    """True when Saracroche's last import is ten or more UTC days old, or no date for it can be read."""
    stamp = last_imports(data_dir).get("saracroche_prefixes")
    try:
        imported = datetime.fromisoformat(str(stamp).replace("Z", "+00:00"))
    except ValueError:
        return True
    if imported.tzinfo is not None:
        imported = imported.astimezone(timezone.utc)
    return (today - imported.date()).days >= SARACROCHE_EVERY_DAYS


def pipeline_steps(data_dir: Path, today: date, *, with_import: bool) -> list[Step]:
    steps = [
        Step(HOT_LIST, "rebuild the trending numbers and ranges"),
        Step("extract_spam_domains.py", "rebuild the spam domain feed"),
        Step(MERGE, "fold the queued reports into the database"),
        Step("feed_signing.py", "sign the feeds that changed", ("sign",)),
        Step("test_feed_signing.py", "check every signature"),
    ]
    if with_import:
        # Never with --max: a new number needs its FTC and FCC rows in one run.
        due = saracroche_due(data_dir, today)
        steps.insert(
            0,
            Step(
                IMPORT,
                "import the FTC and FCC complaints" + (" and the Saracroche ranges" if due else ""),
                ("--include-saracroche",) if due else (),
            ),
        )
    return steps


def imported_sources(steps: list[Step]) -> list[str]:
    """The sources this run's import asks for."""
    if steps[0].script != IMPORT:
        return []
    return [label for label in SOURCE_LABELS.values() if label != "Saracroche" or steps[0].args]


def lost_the_network(lines: list[str]) -> bool:
    """True when the last lines of a failed import say a source or the network stopped it."""
    ending = [line for line in lines if line.strip()][-3:]
    return any(NETWORK_FAILURE.search(line) for line in ending)


def refusal_lines(lines: list[str]) -> list[str]:
    """What an exit code 2 was about: the flood check's lines with its numbers, else the errors, else the ending."""
    for index, line in enumerate(lines):
        if line.startswith("Flood check:"):
            return lines[index:]
    return [line for line in lines if line.startswith("ERROR:")] or lines[-5:]


def missing_keys() -> list[str]:
    """One line for each private key the run needs and can't load."""
    import feed_signing
    import report_seal

    problems = []
    try:
        feed_signing.load_private_key()
    except (OSError, TypeError, ValueError) as error:
        problems.append(f"The feed signing key can't be loaded: {error}")
    try:
        report_seal.load_private_key()
    except report_seal.SealError as error:
        problems.append(f"The report seal key can't be loaded: {error}")
    return problems


def commit_subject(refreshed: list[str], data_dir: Path) -> str:
    """`data: refresh FCC and FTC and merge the report queue (database v73)`, naming only what this run refreshed."""
    work = "merge the report queue"
    if refreshed:
        names = refreshed[0] if len(refreshed) == 1 else f"{', '.join(refreshed[:-1])} and {refreshed[-1]}"
        work = f"refresh {names} and {work}"
    version = _read_json(data_dir / "spam_numbers.manifest.json").get("version")
    return f"data: {work}" + (f" (database v{version})" if isinstance(version, int) else "")


class Lock:
    """One run at a time in this clone. The file sits in the git folder, which git never tracks."""

    def __init__(self, path: Path) -> None:
        self.path = path

    def acquire(self) -> str | None:
        """Take the lock. Returns a note when a stale one was taken over."""
        note = None
        try:
            age = time.time() - self.path.stat().st_mtime
        except FileNotFoundError:
            pass
        else:
            if age < LOCK_FRESH_SECONDS:
                raise Stopped(
                    f"another run holds {self.path} (started or last active {age / 60:.0f} minutes ago). "
                    "Delete the file if that run is gone"
                )
            note = f"Took over a lock {age / 3600:.0f} hours old, left by a run that never finished"
            self.path.unlink(missing_ok=True)
        try:
            with self.path.open("x", encoding="utf-8") as lock_file:
                lock_file.write(f"pid {os.getpid()}\n")
        except FileExistsError:
            raise Stopped(f"another run took {self.path} just now") from None
        return note

    def refresh(self) -> None:
        os.utime(self.path)

    def release(self) -> None:
        self.path.unlink(missing_ok=True)


class DailyRun:
    def __init__(self, root: Path, log: Log, runner: ScriptRunner, sleep: Callable[[float], None], today: date) -> None:
        self.root = root
        self.data = root / "data"
        self.log = log
        self.runner = runner
        self.sleep = sleep
        self.today = today
        self.git = Git(root)

    def run(self, *, with_import: bool, push: bool) -> None:
        git_folder = Path(self.git.out("rev-parse", "--path-format=absolute", "--git-common-dir"))
        self.lock = Lock(git_folder / LOCK_NAME)
        if note := self.lock.acquire():
            self.log.say(note)
        try:
            self.check_the_start()
            self.catch_up(push=push)
            steps = pipeline_steps(self.data, self.today, with_import=with_import)
            before = last_imports(self.data)
            self.run_steps(steps)
            after = last_imports(self.data)
            refreshed = [label for source, label in SOURCE_LABELS.items() if after.get(source) != before.get(source)]
            if late := [label for label in imported_sources(steps) if label not in refreshed]:
                self.log.say(f"Not refreshed: {', '.join(late)}. The next import reads on from where the last good one ended")
            self.commit(refreshed)
            if push:
                self.publish()
            else:
                self.log.say("Not pushed (--no-push)")
        finally:
            self.lock.release()

    def require_branch(self) -> None:
        current = self.git.run("symbolic-ref", "--quiet", "--short", "HEAD").stdout.strip()
        if current != BRANCH:
            raise Stopped(f"the clone is on {current or 'no branch'}, and the feeds are published from {BRANCH}")

    def check_the_start(self) -> None:
        self.require_branch()
        problems = missing_keys()
        if changed := self.git.data_changes():
            shown = ", ".join(changed[:10]) + (f" and {len(changed) - 10} more" if len(changed) > 10 else "")
            problems.append(f"data/ has changes that aren't committed: {shown}. Commit them or put them back first")
        if problems:
            raise Stopped("\n  ".join(["can't start.", *problems]))

    def catch_up(self, *, push: bool) -> None:
        """Bring the clone to origin/master, with any data commit that was never pushed on top."""
        self.fetch()
        top = self.replay(push=push)
        if top != self.git.out("rev-parse", "HEAD"):
            self.move_to(top)
        self.log.say(f"The clone is at {top[:10]}")

    def run_steps(self, steps: list[Step]) -> None:
        for number, step in enumerate(steps, start=1):
            self.lock.refresh()
            self.log.say(f"Step {number} of {len(steps)}: {step}")
            command = [sys.executable, str(self.root / "scripts" / step.script), *step.args]
            code, lines = self.runner(command, self.root, self.log.raw)
            if code == 0:
                continue
            if step.script == IMPORT and lost_the_network(lines) and not self.git.data_changes():
                self.log.say("The import lost its source or the network and wrote nothing. Going on without it")
                continue
            if code == 2 and step.script in REFUSING_STEPS:
                raise Stopped(
                    "\n".join([f"{step.script} refused to publish (exit 2). Nothing was committed.", *refusal_lines(lines)]),
                    code=2,
                )
            ending = next((line.strip() for line in reversed(lines) if line.strip()), "it printed nothing")
            raise Stopped(
                f"{step.script} failed (exit {code}): {ending}\n"
                "Nothing was committed. What the run wrote is still in data/"
            )

    def commit(self, refreshed: list[str]) -> None:
        self.require_branch()
        paths = self.git.data_changes()
        if not paths:
            self.log.say("Nothing under data/ changed")
            return
        listed = "\0".join(paths)
        from_stdin = ("--pathspec-from-file=-", "--pathspec-file-nul")
        self.git.out("add", *from_stdin, stdin=listed)
        subject = commit_subject(refreshed, self.data)
        # With paths named, git commits those alone and leaves anything else staged as it is.
        self.git.out("commit", "--quiet", "-m", subject, *from_stdin, stdin=listed)
        self.log.say(f"Committed {len(paths)} files: {subject}")

    def fetch(self) -> None:
        self.git.out("fetch", "--quiet", REMOTE, f"+refs/heads/{BRANCH}:{UPSTREAM}")

    def replay(self, *, push: bool) -> str:
        """The commits origin/master lacks, copied on top of it. Returns the new tip and changes no file or branch.

        This is a rebase worked out in git's object store. `git rebase` itself
        won't run while any tracked file is being edited, and a conflict leaves
        it half done in the clone.
        """
        waiting = self.git.out("rev-list", "--reverse", "--parents", f"{UPSTREAM}..HEAD").splitlines()
        if push:
            self.require_only_data([line.split()[0] for line in waiting])
        if self.git.run("merge-base", "--is-ancestor", UPSTREAM, "HEAD").returncode == 0:
            return self.git.out("rev-parse", "HEAD")
        tip = self.git.out("rev-parse", UPSTREAM)
        for commit, *parents in map(str.split, waiting):
            if len(parents) != 1:
                raise Stopped(f"{commit[:10]} is a merge that isn't on {REMOTE}/{BRANCH}. Push it first")
            tip = self.copy_onto(tip, commit, parents[0])
        return tip

    def require_only_data(self, commits: list[str]) -> None:
        """An unattended push must not publish commits someone hasn't pushed yet."""
        for commit in commits:
            changed = self.git.out("diff-tree", "--no-commit-id", "--name-only", "-r", "-m", "-z", commit).split("\0")
            if any(path and not path.startswith("data/") for path in changed):
                title = self.git.out("log", "-1", "--format=%h %s", commit)
                raise Stopped(f"this commit isn't on {REMOTE}/{BRANCH} and changes more than data/: {title}. Push it first")

    def copy_onto(self, tip: str, commit: str, parent: str) -> str:
        merged = self.git.run(
            "merge-tree", "--write-tree", "--no-messages", "--name-only", f"--merge-base={parent}", tip, commit
        )
        tree, *conflicts = merged.stdout.splitlines() or [""]
        if merged.returncode == 1:
            raise Stopped(
                f"{commit[:10]} conflicts with what's on {REMOTE}/{BRANCH} in {', '.join(conflicts)}. "
                "It's still in this clone and wasn't pushed"
            )
        if merged.returncode != 0:
            raise Stopped(f"git merge-tree failed: {_complaint(merged)}")
        if tree == self.git.out("rev-parse", f"{tip}^{{tree}}"):
            return tip  # Already there.
        name, email, when, message = self.git.out("log", "-1", "--format=%an%n%ae%n%ad%n%B", "--date=raw", commit).split("\n", 3)
        author = {"GIT_AUTHOR_NAME": name, "GIT_AUTHOR_EMAIL": email, "GIT_AUTHOR_DATE": when}
        return self.git.out("commit-tree", tree, "-p", tip, "-F", "-", stdin=message, environment=author)

    def move_to(self, tip: str) -> None:
        # Like any checkout, this keeps edited files and refuses to write over one.
        moved = self.git.run("checkout", "--quiet", "-B", BRANCH, tip)
        if moved.returncode != 0:
            raise Stopped(f"this clone couldn't move to {tip[:10]}, the newest commit: {_complaint(moved)}")

    def publish(self) -> None:
        problem = ""
        for attempt in range(PUSH_ATTEMPTS):
            if attempt:
                self.log.say(f"Push {attempt} of {PUSH_ATTEMPTS} failed: {problem}")
                self.sleep(PUSH_RETRY_SECONDS * attempt)
            fetched = self.git.run("fetch", "--quiet", REMOTE, f"+refs/heads/{BRANCH}:{UPSTREAM}")
            if fetched.returncode != 0:
                problem = _complaint(fetched)
                continue
            tip = self.replay(push=True)
            if tip == self.git.out("rev-parse", UPSTREAM):
                self.move_to(tip)
                self.log.say(f"{REMOTE}/{BRANCH} already has everything")
                return
            pushed = self.git.run("push", "--quiet", REMOTE, f"{tip}:refs/heads/{BRANCH}")
            if pushed.returncode != 0:
                problem = _complaint(pushed)
                continue
            self.log.say(f"Pushed {tip[:10]} to {REMOTE}/{BRANCH}")
            self.move_to(tip)
            return
        raise Stopped(
            f"the push failed {PUSH_ATTEMPTS} times, last with: {problem}\n"
            "The commit is still in this clone, and the next run publishes it"
        )


def main(
    argv: list[str] | None = None,
    *,
    root: Path = ROOT,
    run_script: ScriptRunner = run_script,
    sleep: Callable[[float], None] = time.sleep,
    today: date | None = None,
) -> int:
    parser = argparse.ArgumentParser(description=(__doc__ or "").split("\n", 1)[0])
    parser.add_argument("--no-import", action="store_true", help="skip the source import")
    parser.add_argument("--no-push", action="store_true", help="commit without pushing")
    parser.add_argument("--dry-run", action="store_true", help="print the plan and run nothing")
    parser.add_argument("--log", type=Path, metavar="FILE", help="also append everything printed to this file")
    args = parser.parse_args(argv)
    today = today or datetime.now(timezone.utc).date()

    if args.dry_run:
        steps = pipeline_steps(root / "data", today, with_import=not args.no_import)
        print(f"Would run, in {root}:")
        print(f"  first, bring the clone up to {REMOTE}/{BRANCH}")
        for number, step in enumerate(steps, start=1):
            print(f"  {number}. {step}: {step.does}")
        print("  then commit data/ with a `data:` subject" + ("" if args.no_push else f" and push it to {REMOTE}/{BRANCH}"))
        return 0

    log = Log(args.log)
    try:
        log.say(f"Daily data run in {root}")
        DailyRun(root, log, run_script, sleep, today).run(with_import=not args.no_import, push=not args.no_push)
        log.say("Done")
        return 0
    except Stopped as stop:
        log.say(f"Stopped: {stop}")
        return stop.code
    except Exception:
        # Under pythonw.exe there's no stderr, so a traceback has to go to the log.
        log.say(f"Stopped by an unexpected error. Nothing more was run\n{traceback.format_exc()}")
        return 1
    finally:
        log.close()


if __name__ == "__main__":
    if sys.stdout is not None:
        sys.stdout.reconfigure(errors="backslashreplace")
    sys.exit(main())

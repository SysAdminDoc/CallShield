#!/usr/bin/env python3
"""Tests for the repository release-drift gate."""

from __future__ import annotations

import json
import re
import shutil
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

import source_registry
import verify_release_drift


ROOT = Path(__file__).resolve().parents[1]


class ReleaseDriftTest(unittest.TestCase):
    def test_checkout_is_synchronized(self) -> None:
        # data/source-snapshot.json is gitignored importer output, so a fresh
        # checkout has none. This test used to read it anyway and passed in CI
        # only because test_report_pipeline.py leaked one into data/ earlier in
        # the same run. Audit the tracked files against the snapshot the
        # importer builds from the tracked manifest instead.
        manifest = source_registry.load_source_manifest(ROOT / "data/source-manifest.json")
        snapshot = source_registry.source_snapshot(manifest, {})
        with tempfile.TemporaryDirectory() as directory:
            snapshot_path = Path(directory) / "source-snapshot.json"
            snapshot_path.write_text(json.dumps(snapshot), encoding="utf-8")
            report = verify_release_drift.audit(
                ROOT,
                now=verify_release_drift.parse_iso_timestamp(snapshot["generated_at"]) + timedelta(minutes=1),
                snapshot_path=snapshot_path,
            )
        self.assertEqual([], report["issues"], report)
        self.assertEqual("1.16.0", report["version_name"])
        self.assertEqual(76, report["version_code"])
        self.assertEqual(9, report["sources"]["source_count"])
        self.assertEqual(8, len(report["advisories"]))

    def test_release_runs_the_library_versions_the_tests_run(self) -> None:
        """The released app carried kotlinx-serialization 1.7.3 while every test ran on 1.13.0.

        A debugImplementation line raised the debug and test classpaths only, so
        the version that shipped was one nothing had exercised. concurrent-futures
        drifted the same way: WorkManager brought 1.1.0 to the release, the test
        libraries 1.2.0 to the unit tests.
        """
        classpaths: dict[str, dict[str, str]] = {
            "releaseRuntimeClasspath": {},
            "debugRuntimeClasspath": {},
            "debugUnitTestRuntimeClasspath": {},
        }
        for line in verify_release_drift.read_text(ROOT / "app/gradle.lockfile").splitlines():
            match = re.match(r"^([^#:=]+:[^:=]+):([^:=]+)=(.*)$", line)
            if not match:
                continue
            for configuration in match.group(3).split(","):
                if configuration in classpaths:
                    classpaths[configuration][match.group(1)] = match.group(2)
        release = classpaths["releaseRuntimeClasspath"]
        debug = classpaths["debugRuntimeClasspath"]
        tests = classpaths["debugUnitTestRuntimeClasspath"]
        pinned = {module for module in release if module.startswith(("org.jetbrains.kotlinx:kotlinx-serialization-", "androidx.concurrent:concurrent-futures"))}

        self.assertIn("org.jetbrains.kotlinx:kotlinx-serialization-core", pinned)
        self.assertIn("androidx.concurrent:concurrent-futures", pinned)
        self.assertEqual({}, {m: (v, debug[m]) for m, v in release.items() if debug.get(m, v) != v})
        self.assertEqual({}, {m: (release[m], tests.get(m)) for m in pinned if tests.get(m) != release[m]})

    def test_readme_resource_counts_must_match_the_resource_file(self) -> None:
        """A stale translation-readiness claim must fail the release gate.

        The README sat at 1160 strings / 29 plural groups while the base
        resources held 1404 / 33, because nothing compared the two.
        """
        version_name, version_code = verify_release_drift.parse_app_version(
            verify_release_drift.read_text(ROOT / "app/build.gradle.kts")
        )
        copied = [
            "README.md",
            "CHANGELOG.md",
            "app/src/main/java/com/sysadmindoc/callshield/ui/screens/more/ChangelogScreen.kt",
            f"fastlane/metadata/android/en-US/changelogs/{version_code}.txt",
            "app/src/main/res/values/strings.xml",
            "data/spam_numbers.json",
        ]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative in copied:
                destination = root / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes((ROOT / relative).read_bytes())

            # The checked-in README is the control: it must be clean.
            self.assertEqual(
                [],
                verify_release_drift.release_metadata_audit(root, version_name, version_code),
            )

            readme_path = root / "README.md"
            readme = readme_path.read_text(encoding="utf-8")
            stale = re.sub(
                r"\| Strings \| \d+ string resources and \d+ plural groups",
                "| Strings | 1160 string resources and 29 plural groups",
                readme,
            )
            self.assertNotEqual(readme, stale, "README resource-count row was not found to mutate")
            readme_path.write_text(stale, encoding="utf-8")

            issues = verify_release_drift.release_metadata_audit(root, version_name, version_code)
            self.assertTrue(
                any("resource counts" in issue for issue in issues),
                issues,
            )

    def test_readme_test_count_must_match_the_suite(self) -> None:
        """The badge said 1594 JVM unit tests while the suite held 1613."""
        version_name, version_code = verify_release_drift.parse_app_version(
            verify_release_drift.read_text(ROOT / "app/build.gradle.kts")
        )
        copied = [
            "README.md",
            "CHANGELOG.md",
            "app/src/main/java/com/sysadmindoc/callshield/ui/screens/more/ChangelogScreen.kt",
            f"fastlane/metadata/android/en-US/changelogs/{version_code}.txt",
            "app/src/main/res/values/strings.xml",
            "data/spam_numbers.json",
        ]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative in copied:
                destination = root / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes((ROOT / relative).read_bytes())
            claimed = int(re.search(r"JVM%20unit%20tests-(\d+)", (root / "README.md").read_text(encoding="utf-8")).group(1))
            suite = root / "app/src/test/java/ExampleTest.kt"
            suite.parent.mkdir(parents=True)
            test_method = "    @Test\n    fun t() {}\n"
            suite.write_text("class ExampleTest {\n" + test_method * claimed + "}\n", encoding="utf-8")

            # The checked-in README against a suite of its own size is the control.
            self.assertEqual([], verify_release_drift.release_metadata_audit(root, version_name, version_code))

            suite.write_text(suite.read_text(encoding="utf-8") + "class Another {\n" + test_method + "}\n", encoding="utf-8")
            issues = verify_release_drift.release_metadata_audit(root, version_name, version_code)
            self.assertTrue(any("test count" in issue for issue in issues), issues)

    def test_getting_started_guide_must_match_the_settings_cards(self) -> None:
        """The guide listed a toggle that doesn't exist and missed about 15 settings."""
        self.assertEqual([], verify_release_drift.settings_guide_audit(ROOT))
        self.assertIn("Detection engines", verify_release_drift.settings_card_titles(ROOT))

        package = ROOT / verify_release_drift.SETTINGS_PACKAGE
        copied = [
            *(str(path.relative_to(ROOT)) for path in package.glob("*.kt")),
            verify_release_drift.GETTING_STARTED,
            "app/src/main/res/values/strings.xml",
        ]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative in copied:
                destination = root / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes((ROOT / relative).read_bytes())
            guide_path = root / verify_release_drift.GETTING_STARTED
            guide = guide_path.read_text(encoding="utf-8")
            renamed = guide.replace("### Power mode", "### Power settings")
            self.assertNotEqual(guide, renamed)
            guide_path.write_text(renamed, encoding="utf-8")

            issues = verify_release_drift.settings_guide_audit(root)

            self.assertTrue(any("no section" in issue and "Power mode" in issue for issue in issues), issues)
            self.assertTrue(any("don't exist" in issue and "Power settings" in issue for issue in issues), issues)

    def test_readme_database_size_must_match_the_database(self) -> None:
        """The advertised database size moves on every community merge."""
        version_name, version_code = verify_release_drift.parse_app_version(
            verify_release_drift.read_text(ROOT / "app/build.gradle.kts")
        )
        copied = [
            "README.md",
            "CHANGELOG.md",
            "app/src/main/java/com/sysadmindoc/callshield/ui/screens/more/ChangelogScreen.kt",
            f"fastlane/metadata/android/en-US/changelogs/{version_code}.txt",
            "app/src/main/res/values/strings.xml",
            "data/spam_numbers.json",
        ]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative in copied:
                destination = root / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes((ROOT / relative).read_bytes())

            self.assertEqual(
                [],
                verify_release_drift.release_metadata_audit(root, version_name, version_code),
            )

            # Adding rows to the database without touching the README is the
            # exact drift the 2026-09-05 merge introduced.
            database_path = root / "data/spam_numbers.json"
            database = json.loads(database_path.read_text(encoding="utf-8"))
            database["numbers"].append(
                {"number": "+12125550199", "type": "spam", "reports": 1, "sources": ["community"]}
            )
            database_path.write_text(json.dumps(database), encoding="utf-8")

            issues = verify_release_drift.release_metadata_audit(root, version_name, version_code)
            self.assertTrue(any("database size is stale" in issue for issue in issues), issues)

            # The daily data run rewrites README.md with this function, so it
            # has to find every spot in the real file.
            readme_path = root / "README.md"
            readme = readme_path.read_bytes().decode("utf-8")
            count, version = len(database["numbers"]), database["version"]
            updated = verify_release_drift.readme_with_database(readme, count, version)
            self.assertNotIn(f"{count - 1:,}", updated)
            self.assertNotIn(f"{count - 1:,}".replace(",", "%2C"), updated)
            readme_path.write_bytes(updated.encode("utf-8"))
            self.assertEqual([], verify_release_drift.release_metadata_audit(root, version_name, version_code))

            # A new version with the same row count is stale too.
            database["version"] += 1
            database_path.write_text(json.dumps(database), encoding="utf-8")
            issues = verify_release_drift.release_metadata_audit(root, version_name, version_code)
            self.assertTrue(any("database size is stale" in issue for issue in issues), issues)

            # A wording the function doesn't know would stay behind at the next
            # data commit, so it fails while the number is still right.
            database["version"] -= 1
            database_path.write_text(json.dumps(database), encoding="utf-8")
            readme_path.write_bytes((updated + f"It lists {count:,} callers.\r\n").encode("utf-8"))
            issues = verify_release_drift.release_metadata_audit(root, version_name, version_code)
            self.assertEqual(1, len(issues), issues)
            self.assertIn(f"README line {updated.count(chr(10)) + 1} ", issues[0])

    def test_source_snapshot_drift_is_actionable(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = {
                "version": 1,
                "sources": [
                    {
                        "id": "fixture",
                        "access_mode": "public_feed",
                        "geography": "US",
                        "license": "MIT",
                        "attribution": "Fixture source",
                        "cadence": "daily",
                        "parser_version": "fixture-v1",
                        "evidence_type": "curated",
                        "confidence_tier": "curated",
                        "redistributable": True,
                        "stale_after_days": 7,
                    }
                ],
            }
            snapshot = {
                "schema_version": 1,
                "generated_at": "2026-08-10T12:00:00+00:00",
                "sources": [
                    {
                        **manifest["sources"][0],
                        "parser_version": "fixture-v0",
                        "status": "not_requested",
                        "accepted": 0,
                        "rejected": 0,
                    }
                ],
            }
            (root / "data").mkdir()
            (root / "data/source-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            (root / "data/source-snapshot.json").write_text(json.dumps(snapshot), encoding="utf-8")
            report, issues = verify_release_drift.source_audit(
                root,
                datetime(2026, 8, 10, 12, 0, tzinfo=timezone.utc),
            )
            self.assertEqual(1, report["source_count"])
            self.assertIn("Source snapshot drift for fixture.parser_version.", issues)

            snapshot["sources"][0]["parser_version"] = "fixture-v1"
            snapshot["sources"][0]["status"] = "ok"
            (root / "data/source-snapshot.json").write_text(json.dumps(snapshot), encoding="utf-8")
            _, issues = verify_release_drift.source_audit(root, datetime(2026, 8, 10, 12, 0, tzinfo=timezone.utc))
            self.assertEqual([], issues)

            snapshot["sources"][0]["status"] = "error"
            (root / "data/source-snapshot.json").write_text(json.dumps(snapshot), encoding="utf-8")
            _, issues = verify_release_drift.source_audit(root, datetime(2026, 8, 10, 12, 0, tzinfo=timezone.utc))
            self.assertIn("Source fixture did not complete its last fetch (error).", issues)

    def test_old_snapshot_fails_the_release_window(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = {
                "version": 1,
                "sources": [
                    {
                        "id": "fixture",
                        "access_mode": "public_feed",
                        "geography": "US",
                        "license": "MIT",
                        "attribution": "Fixture source",
                        "cadence": "daily",
                        "parser_version": "fixture-v1",
                        "evidence_type": "curated",
                        "confidence_tier": "curated",
                        "redistributable": True,
                        "stale_after_days": 7,
                    }
                ],
            }
            snapshot = {
                "schema_version": 1,
                "generated_at": "2026-06-01T12:00:00+00:00",
                "sources": [
                    {
                        **manifest["sources"][0],
                        "status": "not_requested",
                        "accepted": 0,
                        "rejected": 0,
                    }
                ],
            }
            (root / "data").mkdir()
            (root / "data/source-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            (root / "data/source-snapshot.json").write_text(json.dumps(snapshot), encoding="utf-8")
            _, issues = verify_release_drift.source_audit(
                root,
                datetime(2026, 8, 10, 12, 0, tzinfo=timezone.utc),
            )
            self.assertIn("Source snapshot is older than the 30-day release-review window.", issues)

    def test_advisory_manifest_requires_explicit_disposition(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "scripts").mkdir()
            (root / "gradle").mkdir()
            advisory_path = root / "scripts/release_advisories.json"
            advisory_path.write_text(
                json.dumps(
                    {
                        "schema_version": 1,
                        "advisories": [
                            {
                                "id": "GHSA-fixture",
                                "component": "fixture",
                                "dependency_key": "kotlin",
                                "fixed_in": "2.4.20",
                                "disposition": "unreviewed",
                                "evidence_files": ["gradle.properties"],
                                "source": "https://example.invalid/GHSA-fixture",
                                "rationale": "fixture",
                            }
                        ],
                    }
                ),
                encoding="utf-8",
            )
            (root / "gradle.properties").write_text("fixture", encoding="utf-8")
            report, issues = verify_release_drift.advisory_audit(root, {"versions": {"kotlin": "2.3.21"}})
            self.assertEqual("GHSA-fixture", report[0]["id"])
            self.assertIn("Advisory GHSA-fixture has unsupported disposition unreviewed.", issues)

    def test_wrapper_below_the_november_advisories_fails_the_release(self) -> None:
        # Gradle's 2026-11-10 advisories (one critical: version catalog values
        # ran as code in generated accessors) cover 9.0.0 through 9.9.0. The
        # checked-in manifest must hold a 9.8.2 wrapper back from a release.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "scripts").mkdir()
            (root / "gradle/wrapper").mkdir(parents=True)
            shutil.copy(ROOT / "scripts/release_advisories.json", root / "scripts/release_advisories.json")
            shutil.copy(ROOT / "gradle/libs.versions.toml", root / "gradle/libs.versions.toml")
            (root / "gradle/wrapper/gradle-wrapper.properties").write_text("fixture", encoding="utf-8")
            report, issues = verify_release_drift.advisory_audit(
                root, {"versions": {"kotlin": "2.4.21"}, "wrapper": "9.8.2"}
            )
            failing = sorted(entry for entry in ("GHSA-3cfg-jpcr-gfp3", "GHSA-gqrr-4j89-5267", "GHSA-pcp8-98xm-c6pr")
                             if f"Advisory {entry} is below fixed version 9.9.1 but is marked resolved." in issues)
            self.assertEqual(["GHSA-3cfg-jpcr-gfp3", "GHSA-gqrr-4j89-5267", "GHSA-pcp8-98xm-c6pr"], failing, issues)
            self.assertEqual(5, len(issues), issues)
            self.assertEqual(8, len(report))

    def test_wrapper_below_the_december_advisories_fails_the_release(self) -> None:
        # Gradle's 2026-12-10 advisories cover 9.0.0 through 9.9.3 (fixed in
        # 9.9.4). The checked-in manifest must hold a 9.9.3 wrapper back.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "scripts").mkdir()
            (root / "gradle/wrapper").mkdir(parents=True)
            shutil.copy(ROOT / "scripts/release_advisories.json", root / "scripts/release_advisories.json")
            shutil.copy(ROOT / "gradle/libs.versions.toml", root / "gradle/libs.versions.toml")
            (root / "gradle/wrapper/gradle-wrapper.properties").write_text("fixture", encoding="utf-8")
            report, issues = verify_release_drift.advisory_audit(
                root, {"versions": {"kotlin": "2.4.21"}, "wrapper": "9.9.3"}
            )
            failing = sorted(entry for entry in ("GHSA-586q-8676-p43g", "GHSA-882j-w269-vr32")
                             if f"Advisory {entry} is below fixed version 9.9.4 but is marked resolved." in issues)
            self.assertEqual(["GHSA-586q-8676-p43g", "GHSA-882j-w269-vr32"], failing, issues)
            self.assertEqual(2, len(issues), issues)
            self.assertEqual(8, len(report))

    def test_verification_metadata_has_aapt2_for_every_build_platform(self) -> None:
        """Gradle writes only its own machine's aapt2 jar, and CI builds on Linux.

        A file regenerated on Windows without the hand-added Linux and macOS
        jars passes locally and stops the CI run on dependency verification.
        """
        text = verify_release_drift.read_text(ROOT / "gradle/verification-metadata.xml")
        self.assertIn("<verify-signatures>false</verify-signatures>", text)
        components = re.findall(
            r'<component group="com\.android\.tools\.build" name="aapt2" version="([^"]+)">(.*?)</component>',
            text,
            re.S,
        )
        self.assertTrue(components, "no aapt2 component in gradle/verification-metadata.xml")
        for version, body in components:
            for platform in ("linux", "osx", "windows"):
                self.assertRegex(
                    body,
                    rf'<artifact name="aapt2-{re.escape(version)}-{platform}\.jar">\s*<sha256 value="[0-9a-f]{{64}}"',
                    f"aapt2 {version} has no {platform} jar checksum",
                )


if __name__ == "__main__":
    unittest.main()

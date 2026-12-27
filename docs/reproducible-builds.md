# Reproducible Build Runbook

CallShield's release path is designed to keep build inputs reviewable,
repeatable, and honest about which artifact is being compared. GitHub Release
SHA256 sidecars prove download integrity for the exact signed APK. Rebuild
verification should compare unsigned APK content, ZIP entries, or F-Droid-style
signature-copied APKs rather than assuming a locally signed APK will always have
the same raw bytes.

## Fixed Inputs

- Gradle wrapper: `gradle/wrapper/gradle-wrapper.properties`
- Android Gradle Plugin, Kotlin, KSP, Room, OkHttp, and AndroidX versions:
  `gradle/libs.versions.toml`
- Dependency graph: checked-in Gradle lockfiles generated with
  `./gradlew --write-locks`
- Downloaded bytes: SHA-256 checksums in `gradle/verification-metadata.xml`
- Java runtime: JDK 17
- Android SDK: compile SDK 37, target SDK 36
- Signing: local release keystore values supplied through `local.properties` or
  environment variables

The app does not define `buildConfigField`, `resValue`, or manifest placeholders
that embed wall-clock build time. Runtime timestamps in crash reports, exports,
call logs, and sync metadata are produced only while the installed app runs and
do not affect APK bytes.

Release builds also disable Android Gradle Plugin VCS metadata
(`META-INF/version-control-info.textproto`) because it depends on the Git
revision and dirty-tree state rather than app runtime behavior.

## Local Release Build

Use PowerShell on Windows:

```powershell
.\gradlew.bat --no-daemon verifyReproducibleBuildInputs :app:assembleRelease
.\gradlew.bat --no-daemon verifyReleaseApkReproducibleMetadata
.\scripts\verify-release-signing.ps1
.\scripts\write-release-sha256.ps1
Get-Content .\app\build\outputs\apk\release\app-release.apk.sha256
```

`verifyReleaseApkReproducibleMetadata` also runs `verifyLiveCertificatePins`,
which reads every pinned host from `HttpClient.kt`, fetches the certificate
chain each one serves today, and fails if any host presents none of its pins.
It needs the network, and "unreachable" counts as a failure. A release whose
pins do not match downloads nothing on any device, which is how v1.7.36 to
v1.7.38 shipped after GitHub's certificate moved to Let's Encrypt's
Generation Y roots. Run `python scripts/check_live_pins.py` on its own to see
the live keys of a host that fails. The daily data run runs the same check after
each publish, so a host that changes its chain between releases shows up the
next morning (exit code 3, see `data/README.md`).

`verify-release-signing.ps1` is a mandatory release gate. It fails the release
if the APK is **debug-signed** or carries **more than one signer certificate**.
Debug or multi-certificate releases break signing-key continuity so they cannot
update over a release-signed build. When `RELEASE_STORE_*`
is absent from `local.properties`, `assembleRelease` produces an *unsigned* APK
(then debug-signed for local testing). This gate is what stops such a build
from being shipped as a release.

The signed APK is written to:

```text
app\build\outputs\apk\release\app-release.apk
```

The sidecar hash is written to:

```text
app\build\outputs\apk\release\app-release.apk.sha256
```

That sidecar belongs to the exact signed file produced in that release build.
It is an integrity check for Obtainium and direct-download users, not by itself
a proof that a separately signed rebuild has identical raw bytes.

## Independent Hash Check

1. Download the release APK and `.sha256` sidecar.
2. Verify download integrity:

```powershell
Get-FileHash .\app-release.apk -Algorithm SHA256
Get-Content .\app-release.apk.sha256
```

3. Check out the same release tag.
4. Use the same JDK 17, Android SDK 37, Gradle wrapper, and dependency
   lockfiles.
5. Build:

```powershell
.\gradlew.bat --no-daemon --offline verifyReproducibleBuildInputs verifyReleaseApkReproducibleMetadata -x verifyLiveCertificatePins
.\scripts\write-release-sha256.ps1
```

6. Compare APK ZIP entry content:

```powershell
.\scripts\compare-apk-contents.ps1 -ReferenceApk .\app-release.apk -CandidateApk .\app\build\outputs\apk\release\app-release.apk
```

Releases are built and signed on the maintainer's machine. No CI job builds an
APK. Even two local signed builds can differ in bytes outside ZIP entries when
the APK Signature Scheme v2 signing block changes, which is why
F-Droid-style reproducible verification copies the signature before comparing
the resulting APK.

## Release checks

```bash
./gradlew verifyReleaseMetadata verifyReproducibleBuildInputs verifyReleaseSbom verifyReleaseApkReproducibleMetadata
```

`verifyReleaseMetadata` runs `scripts/verify_release_drift.py`, which prints the synchronized app and changelog versions, the locked dependency summary, known-advisory dispositions and source-snapshot provenance. Run it straight with `python scripts/verify_release_drift.py` to review the metadata without building an APK.

`verifyReleaseSbom` also writes `<release-apk-stem>.cdx.json`, `<release-apk-stem>.provenance.json` and `<release-apk-stem>.sha256` beside the APK. The SBOM holds the exact `releaseRuntimeClasspath` coordinates from `app/gradle.lockfile`, and the verifier fails if the APK, lockfile, SBOM or provenance record drift. Releases are built locally, so the signed APK stays governed by the maintainer release key and its SHA-256 sidecar. The local JSON provenance backs that up but doesn't replace the signature.

The instrumented smoke test runs on a connected phone or emulator:

```bash
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.sysadmindoc.callshield.platform.TargetSdkBehaviorSmokeTest
```

After `gh release create` has published the tag, write and sign the release notice that older builds show on Home, then commit `data/app_release.json` and its `.sig`:

```powershell
python scripts/write_app_release.py
```

With the new APK installed on a phone, run the device pass. It prints PASS or FAIL for each step (sync, What's new, the recommended lists, the area code offers and their Undo, Not spam's Undo, More's Report spam number) and exits 1 if any failed:

```powershell
python scripts/device_smoke.py --serial <adb serial>
```

`--report <number>` also checks that Report blocks the number on the phone. It sends a real anonymous report, so only use it for a number you mean to report.

## Distribution

CallShield distributes signed APKs directly through GitHub Releases only, accompanied by each release's `.sha256` sidecar, CycloneDX SBOM (`.cdx.json`), and provenance JSON (`.provenance.json`). Releases are not published to Google Play, F-Droid, or third-party app stores.

## Updating Locks

When dependency versions change intentionally:

```powershell
.\gradlew.bat --no-daemon --write-locks verifyReproducibleBuildInputs :app:testDebugUnitTest :app:assembleRelease
```

Review and commit the changed lockfiles with the dependency update. Do not run
`--write-locks` as part of normal CI.

## Verifying Downloads

The lockfiles cover the app's configurations only. `gradle/verification-metadata.xml`
holds a SHA-256 checksum for every file Gradle downloads, including the Gradle
plugins, the build script classpath and the tools that tasks fetch for
themselves (ktlint, detekt, Android lint, Kover and aapt2). When a download
doesn't match, or has no entry, Gradle stops with `Dependency verification
failed`. Signatures are not checked (`verify-signatures` is false). Sources and
javadoc jars, which an IDE fetches on its own, are trusted without a checksum.

After a dependency or plugin change, update the file with the tasks CI runs
plus a release build. One test class is enough, since the run is for the
downloads, and `koverXmlReportDebug` needs the same Kover tools as
`koverVerifyDebug` without the coverage floor.

Run it with an empty Gradle user home, as a CI runner has. Gradle records the
files it reads, and a cache that other builds filled hands it some BOM and
parent POM files in a different form than a fresh download (a `.pom` where
CI fetches the `.module`) or not at all. A run on the usual cache then
passes locally and CI stops with `Dependency verification failed for
configuration 'classpath'`:

```powershell
$env:GRADLE_USER_HOME = "$env:TEMP\gradle-verify"
.\gradlew.bat --no-daemon --write-verification-metadata sha256 -Pkotlin.daemon.jvmargs=-Xmx2g help :app:staticChecks :app:testDebugUnitTest --tests "*PhoneDigitsTest" :app:koverXmlReportDebug :app:assembleRelease
Remove-Item Env:GRADLE_USER_HOME
Remove-Item -Recurse "$env:TEMP\gradle-verify"
```

A new file with no entry fails the build too, so a `--write-locks` run for a
dependency change also needs `--write-verification-metadata sha256`. Gradle
adds entries for new files and keeps the old ones. To drop entries
nothing uses any more, delete the file before the run, then put the
`<trusted-artifacts>` block back and redo the aapt2 step below.

aapt2 is the one download with a file per operating system, and Gradle only
fetches the one for the machine it runs on. A run on Windows records
`aapt2-<version>-windows.jar` alone, and the Linux CI run would then stop on
the missing Linux jar. Add the Linux and macOS jars by hand, with `<version>`
taken from the `aapt2` component Gradle wrote:

```powershell
$v = "<version>"
foreach ($os in "linux", "osx") {
    $jar = "aapt2-$v-$os.jar"
    Invoke-WebRequest "https://dl.google.com/android/maven2/com/android/tools/build/aapt2/$v/$jar" -OutFile $jar
    (Get-FileHash $jar -Algorithm SHA256).Hash.ToLower()
}
```

Then add an `<artifact name="aapt2-<version>-linux.jar">` and an `-osx.jar` one,
each with its `<sha256 value="..."/>`, next to the Windows jar in that
component. `scripts/test_release_drift.py` fails while any aapt2 version in the
file lacks one of the three jars, but only a Linux build proves the Linux entry
is right.

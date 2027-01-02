<p align="center">
  <img src="logo.png" width="128" alt="CallShield Logo">
</p>

<h1 align="center">CallShield</h1>

<p align="center">
  <strong>Open-source spam call blocker and text screener for Android</strong><br>
  30+ detection layers with an on-device ML model | 54,867 spam numbers | Real-time caller ID | RCS filter | No API keys
</p>

<p align="center">
  <a href="https://github.com/SysAdminDoc/CallShield/releases/latest"><img src="https://img.shields.io/github/v/release/SysAdminDoc/CallShield?style=flat-square&color=a6e3a1" alt="Release"></a>
  <img src="https://img.shields.io/badge/Spam%20Numbers-54%2C867-f38ba8?style=flat-square" alt="54,867 Numbers">
  <img src="https://img.shields.io/badge/JVM%20unit%20tests-3696-94e2d5?style=flat-square" alt="3696 JVM unit tests">
  <img src="https://img.shields.io/badge/Android-10%2B-89b4fa?style=flat-square" alt="Android 10+">
  <img src="https://img.shields.io/badge/License-MIT-cba6f7?style=flat-square" alt="MIT License">
  <img src="https://img.shields.io/badge/API%20Keys-None-fab387?style=flat-square" alt="No required API keys">
</p>

<p align="center">
  <a href="https://ko-fi.com/X8K126YVER">
    <img height="42" src="https://storage.ko-fi.com/cdn/kofi2.png?v=3" alt="Buy me a coffee on Ko-fi" />
  </a>
</p>

<p align="center">
  <sub><em>If CallShield helps keep spam out of your day, a coffee helps me keep its protection data and app current.</em></sub>
</p>

---

CallShield blocks spam calls and flags spam texts, all on your phone. Every call and text goes through more than 30 detection layers: a 54,867-number spam database, a trending-numbers feed the app checks every 30 minutes, your own rules, STIR/SHAKEN, campaign detection, an RCS filter and an on-device ML scorer. There are no accounts and no tracking.

The database comes from FCC consumer complaints, FTC Do Not Call complaints, numbers the maintainer checked by hand, and community reports that several people confirmed or that a recent FCC complaint backs up. Everything the app downloads is signed, and it refuses any file that doesn't verify against a key built into it.

> This page describes the code as it is today, so a few features are ahead of the APK. They come with the next release and aren't in the v1.16.0 download yet: PhoneBlock lookup, Meeting mode during calendar events, blocking calls from other countries, Italy's 0844, Chile's 809 and Peru's 500 under Regulatory prefixes, keyword list files, and emergency contacts on the lock screen. The [changelog](CHANGELOG.md) has the full list under Unreleased.

## Screenshots

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/01-home.png" width="30%" alt="CallShield protection dashboard">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/02-blocked.png" width="30%" alt="Blocked call activity">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/03-lookup.png" width="30%" alt="Explainable number lookup">
</p>
<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/04-overlay.png" width="30%" alt="Caller ID overlay on an incoming call">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/05-settings.png" width="30%" alt="Privacy and blocking settings">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/06-more.png" width="30%" alt="Protection tools and release information">
</p>

## Getting Started

1. **Install the APK.** On the [latest release](https://github.com/SysAdminDoc/CallShield/releases/latest), open Assets and download `CallShield-vX.Y.Z.apk`. The two Source code archives under it are the code, not the app. [Installing](#installing) has the signature details. If a sideloaded install won't take its permissions, see [Permissions look granted but nothing works](#permissions-look-granted-but-nothing-works). A phone in Brazil, Indonesia, Singapore or Thailand may hold the install back, and [Phones that block apps from unregistered developers](#phones-that-block-apps-from-unregistered-developers) has the way around it.
2. **Run the setup wizard.** Phone and SMS access and the Call Screening role are required. Notifications, Notification Access and Overlay are optional. Notification Access powers the RCS filter, push-alert caller trust and meeting mode, and Overlay shows live caller ID. The review at the end says what each skipped grant turns off.
3. **Pick a protection level.** Recommended keeps the default call and text controls. Strict adds aggressive call checks, blocks hidden callers and turns on quiet hours. Contacts only lets contacts and trusted numbers ring. You can switch later from Home or Settings, with Undo, and **Run setup again** in Settings walks through it all once more.
4. **Let it sync.** Home runs the first database sync by itself. After that the database is checked every six hours and the trending feeds every 30 minutes.

New installs use the AMOLED theme, and Graphite, Light and System are under Appearance. Settings opens on Basic. Advanced holds detection, lists, backup and the rest. [docs/getting-started.md](docs/getting-started.md) walks through every setting with its default, and has a ten-step list for [setting up a parent's phone](docs/getting-started.md#setting-up-a-parents-phone).

## v1.16.0 Highlights

A small release for people who look after someone's phone, and more privacy for the spam reports you send.

- **Speaker on answer.** Senior care can move an answered call from a contact or a trusted number to the speaker. A headset is left alone. Android 12 and later need a one-time command from a computer, which Settings shows and copies for you.
- **Stays installed.** The Caregiver card can keep CallShield on the phone. Android greys out Force stop and won't uninstall it until the switch is off, and turning the switch off asks for the Settings PIN.
- **Sealed reports.** Your spam reports are encrypted before they're stored in the public repo, so the number you reported doesn't show in the file or its commit.
- **Database v76** with 54,867 numbers.

The v1.15.0 highlights (Caregiver limits, Senior care, the Settings PIN and more) are in the changelog. Earlier releases are in [CHANGELOG.md](CHANGELOG.md).

## Features

**Calls**
- Spam database matching, plus a trending feed of numbers and campaign ranges that's refreshed every 30 minutes
- Heuristics for neighbor spoofing, VoIP ranges, wangiri and premium-rate codes, rapid-fire callers and campaign waves, backed by an on-device ML scorer
- STIR/SHAKEN on Android 11 and later blocks a failed caller ID check and lets a verified call ring past weaker signals
- A live [caller ID card](docs/getting-started.md#caller-id-overlay) as the phone rings, with an optional SkipCalls check for suspicious calls (PhoneBlock too, if you turn it on) and a SIT tone that makes many autodialers drop your number
- Callbacks ring. That covers numbers you called in the last day, callers you keep answering, a second try within five minutes and calls back after an emergency call
- Expecting a call lets unknown callers ring for an hour, three hours or until midnight
- Outgoing call check (opt-in) holds a call you start to a known spam number, a premium line, a number from a text CallShield flagged or one it blocked in the last 30 days
- Answer and hang up (opt-in) picks spam up with your mic muted and hangs up, so it can't leave a voicemail
- Silent voicemail, auto-mute, and a choice of how blocked calls show in your call log
- Meeting mode sends strangers to voicemail while a meeting app you pick shows a call in progress, or while your calendar says you're busy
- Quiet hours, contacts-only mode, region rules, a switch that blocks international calls, blocked caller names and regulator telemarketing ranges (Spain 400, India 140, Brazil 0303, Chile 809, Peru 500, Italy 0844)
- Mark your bank's published number as one that never calls, and a call faking it is blocked even from your contacts

**Texts and links**
- Text screening with 30+ content patterns, link shorteners and suspicious domains, and it sees through look-alike letters and hidden characters
- RCS and chat app notifications are screened through Notification Access (Google Messages and Samsung Messages by default, WhatsApp, Signal, Gmail and others when you turn them on)
- Links are checked against a local spam-domain list, with optional PhishTank and OpenPhish
- A warning when a one-time code arrives during or just after a call from an unknown number
- Turning protection down while a stranger is on the line waits 10 minutes, because scam callers ask for exactly that
- Lookup checks a pasted number, or a whole text, the same way an incoming one is checked. You can also share a suspicious text to CallShield from your messages app (next release)

**Rules and lists**
- Six rule tabs: exact blocks, wildcards and regex, `#` range patterns, SMS keywords, trusted numbers and the database, with day and hour schedules on patterns, and an end date in the next release. Keyword lists import and export as TXT, CSV or JSON, and a keyword can ignore accents
- Trusted numbers can carry a private name (encrypted on the phone), copied from a contact with Keep private if you like, cover an office's number block like `(555) 234-56XX`, and export as CSV or JSON
- Smart suggestions spot an area code that keeps calling or a campaign cycling through one exchange, and block it in one tap
- Subscribe to outside blocklists and caller label lists, YACB's sia.zip included, or add a recommended list for a country the database barely covers
- A [feed mirror](data/README.md#mirrors-and-recovery) for places where GitHub is blocked, with jsDelivr one tap away
- Profiles: Recommended, Strict, Contacts only, Personal, Sleep and Off

**Caregiver and senior care**
- A call time limit of 5 to 60 minutes for strangers or for every call, with a one-tap call to a trusted person when it ends
- A 4 to 8 digit Settings PIN in front of anything that lowers protection
- Emergency contacts on the lock screen: one or two people, called with one tap and no PIN. Off by default
- Senior care keeps the ringer loud enough and rings louder when nobody answers. It can say who's calling, with a Hear it button and any installed speech engine, and flash the camera light, and a missed call from a contact chimes until someone sees it, calls back or picks up their next call. The reminder can say how long ago they called, and a large card with a Call back button can stay on the screen
- Five attention sounds made to be noticed, three vibration rhythms, and a softer ring at night
- Speaker on answer for contacts and trusted numbers (Android 12 and later need a one-time `adb` command, which Settings shows and copies)
- Hide block buttons, so nobody blocks family by mistake
- A trusted number can carry a question to ask, a photo and its own ring sound, so a faked call from "family" has something to answer
- Carrier codes to ring for longer, or to keep voicemail and carrier assistants from picking up, one tap away
- Keep CallShield on the phone stops a force stop or an uninstall in one step

**Activity and statistics**
- Recent shows ring and talk time, why an unanswered call ended, and where any number is from with the carrier it started with. Calls with a hidden number are listed too, and scrolling down loads older ones (next release)
- Call back in MAX, WhatsApp or Telegram from a number's page, Recent or the after-call screen
- The Blocked log has filters and swipe with Undo, and a long-press lets you block, report or mark several calls not spam at once
- Statistics: weekly and monthly charts, detection sources, the last 30 days, heatmaps and a US and Canada map
- A home screen widget and app shortcuts, plus Quick Settings tiles for protection and for Expecting a call
- Protection test checks every layer and permission
- Two-pane layouts on tablets and half-open foldables
- TalkBack labels and 48dp touch targets throughout

**Community and data**
- One-tap anonymous reports, which also block the number on your phone. My reports keeps the last 90 days
- FTC Do Not Call complaint filing, and spam warnings you can share
- Selective backup and restore, plus CSV export and automatic cleanup of old log entries
- Strict offline mode stops every network request
- A Home card tells you about new releases, and a weekly GitHub update check is there if you want it (off by default)

## Detection Pipeline (v1.16.0)

Every call and text runs through the layers in a fixed order, and the first one with a verdict wins. In short:

1. **Always ring.** Emergency numbers, and texts that carry a one-time code.
2. **Your allow list and contacts.** Contacts-only mode then blocks everyone else.
3. **Your blocks and rules.** A failed STIR/SHAKEN check, then your own blocks, Android's block list, and your wildcard and range rules.
4. **Short-term allows.** A call back after you called an emergency number, expecting a call, and a temporary allow from the Blocked log.
5. **Downloaded data.** Premium and wangiri prefixes, telemarketing ranges, then the spam database. A carrier-verified call rings past heuristic and ML suspicion, and past a database match only when that row's newest evidence is over a year old.
6. **Callback signals.** Numbers you dialed, callers you answer, a quick second try, and an Uber, DoorDash or Amazon alert about an arriving call.
7. **Heuristics and ML.** Region rules, quiet hours, repeat callers, the heuristic engine, campaign bursts and the ML scorer.
8. **Meeting mode.** It only silences, and only while you're in a meeting.
9. **Blocked caller names.** Android shows the name only once the phone rings, so a name you block ends the call then, unless an allow rule let it through.

A number you marked as never calling you is checked before all of this. Texts get their own layers after the shared ones: keyword rules, carrier scam labels, trusted senders, burst protection and content analysis.

> **A flagged text still reaches your inbox.** Android lets CallShield reject a call, but only the default SMS app decides what lands in the inbox. So a flagged SMS or RCS message is logged and you're told about it, and the message itself stays put.

The full ladder, with every layer's priority and what it does, is in [docs/getting-started.md](docs/getting-started.md#detection-ladder).

## Privacy

Call and text decisions happen on the phone, and no personal data is collected. CallShield makes only these network requests:

- The spam database, trending feeds, the new-release notice and the recommended-list catalog, from this repository on GitHub, or from your feed mirror if you set one.
- Live caller enrichment, which is off by default and runs only for calls that already look suspicious on the phone. The setting names every host before a number is shared.
- Check sources on a number's page, which sends that number to SkipCalls when you tap it.
- PhoneBlock lookup, which is off by default. When it's on, those two checks also send the number, with its country code, to phoneblock.net. No account or key is involved.
- Community reports, sent to a Cloudflare Worker that seals each one before committing it to this repository's `data/reports` folder for the next merge. Only the maintainer's key can open a sealed report, and the number isn't in the file name or the commit message. Inside, a report holds the number, the report type and time, a random report id and two reporter IDs that change every day (keyed HMACs of your network's /48 and /64, so they can't be linked across days or turned back into an address). A text report adds the linked domains and link labels, never the message. Your IP address is never in it. A reported number only becomes public once it passes the review and goes into the database, or once enough people report it to put it on the trending or watch lists.

  To stop floods and repeats, the Worker's short-lived store keys a duplicate check on your IPv4 address or IPv6 /64 until midnight UTC, and when Cloudflare's rate limiter is down its fallback counter does the same for one minute. A network that reports a number on hold for scripted reports gets a mark there too, until midnight UTC, and its reports are dropped until then. All of these expire on their own. Daily counts of stored, repeated, dropped and failed reports hold no number or address and are kept 90 days.
- Link checks. The local spam-domain list sends nothing. Optional PhishTank lookups get only the base domain of SMS and RCS links, never chat or email ones, and the OpenPhish feed is downloaded and matched on the phone. Neither sees message text.
- External blocklists you subscribe to, fetched from the address you entered or from the recommended list you added.
- The update check, off by default. When it's on, it asks GitHub Releases once a week.

Strict offline mode (Settings > Advanced) turns every one of these off, and blocking keeps running on the database already on the phone.

No API keys, required or optional, and nowhere in the app to enter one. No accounts, analytics or ads. Cleartext traffic is turned off, and Android's cloud backup carries only non-secret settings. [data/README.md](data/README.md) explains how the data is built, signed and checked.

## Requirements

- Android 10+ (API 29)
- STIR/SHAKEN requires Android 11+ (API 30)
- Caller ID overlay requires "Display over other apps" permission
- RCS filter requires Notification Access permission
- Speaker on answer requires Android 12+ (API 31) and a one-time `adb` grant
- Calling in one tap from the missed-call card or the lock screen's emergency contacts requires the Phone permission, asked for only when you turn one of them on. Without it the dialer opens with the number

## Installing

Download `CallShield-vX.Y.Z.apk` from the Assets of the [latest release](https://github.com/SysAdminDoc/CallShield/releases/latest); the Source code (zip) and (tar.gz) files there are the code, not the app. CallShield ships from GitHub Releases only, with no Google Play or F-Droid listing, and Obtainium can follow the releases for you. Verify the APK before installing it:

```bash
apksigner verify --print-certs CallShield-vX.Y.Z.apk
```

The signer certificate SHA-256 must be:

```
920e583ae6ce9f3863a6b3b8847e927d53a66c38a245e12e30ce124c9f4a75f5
```

Every release also ships a `.sha256` sidecar for the APK itself.

Releases from v1.7.37 on use a new signing key, so installing over an older build can fail with a signature mismatch. Make a portable backup under **Settings > Advanced > Backup & restore**, uninstall, then install and restore. [docs/getting-started.md](docs/getting-started.md#upgrading-from-before-v1737) has the details.

## Help

### Permissions look granted but nothing works

Two different Android blocks cause this.

**Restricted settings.** On Android 13 and later a sideloaded app doesn't get SMS permissions or notification access until you allow it. Long-press the CallShield icon, open **App info**, tap **⋮** and choose **Allow restricted settings**. Confirm, then grant the permissions again in CallShield.

**An installer that holds back SMS and call logs.** Some app stores and installer apps don't allow SMS and call log access at install time, so the switches in App info flip straight back to **Deny**. Download the APK from the [latest release](https://github.com/SysAdminDoc/CallShield/releases/latest), open it in your Files app and install it over the copy you have. Your settings stay.

The full steps are in [docs/getting-started.md](docs/getting-started.md#permissions-look-granted-but-nothing-works).

### Phones that block apps from unregistered developers

Since September 30, 2026, certified phones in Brazil, Indonesia, Singapore and Thailand hold back installs of apps whose developer hasn't registered with Google, and CallShield ships without that registration. Turn on **Allow apps from unverified developers** in Developer options (Android makes you wait a day), or install over USB with `adb install CallShield-vX.Y.Z.apk`. [docs/getting-started.md](docs/getting-started.md#phones-that-block-apps-from-unregistered-developers) walks through both.

## Building

You need JDK 17 or 21. AGP 9 won't run on anything older and nothing newer is tested.

```bash
./gradlew :app:assembleRelease
./gradlew verifyReleaseMetadata verifyReproducibleBuildInputs verifyReleaseSbom verifyReleaseApkReproducibleMetadata
```

For a signed APK, copy `local.properties.example` to `local.properties` and fill in `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`. Without them the build writes `app/build/outputs/apk/release/app-release-unsigned.apk`. [docs/reproducible-builds.md](docs/reproducible-builds.md) covers the release checks and lockfiles.

Where things live:

- `app/`: the Android app
- `worker/`: the Cloudflare Worker that takes community reports
- `scripts/`: the data pipeline, release checks and the device smoke test
- `data/`: the published database and feeds, explained in [data/README.md](data/README.md)
- `docs/`: the settings guide with the full detection ladder, plus translating and reproducible builds

## Testing

```bash
./gradlew testDebugUnitTest   # 3696 tests
./gradlew verifyPipelineTests # Cloudflare Worker (node) + data-pipeline and translation checks (python)
```

The suite is **3696 total JVM unit tests**, run with Robolectric wherever a screen, a service or the database is involved. The Validation workflow runs the Worker and pipeline suites on every push, and a weekly liveness run catches stale reports and sources ([details](data/README.md#checks-on-github)).

## Translations

CallShield ships in English, Simplified Chinese, Brazilian Portuguese, Spanish and Turkish, and a string that isn't translated yet falls back to English. Pick a language in Settings or in Android's per-app language screen. To use one CallShield doesn't ship, export the template from Settings > Appearance > Language file, fill it in and import it. The app switches right away, with no new build. The Portuguese and Spanish text hasn't had a native speaker's review, so corrections are welcome. [docs/TRANSLATING.md](docs/TRANSLATING.md) covers the resource layout and the checks, and you can claim a language in [issue #7](https://github.com/SysAdminDoc/CallShield/issues/7).

## Tech Stack

| Component | Technology |
|-----------|-----------|
| Language | Kotlin 2.4.21 |
| UI | Jetpack Compose BOM 2026.12.00 + Material 3, Material 3 adaptive 1.3.0 |
| Database | Room 2.8.5 (SQLite), 10 entities |
| Networking | OkHttp 5.5.1 + certificate pinning |
| JSON | Moshi 1.15.2 |
| Settings | DataStore Preferences 1.3.0 |
| Background | WorkManager 2.12.0 |
| ML | Pure Kotlin gradient-boosted tree (20 features) |
| Community API | Cloudflare Workers |
| Tests | 3696 JVM unit tests (JUnit) |
| Strings | 2521 string resources and 98 plural groups (translation-ready) |
| SDK | Min 29 (Android 10), target 36 |

## Credits

- Where a number is from and the carrier its range started with come from Google's [libphonenumber](https://github.com/google/libphonenumber) geocoder and carrier tables (Apache License 2.0), read through David Drysdale's [phonenumbers](https://github.com/daviddrysdale/python-phonenumbers) port. `scripts/generate_number_geodata.py` packs them into `app/src/main/assets/number_geodata.bin`.
- The database draws on FCC consumer complaints and FTC Do Not Call complaints, and the maintainer can add Saracroche, PhoneBlock, Nomorobo's IRS feed and ToastedSpam. [data/README.md](data/README.md#data-sources) has each source's terms.
- Saracroche's French range data is published under CC BY-NC-SA 4.0. It keeps its attribution, and those downstream restrictions travel with it.
- The recommended lists stay with their authors and are never folded into the database: OpenCallShield (Colombia, MIT), SpamChile (Chile, GPL-2.0), Turkish Spam Numbers (Turkey, GPL-3.0), Lista Hũ (Paraguay, CC BY-NC-SA 4.0) and Números de spam e burla (Portugal, CC0 1.0).
- Live caller lookups come from SkipCalls, and from PhoneBlock when you turn it on, and link checks use PhishTank and OpenPhish.
- Text screening is measured against reports sampled from the IMC 2025 smishing dataset (Agarwal, Papasavva, Suarez-Tangil and Vasek, "Fishing for Smishing", CC BY 4.0) and Mishra and Soni's SMS Phishing Dataset (Mendeley Data, 2022, CC BY 4.0).
- The area-code table comes from [NumberResearch.org's NANP dataset](https://github.com/infinitumcom/nanp-data) (CC BY 4.0).
- Answer and hang up was contributed by tikkamasalla. The Turkish translation is by yucOx, and aixtin filled out the Simplified Chinese one.

## License

MIT

The IMC 2025 smishing sample and the Mendeley SMS phishing set in `app/src/test/resources/sms-corpus/` are CC BY 4.0, credited in `IMC25-NOTICE.txt` and `MENDELEY-NOTICE.txt` there.

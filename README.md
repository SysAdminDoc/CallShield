<p align="center">
  <img src="logo.png" width="128" alt="CallShield Logo">
</p>

<h1 align="center">CallShield</h1>

<p align="center">
  <strong>Open-source spam call blocker and text screener for Android</strong><br>
  30+ detection layers with an on-device ML model | 51,673 spam numbers | Real-time caller ID | RCS filter | No API keys
</p>

<p align="center">
  <a href="https://github.com/SysAdminDoc/CallShield/releases/latest"><img src="https://img.shields.io/github/v/release/SysAdminDoc/CallShield?style=flat-square&color=a6e3a1" alt="Release"></a>
  <img src="https://img.shields.io/badge/Spam%20Numbers-51%2C673-f38ba8?style=flat-square" alt="51,673 Numbers">
  <img src="https://img.shields.io/badge/JVM%20unit%20tests-2665-94e2d5?style=flat-square" alt="2665 JVM unit tests">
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

CallShield blocks spam calls and flags spam texts with an on-device engine of more than **30 detection layers**. They include a gradient-boosted tree ML scorer, bounded campaign and churn evidence, conservative carrier identity signals, an RCS notification filter and real-time caller ID. Its 51,673-number database sits alongside a trending-numbers feed the app checks every 30 minutes. There are no accounts and no tracking.

The database keeps `data/spam_numbers.json` as a stable legacy GitHub-raw
endpoint for older clients, while current builds bundle a hash manifest and
256 content-addressed shards. The manifest, the legacy database, the trending
feeds and the model weights each carry a detached ECDSA P-256 signature, and the
app refuses any of them that doesn't verify against a key built into it. Devices
fetch only changed shards, check every shard against the signed manifest before
a transactional Room refresh, and fall back to the legacy snapshot when the
shard service is unavailable.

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

1. **Install the APK** from the [latest release](https://github.com/SysAdminDoc/CallShield/releases/latest). [Installing](#installing) has the signature details. If a sideloaded install won't take its permissions, see [Permissions look granted but nothing works](#permissions-look-granted-but-nothing-works). A phone in Brazil, Indonesia, Singapore or Thailand may hold the install back, and [Phones that block apps from unregistered developers](#phones-that-block-apps-from-unregistered-developers) has the way around it.
2. **Run the setup wizard.** Phone and SMS access and the Call Screening role are required when Android supports screening. Notifications, Notification Access and Overlay are optional. Notification Access powers the RCS filter, push-alert caller trust and meeting mode, and Overlay shows live caller ID. The review at the end says what each skipped grant turns off.
3. **Pick a protection level.** Setup ends with Recommended, Strict or Contacts only. Recommended keeps the default call and text controls. Strict adds aggressive call checks, blocks hidden callers and turns on quiet hours. Contacts only lets contacts and trusted numbers ring. Home and Settings switch levels later with Undo, and **Run setup again** in Settings walks through everything once more.
4. **Let it sync.** Home runs the first database sync by itself. After that the database is checked every six hours and the trending feeds every 30 minutes.

New installs use the AMOLED theme. Settings opens on Basic, which covers blocking,
safety, notifications and appearance. Advanced holds detection, lists, backup and
the rest. Switch the theme to Graphite, Light or System under Appearance.

For a full walkthrough of every toggle with its default, see [docs/getting-started.md](docs/getting-started.md).

Version highlights for each release are in [CHANGELOG.md](CHANGELOG.md).

## How It Works

1. **51,673 imported spam numbers.** Sources include FCC consumer complaints (2+ reports each), FTC Do Not Call complaints, numbers the maintainer reviewed by hand, and community reports that several people confirmed or that a recent FCC complaint backs up.
2. **30+ detection layers and ML.** The database, heuristics, bounded campaign and churn detection, an on-device gradient-boosted tree, SMS content and burst analysis, the RCS filter, STIR/SHAKEN and more.
3. **Real-time caller ID overlay.** The local verdict appears as the phone rings. An optional SkipCalls check covers locally suspicious calls, and a SIT tone tells autodialers the line is dead.
4. **Trending feeds.** The app checks for trending spam numbers and campaign ranges every 30 minutes. The maintainer regenerates them by hand from new community reports.
5. **Callback-aware.** It won't block a number you recently called or keep answering, a callback after a local emergency call, or a caller who tries twice in five minutes.
6. **Community-driven.** One-tap anonymous reports go through a Cloudflare Worker, and the maintainer merges them into the database.

## v1.15.0 Highlights

Help for someone who misses calls or picks up the wrong ones, and Recent tells you more about every call.

- **Caregiver limits.** Put a 5 to 60 minute limit on calls from numbers outside your contacts, or on every call. Thirty seconds before the end you can add 5 minutes, or hang up and call a trusted person in one tap. Keep CallShield on the phone stops anyone from force stopping or uninstalling it in one step.
- **Senior care.** It keeps the ringer from going too low, rings louder when nobody answers, says who's calling, flashes the camera light and chimes about a missed call from a contact. It can put an answered call from someone you know on speaker. Hide block buttons takes Block off the call screens so nobody gets blocked by mistake.
- **A Settings PIN.** Four to eight digits guard Settings and every switch that lowers protection. Turning protection on never asks for it.
- **More about each call.** Recent shows how long a call rang and how long you talked, why an unanswered call ended, and times to the second. Numbers from any country show their place and the carrier they started with, from data that ships inside the app.
- **Private trusted contacts.** Names and notes on trusted numbers are encrypted on the phone. The list has a search box, a shortcut on the app icon, and CSV or JSON export.
- **Around the app.** Turkish joins the languages, and you can load your own translation from a JSON file. Brazilian SIMs block 0303 telemarketing calls by default, external blocklists can carry caller labels (YACB's sia.zip too), and the ML check stopped flagging numbers for their area code alone.

## v1.14.0 Highlights

Two new languages, and a switch that keeps the app off the network entirely.

- **Spanish and Brazilian Portuguese.** Both are in the language picker now, along with Simplified Chinese, and a language you set in Android's own settings sticks the first time the app opens.
- **Strict offline.** One switch under Advanced stops every network request. Blocking keeps running on the database you already have.
- **Many calls at once.** Long-press a call in Recent or the Blocked log, tap more, then block, report or mark them not spam together. One Undo takes the batch back.
- **Numbers that never call.** Mark a line like the one on the back of your bank card, and a call faking it is blocked even when the number is in your contacts.
- **Tablets and foldables.** On a tablet held sideways a number's page opens next to the tabs, and a half-open foldable splits the two along its hinge.
- **Around the app.** Texts that ask you to dial a call forwarding code get a warning, Statistics has a spam map and a Last 30 days card, and on an Indian SIM the 1600 and 1601 numbers ring through. Text screening catches more than twice as many scam texts on a sample its rules weren't written against.

## v1.13.0 Highlights

Report now blocks the number for you, the Rules screen handles many rows at once, and links in chat apps stay on your phone.

- **Report blocks too.** Report on a number's screen or in Lookup sends the anonymous report and blocks the number on your phone, with Undo to take the block back off. Lookup offers Report on every number now, and Report spam number on the More tab opens it ready to type.
- **Rules that sort.** The Blocked list sorts by newest, by number or by how often each number was blocked. Long-press a row on any Rules tab to pick several, then unblock or delete them together. One Undo brings them all back.
- **Links in chat apps.** With link checks on, links in WhatsApp, Signal, Gmail and the other chat and email apps you screen only go through the OpenPhish list CallShield downloads. A flagged one gets the same phishing alert as a text.
- **Hidden codes on Android 15.** Android now hides one-time codes from apps like CallShield. It leaves those notifications alone and still warns you when one arrives during or just after a call from an unknown number.
- **Two SIMs.** The caller ID popup stays up for a call on the second SIM, and Answer and hang up rejects instead of answering when either SIM is roaming.
- **Around the app.** The post-call screen has a Call back button, and the Recent tab shows how each call was handled when it came in. Setup spots a copy from an installer that won't let Android allow SMS and call logs, and the Chinese translation covers nearly every screen. TalkBack reads each count tile with its label, and a database error no longer closes the app.

## v1.12.0 Highlights

Reports from other users now show before a number is confirmed, and Report on a number's screen finally reaches the database.

- **Reported by other users.** A number that people on two different networks reported on the same day, and nobody marked as not spam, reads "Reported by 2 CallShield users, not confirmed" in the caller ID popup and the after-call notice. It never blocks a call by itself.
- **Faked support lines.** Real calls from 50 published support lines that scammers like to fake (Apple, the IRS, Social Security, Medicare and the big banks) ring when your carrier verified them. A faked one is still blocked, and the reason says whose number it was.
- **Report counts.** Report on a number's screen sends the anonymous community report and says when the number is already listed or you reported it before. My reports in More lists what you sent in the last 90 days, with Send not spam to take one back.
- **Lookup checks a message.** Paste a text you're unsure about and it gets the same content rules and link checks as an incoming one, on the phone.
- **Smarter suggestions.** Home spots a campaign that calls from a new number in one exchange every day or so and offers to block that exchange. A number's screen offers its area code outside North America too, like +33 1 for Paris.
- **Around the app.** Permission buttons open App info once Android stops asking, backups carry your subscribed blocklists, a call from abroad is labeled with its country, and times read the way your language says them.

Earlier releases are in [CHANGELOG.md](CHANGELOG.md).

## Detection Pipeline (v1.15.0)

All detection layers implement a shared `IChecker` interface and run in priority order through `CheckerPipeline.run`. The first layer with a verdict wins, and each layer is tested on its own. Priorities are stable numbers, and the ladder below is the live order.

| Priority | Layer | Verdict | How It Works |
|---------:|-------|---------|-------------|
| 11000 | **Emergency Number Floor** | Allow | Recognized emergency and public-safety numbers always ring, ahead of every rule (calls only) |
| 10900 | **One-Time Code Floor** | Allow | Short texts carrying a verification code are never flagged, so sign-ins keep working (texts only) |
| 10000 | **Manual Whitelist** | Allow | Numbers you marked as always allowed, emergency contacts included, and the number block an entry covers when you chose one |
|  9000 | **Contact Whitelist** | Allow | Numbers in your phone's contacts always pass through |
|  8800 | **Contacts-Only Mode** | Block | Calls outside your contacts and trusted numbers are blocked |
|  8500 | **STIR/SHAKEN Failed** | Block | Carrier-authenticated caller ID failure gets blocked before heuristic layers |
|  7000 | **User Blocklist** | Block | Your own exact blocks, permanent or temporary |
|  6900 | **System Block List** (A4) | Block | Read-only bridge to Android's `BlockedNumberContract`. Respects stock Phone/Messages blocks |
|  5500 | **Wildcard / Regex** | Block | Custom patterns like `+1832555*` or full regex, now with optional schedule |
|  5400 | **Range Patterns** (A5) | Block | Length-locked `#` patterns like `+33162######`, with schedule + coverage safety rail |
|  5360 | **Expecting a Call** | Allow | Opt-in window (1 hour, 3 hours or until midnight) from Home or a Quick Settings tile. Unknown and hidden callers ring, and contacts-only mode and meeting mode step aside. Your own blocks, wildcard and range rules and a failed caller ID check still win |
|  5350 | **Temporary Allow** | Allow | One-off false-positive recovery from the Blocked Log. Beats all downloaded data, never your own rules |
|  5320 | **Prefix Rules** | Block | Downloaded wangiri country codes, US premium rate (+1900), international premium |
|  5310 | **Regulatory Prefix** | Block | Blocks ranges regulators set aside for sales calls, each with its own switch in Settings > Telemarketing ranges. Spain 400 (from 17 October 2026) and India 140 (TRAI) are opt-in. Brazil 0303 (ANATEL) starts on with a Brazilian SIM. Matches the number with its country code, and without it on a phone from that country |
|  5300 | **STIR/SHAKEN Authenticated** | Allow | Carrier-authenticated caller ID allows through heuristic/ML suspicion, and through a database match only when that row's newest evidence, community reports included, is over a year old and the number isn't trending right now. Explicit blocks still win first |
|  5250 | **Regulatory Allow** | Allow | Protected series that rings through past the database and statistics. India 1600 (banks, insurers and government offices) and 1601 (utilities, logistics and courier companies), per TRAI. On by default with an Indian SIM, and you can turn each one off |
|  5200 | **Spam Database** | Block | 51,673 imported spam numbers plus the trending-numbers feed |
|  5150 | **Database Prefix Expansion** | Block | Blocks last-two-digit siblings of confirmed database entries once enough of them are listed (one by default, up to ten in Settings) |
|  5000 | **Recently Dialed** | Allow | Numbers you called in the last 24h. They're probably calling back |
|  4980 | **Emergency Callback** | Allow | Unknown callbacks can ring through after a local emergency call during the configured grace window |
|  4950 | **Answered Caller** | Allow | Numbers answered repeatedly inside the configured lookback window |
|  4900 | **Repeated Urgent** | Allow | Same number calls 2x in 5 min → allowed through |
|  4850 | **Caller Name Trust** | Allow | Carrier-presented name matches one of your trust patterns (requires the device to provide a name during screening) |
|  4700 | **Push-Alert Bridge** (A3) | Allow | Uber/DoorDash/Amazon/Gmail notification about an arriving call? Let it through |
|  4500 | *Campaign Recorder* | None | Side effect only. It records the call for the burst detection below |
|  4300 | **Region Rules** | Block | Opt-in offline blocking outside the US/Canadian regions and country calling codes you allow |
|  4000 | **Quiet Hours** | Block | Block all non-contact calls during configurable hours (calls only) |
|  3500 | **Frequency Auto-Block** | Block | With call log access, numbers with 3+ incoming calls that rang in 7 days get auto-blocked. Screened blocks and silences don't count |
|  3000 | **Heuristic Engine** | Block | North American VoIP ranges, neighbor spoofing, toll-free and rapid-fire checks. International risk checks also run |
|  2500 | **Campaign Burst** | Block | NPA-NXX prefix clustering detects coordinated spam waves |
|  2250 | **Caller Name Rules** | Block | Carrier-presented names can match bounded, user-defined `*`/`?` patterns after every allow layer (requires the device to provide a name during screening) |
|  2000 | **ML Spam Scorer** | Block | 20-feature on-device gradient-boosted tree model |
|  1500 | **Meeting Mode** | Silence | Opt-in. While a meeting app you pick shows a call in progress, calls from outside your contacts go quietly to voicemail. Runs on notification access, with no calendar permission |

One check runs before the ladder for calls. A number you marked as never calling you (a bank's published line, say) is blocked right away, ahead of your contacts and your allow list, because a call showing it has to be spoofed. Emergency numbers can't be marked.

SMS-specific layers run after the shared chain, in their own priority order: **SMS Keyword Rules** (5400, with schedules) → **Carrier Scam Label** (4750, a sender your carrier renamed to its scam label, such as Singapore's Likely-SCAM) → **SMS Context Trust** (4700, trusted-sender allow) → **SMS Burst Protection** (4650) → **SMS Content Analysis** (1900, with 30+ regex patterns, URL shorteners, suspicious TLDs and the spam-domain list). Both SMS rule layers read the text after fullwidth letters, invisible characters and Cyrillic or Greek letters posing as Latin are undone, and a link or brand name hiding such characters counts against the message. A stranger's first text that fishes for a reply without a link counts too: "Hi mum, this is my new number", "Is this Sarah?", "sorry, wrong number". It has to come from a phone number you've never texted or heard from, and on its own it only blocks in aggressive mode, because a real kid with a new phone writes the same words.

> **A flagged text still reaches your inbox.** Calls are different from
> messages here, and the table above is about verdicts, not delivery. CallShield
> screens calls through Android's `CallScreeningService`, which can actually
> reject a call. For messages it listens on `SMS_RECEIVED_ACTION`, and since
> Android 4.4 that broadcast cannot be aborted by anyone. Only the default SMS
> app receives `SMS_DELIVER_ACTION` and controls what lands in the inbox, and
> becoming the default SMS app would mean replacing your whole messaging app.
> So an SMS or RCS verdict logs the message, notifies you, and feeds the
> statistics. It does not delete the message or stop it arriving.

### Additional Layers
- **Caller ID Overlay**. Suspicious calls (heuristic score 30-59) can use an explicit, default-off live enrichment option that checks SkipCalls. Clean calls never trigger it
- **Region & caller-name rules**. Opt-in offline blocking outside the US states, Canadian provinces, area codes (`+1809`) and country calling codes (`+39`) you allow, plus bounded `*`/`?` trust and block patterns for carrier-presented caller names. Explicit number, system, prefix and wildcard blocks, and all allow layers, keep priority. Area codes absent from the pinned NANP table pass through this regional rule
- **Message notification screening**. Once Notification Access is on, Google Messages and Samsung Messages are screened by default. AOSP Messages, SMS Organizer, Signal, WhatsApp, WhatsApp Business, Gmail, Outlook and Thunderbird can each be turned on. A match in a private messenger or an email app shows a separate warning and leaves the original notification alone.
- **URL Safety**. Local spam-domain checks stay on-device. Optional link checks use PhishTank and a six-hour OpenPhish feed. PhishTank receives only the site's base domain, and never sees links from chat or email apps, which are matched on the phone only
- **Codes during unknown calls**. When a one-time code arrives during a call from someone who isn't in your contacts, or in the 10 minutes after it, CallShield warns you not to read it out. Bank imposters ask for exactly that code. It warns once per call and never for a contact or a number you've allowed. Silenced calls and calls that rang without a check count too, because you can still pick them up.
- **Protection stays on during unknown calls**. Turning off call screening, text screening or SMS content analysis, or loosening a contact group limit, while someone who isn't in your contacts is on the line (or in the 10 minutes after) waits until those 10 minutes are up. Scam callers talk people into exactly that. A toast says when it takes effect. Until then the switch shows the change, and turning it back on cancels it. The Off profile and the Quick Settings tile wait the same way. With no such call around, changes apply right away.
- **STIR/SHAKEN**. Blocks calls failing carrier caller ID verification (Android 11+)
- **Outgoing call check**. Opt-in, through Android's call redirection role. A call you start to a number on your blocklist, in the spam database, on a premium-rate line or on a callback-scam country code is held, and a notification tells you why and offers Call anyway. So is a number that showed up in a text CallShield flagged as spam in the last 30 days. The notification names the day that text came in, since "call us back" scams pair a fake text with the number to call. Marking the sender Not spam lets those numbers ring again. Contacts and trusted numbers ring through, and a slow check never delays the call. If you wouldn't see the notification, in car mode or under Do Not Disturb for example, the call goes through.
- **Answer & hang up**. Opt-in. A call CallShield would reject is answered without video and hung up after a delay you set (1 to 10 seconds), so spam can't leave a voicemail. Your microphone stays muted while it's connected, and a second spam call that comes in during that delay gets the same treatment right after. Silent voicemail mode, auto-mute and a meeting-mode silence still go to voicemail, and the short answered call never counts toward trusting the caller. Contributed by tikkamasalla
- **How rejected calls show up**. In Settings under When a call is blocked, pick Rejected (the default), Missed or Quiet. Quiet turns off the phone's missed-call alert for calls CallShield rejects, and the call still shows in your call log and the blocked log. Missed logs the call as missed instead of rejected on Android versions that support it (API 37.2) and stays rejected on older ones. Silent voicemail mode ignores it, since those calls still ring through.
- **After-Call Feedback**. "Was this spam?" notification after suspicious calls, plus an optional Android 11+ post-call screen for block/report, call-back and save-contact actions

### Per-Rule Schedules (A7)
Any wildcard, range, or SMS keyword rule can be time-gated to specific days of the week and an hour window. The hour picker supports overnight wrap. `daysMask = 0` is the "no gating" sentinel, so rules created before v1.6 behave identically.

## Live Caller ID Overlay

With the Overlay permission granted, a caller ID card appears as the phone rings. It shows the number, where it's from and CallShield's own verdict. For a locally suspicious call, the default-off **Live caller enrichment** setting also asks SkipCalls about the number:

```
┌──────────────────────────────────────┐
│ Likely spam                          │
│ (212) 555-1234                       │
│ New York, NY                         │
│ Spam score: 50% (Flagged)            │
│ ⚠ SkipCalls: Flagged                 │
│ All sources checked                  │
│ [Search]      [Block]      [Dismiss] │
│ [          Play SIT tone           ] │
└──────────────────────────────────────┘
```

- The card appears at once with the local verdict, which names its reason (for example "50% risk: High-risk VoIP range"), and updates when SkipCalls answers. A scam, robocall, telemarketer or fraud category flags the call. An answer without one of those categories reads "Reported, no category" and leaves CallShield's own warning in place. SkipCalls gives no report count
- If SkipCalls can't answer, the card keeps CallShield's own warning and says no source returned a definitive result. With enrichment off it says the verdict came from on-device checks
- TalkBack reads the header and the verdict as they change. Text is at least 14sp, every button is a 48dp target, and Search looks the number up in the phone's language
- **SIT tone**. The ITU-T E.180 three-tone sequence makes many autodialers mark your number as out of service
- The score is color-coded: green at 0, yellow above 0, orange from 40 and red from 70

PhoneBlock, OpenCNAM and WhoCalledMe were dropped in September 2026. PhoneBlock and OpenCNAM now require accounts, which CallShield never asks for, and WhoCalledMe's domain is parked. `scripts/probe_live_sources.py` checks that SkipCalls still answers the way the app reads it.

## ML Spam Scorer

An on-device **gradient-boosted tree** of 50 trees over 20 features, with a logistic-regression fallback. It's pure Kotlin with no TFLite or other ML library, and it runs in microseconds.

| Feature | Description |
|---------|------------|
| toll_free | 800/888/877/etc. prefix |
| high_spam_npa | Area code in high FTC/FCC complaint set |
| voip_range | NPA-NXX in known VoIP spam carrier range |
| repeated_digits_ratio | Fraction of most-common digit |
| sequential_asc/desc_ratio | Sequential digit pairs |
| all_same_digit | All 10 digits identical |
| nxx_555 | Exchange is 555 (test numbers) |
| last4_zero | Subscriber is 0000 |
| invalid_nxx | NXX starts with 0 or 1 (NANP-invalid) |
| subscriber_all_same | Last 4 digits all same (9999) |
| alternating_pattern | Even/odd positions uniform (5050505050) |
| nxx_below_200 | Often unassigned ranges |
| low_digit_entropy | Fewer than 4 distinct digits |
| subscriber_sequential | Last 4 form ascending/descending run |
| + 6 additional | Campaign proximity, time-of-day, call frequency, area code density, prefix heat, neighbor spoof score |

The maintainer trains it by hand from the CallShield database (50K positive and 50K negative samples). The scorer uses the threshold stored in the weights file, which is 0.648 for the model that ships today. A quality gate scores the 20% of rows training held out, with the same inference the app runs, and fails when F1 drops below 0.45.

SMS content regressions use a separate CC0 corpus that CallShield wrote itself. It covers eight languages, the three sender forms, each kind of link, legitimate messages and hard negatives, and the test reports precision, recall and false-positive rate by language and message type without shipping personal data. Every spam message it catches is checked again in disguise (zero-width characters between letters, Cyrillic look-alike letters, fullwidth text, a hidden character in its link) and each copy has to be caught too: `./gradlew :app:testDebugUnitTest --tests com.sysadmindoc.callshield.data.SmsEvaluationCorpusTest`.

The same test runs 5,000 real smishing reports sampled from the IMC 2025 dataset (Agarwal, Papasavva, Suarez-Tangil and Vasek, "Fishing for Smishing", CC BY 4.0) in 63 languages. It prints recall for each language, with precision and false alarms taken from the clean messages above, and each large language has a floor it can't drop below. The number is humbling. Content rules alone catch 30% of those reports, and 27% of the wrong number and "hi mum" scams. On the half of the sample the rules weren't written against it's 26%, and that's the fairer number. Part of the gap is the dataset: it replaced every link with a placeholder, so the link rules see a link but never its host. `python scripts/sample_imc25_corpus.py` redraws the sample from a pinned copy of the dataset, and `IMC25-NOTICE.txt` next to it in `app/src/test/resources/sms-corpus/` credits it.

A second set keeps the rules honest. Mishra and Soni's SMS Phishing Dataset (Mendeley Data, 2022, CC BY 4.0) comes from a different collection, and no rule was written against it. It has 562 phishing texts, 435 older prize and ringtone spam texts (mostly UK and India, 2003 to 2012) and 4,834 real clean ones. Both sets are scored at aggressive mode's bar. There the rules catch 38% of the phishing and 14% of the spam, and they flag 23 of the clean texts. Recall can't drop below those numbers and the clean count can't rise. `python scripts/sample_mendeley_sms_corpus.py` rebuilds it from the pinned download, and `MENDELEY-NOTICE.txt` credits it.

## Features

### Number Lookup
- Instant spam check through every detection layer, with an animated confidence gauge for probabilistic signals
- Auto-paste from clipboard, area code lookup (453 active geographic NANP codes), haptic feedback
- Verdict cards lead with the deciding rule or causal signal, show confidence only for
  probabilistic layers, and keep “This is not spam” / “Remove my rule” actions visible
- On-request SkipCalls spam lookup
- Message mode: paste a text and it runs through the same content rules and link checks as an incoming one, on the phone. Only link domains go out, and only to URL feeds you turned on

### Recent Calls & Blocked Log
- Recent calls with contact names, risk indicators, call type icons and filter chips (All, Incoming, Outgoing, Missed, Spam)
- Each call in Recent shows how long it rang and how long you talked, and an unanswered one says why (Not answered, Declined by you, Do Not Disturb was on and more, Android 12 and newer). Times in Recent and the Blocked log include seconds
- Where a number is from, for any country, and the carrier its range was first given to. The place data ships in the app, so nothing is looked up online
- Blocked log with swipe-to-dismiss and Undo, a Clear log button that offers Undo, grouping with severity-scaled accent bars, and Calls, Texts and Reason filters.
  Swipe actions also have equivalent TalkBack/switch-access actions and 48dp touch targets
- Long-press a call in Recent or the Blocked log to pick it, tap others to add them, then Block, Report or Not spam them all at once. One Undo takes back the whole batch, and Report still sends each number at most once a day
- On a tablet held sideways, a number's page opens beside the tabs instead of over them. A half-open foldable splits along its hinge with nothing on the crease, and wider screens put the tabs in a rail down the side. The back swipe shrinks the page as you drag, and back closes search
- Staggered entrance animations, shimmer loading skeletons

### Assistive Telephony
- RTT calls receive an immediate allow from the screening service. CallShield doesn't reject,
  silence, or launch the caller-ID overlay for an active RTT session.
- Block reasons are spoken as complete plain-English sentences, while swipe-only block, delete,
  and unblock actions remain available through accessibility actions.

### Rules Management (6 tabs)
- Blocked, Wildcards, Ranges, Keywords, Trusted, Database
- Export/import blocklists as JSON, per-rule enable/disable toggles
- Regex validation before adding wildcard rules
- Inline priority-conflict warnings name the whitelist, emergency allow, or block rule that wins before an overlapping rule is saved
- A trusted number can also let its number block through, for an office or a practice that calls from a row of lines. Pick the numbers that differ only in the last 2 or 3 digits and the entry reads `(555) 234-56XX`. It's off until you pick it, and a number in the block that you blocked by itself stays blocked
- Mark a bank's published line as one that never calls you (from the number's page, or the checkbox when you add a number). A call showing it is blocked even when it's saved in your contacts, since the real bank never calls from it. Calling it yourself still works, and its texts aren't touched
- Give a trusted number a private name. It shows on the caller ID overlay, the number's page, notifications and the screen after a call. Names and notes are stored encrypted with a key Android's Keystore holds. The trusted list has a search box, a Private contacts shortcut on the app icon opens it, and it exports and imports as CSV or JSON

### Statistics
- Weekly bar chart with daily breakdown
- Detection source donut chart
- Monthly trend line
- Last 30 days by what caught each entry (spam database, community reports, your rules, machine learning, campaigns). Tap a row to open just those entries in the Blocked log
- Top offenders, area code heatmap, hourly heatmap
- A tile map of US states and Canadian provinces shaded by blocked calls
- Protection Test shows local WorkManager attempts and Android stop reasons, with a warning when background quota repeatedly defers protection refreshes

### Smart Features
- Expecting a call. From Home or its own Quick Settings tile, unknown callers ring for an hour, three hours or until midnight, with a countdown notification and End now
- Smart suggestions. Spots area codes that keep calling, and a campaign that cycles through new numbers in one exchange (737-259-xxxx) over days, and blocks either in one tap with Undo
- Weekly trend indicator. Shows if spam is increasing or decreasing vs last week
- Last blocked preview card on dashboard with tap-to-inspect
- Blocking profiles: Recommended / Strict / Contacts only / Personal / Sleep / Off, with Undo
- Callback detection + repeated urgent caller allow-through
- FTC Do Not Call complaint filing
- After-call "Was this spam?" feedback notification

### Caregiver and Senior Care
- A call time limit of 5 to 60 minutes, for numbers outside your contacts or for every call. Thirty seconds before the end a notice counts down and offers Extend 5 min, or hangs up and opens the dialer with a trusted person's number. No extending for unknown callers ends a stranger's call right at the limit
- A Settings PIN of 4 to 8 digits in front of Settings and anything that lowers protection, the Quick Settings tiles included. It's stored hashed and never backed up
- Senior care on the Basic tab: a floor for the ringer volume, a ring that gets louder, the caller's name spoken aloud, strong vibration and a blinking camera light. Missed calls from contacts chime again until they're seen, for up to an hour. WhatsApp, Telegram and Signal calls count too
- Hide block buttons in Senior care takes Block off notifications, the caller popup and the call screens, so nobody gets blocked by mistake. Show block buttons brings it back for 30 seconds
- Speaker on answer in Senior care moves an answered call from a contact or a number on your allow list to the speaker, unless a headset is in use. Your phone app keeps its own call screen. Android 12 and later only allow this after one command from a computer with USB debugging on: `adb shell appops set com.sysadmindoc.callshield MANAGE_ONGOING_CALLS allow`. Settings shows the command and copies it for you. Uninstalling CallShield clears the grant
- Keep CallShield on the phone, in the Caregiver card, makes CallShield a device admin that uses no admin powers. Android then greys out Force stop, and Uninstall goes to a page that turns the admin off first and warns whoever is holding the phone to hang up and call family if a caller asked for this. Turning the switch off asks for the Settings PIN

### Home Screen Widget
- Today's blocked count with a trend against yesterday, and the all-time total
- How long ago the last block was
- Whether protection is on. Tapping the widget opens the app

### Community
- **One-tap anonymous contribution** via [Cloudflare Worker](https://callshield-reports.snafumatthew.workers.dev). Each number and vote goes out at most once a day, and a report made offline is sent when the connection returns
- "Not spam" reports can put a community-only number up for maintainer review. They never remove a number by themselves
- Share spam warnings to any app

### Data & System
- Selective backup/restore for rules, non-secret settings, and opt-in logs, plus CSV log export and auto-cleanup (7/14/30/90 days)
- Database sync every 6 hours, a trending-feed check every 30 minutes, and a daily digest notification
- External blocklist subscriptions (Settings > External blocklists) take HTTPS CSV, TXT or JSON number lists of up to 1 MB and 20,000 rows. Each list is fetched again once a day, or on the interval it declares in its header (`# Expires: 12 hours`, or `"expires": "12h"` in JSON), never more often than every six hours and at least weekly. A download that comes back empty or with under half the list's numbers isn't applied in the background. The list keeps its last good copy and says why on its row. Each row shows the list's name, the host it comes from, how many numbers it holds and when it last updated, and TalkBack reads it as one item. A row's switch turns its list off or on. Tapping the list's name does nothing. Removing a list takes its numbers out straight away, and Undo puts both back without downloading the list again
- The same card takes caller label lists, from a link or a file. A label list names numbers instead of blocking them ("Label: X, from list Y" on the overlay and the number's page), a label in a spam category blocks the call too, and a YACB database (sia.zip) imports as one
- The same card opens with Recommended lists for places the bundled database barely covers: OpenCallShield (Colombia, MIT), SpamChile (Chile, GPL-2.0), Turkish Spam Numbers (Turkey, GPL-3.0) and Lista Hũ (Paraguay, CC BY-NC-SA 4.0, reports since January 2025, since the whole list is past the size limit). Each row shows the country and a link to the license next to Add, and nothing is downloaded until you tap it. Adding one fetches it straight from its own repository. None of them is folded into CallShield's database. Each list declares its country's number plan, so a number written the local way (`3131918305`, `03395051735` or `00573390714583` in the Colombian list) is stored as +57 whatever country your phone is in. That holds for the same link typed in by hand, too. The catalog ships in the app and a signed copy is refreshed on every sync, so a list can be added between releases
- If GitHub is blocked where you live, Settings > Feed mirror takes a second address for the protection data. CallShield asks GitHub first, then the mirror, then falls back to the copy bundled with the app. For ten minutes after GitHub couldn't be reached at all, the mirror goes first. One tap fills in jsDelivr (`https://cdn.jsdelivr.net/gh/SysAdminDoc/CallShield@master/`), which serves the same files and can run up to 12 hours behind. Mirrored files go through the same signature check, so a mirror can't alter the data, though it can hold back updates. [data/README.md](data/README.md#mirrors-and-recovery) covers running your own
- Two Quick Settings tiles (protection on or off, and Expecting a call), app shortcuts and a home screen widget
- Protection test validates all layers and permissions, including checker errors and deadline cutoffs
- More > My reports lists the community reports this phone made in the last 90 days, with each one's date and whether it was sent, is waiting to send, or didn't go out. A spam report made by mistake can be followed with Send not spam, which goes through the same outbox. The list stays on the phone and isn't backed up
- Rules surface priority conflicts after sync and edits, with the winning rule and a review path
- Home leads with localized blocked-call/text outcomes and collapses completed setup into a review row
- Home shows a card when a newer release is out, read from a signed file that syncs with the spam database, so no extra host is contacted. Optional weekly GitHub Releases update checks are off by default and only offer release/SHA256 links
- Maintainer data regeneration uses the gated `scripts/import_all_sources.py` pipeline. Legacy direct writers aren't supported
- Onboarding wizard with permission requests

## Data Sources

### Database (51,673 numbers + 560 range prefixes, locally maintained)
| Source | Method |
|--------|--------|
| **FCC Consumer Complaints** | Socrata API, 500K records, min 2 reports |
| **FTC Do Not Call** | `api.ftc.gov` (DEMO_KEY) |
| **Saracroche** | French telemarketing ranges, imported as compact prefixes when the maintainer asks for them |
| **PhoneBlock** | Optional authenticated bulk snapshot, maintainer import only |
| **Nomorobo IRS** | Optional carrier-authorized callback-scam CSV feed |
| **ToastedSpam** | Community curated list. It's served over plain HTTP, so the importer skips it unless the maintainer allows insecure sources |
| **Reviewed numbers** | Numbers the maintainer checked by hand, usually after a GitHub report, kept in `data/spam_numbers_approved.json` |
| **Community Reports** | Anonymous via Cloudflare Worker |

The source importer also has optional adapters for **PhoneBlock's** versioned
bulk list. PhoneBlock requires an account for bulk downloads, so that adapter
runs only when the maintainer has access, and the app itself no longer contacts
PhoneBlock. Run `python scripts/import_all_sources.py --include-saracroche` to
refresh the French ranges. Add `--phoneblock-limit 5000` and
`PHONEBLOCK_API_KEY` only when the maintainer has bulk-feed access. Saracroche
range data is published under CC BY-NC-SA 4.0, must retain attribution and
those downstream restrictions, and is accepted only as a `+33` French
allocation. A successful non-empty refresh expires removed Saracroche ranges.
A failed or empty response keeps the last known good set.

Every feed is declared in `data/source-manifest.json` with its access mode,
geography, licence, attribution, parser version, redistribution policy, and
freshness window. Each importer run writes a local `data/source-snapshot.json`
for release review. It's deliberately left out of the APK. After the
community merge, its health section adds per-source freshness, accepted and
quarantine counts, corroboration, and bounded false-positive rates without
copying phone numbers, contacts, SMS, or call audio. Anonymous `not_spam`
votes never change the database by themselves. Once they outnumber a
community-only row's reports, the row becomes a review candidate. After an
operator marks it `approved: true`,
`python scripts/merge_community_reports.py --apply-reviewed-corrections`
can decay or remove only that community-only contribution. FTC and FCC runs
persist bounded high-water cursors in `data/source-cursors.json`, which the
importer creates on its first run. They keep caller-ID and callback-business
evidence as separate roles, and don't promote unverified complaint-only rows
without independent caller corroboration. The importer leaves out complaints
with missing or future dates. `data/source-freshness.json` records the newest
complaint date (for FCC, the day FCC published it), and the weekly check flags an FTC or FCC feed when that date
falls outside its freshness window.

The importer also accepts a carrier-authorized Nomorobo IRS callback-scam CSV
feed without embedding credentials in the app. Pass the HTTPS URL with
`--nomorobo-irs-url` (or `NOMOROBO_IRS_FEED_URL`) and, if required by the feed,
the bearer token with `--nomorobo-irs-token`/`NOMOROBO_IRS_TOKEN`. The adapter
is disabled unless explicitly configured and rejects cleartext URLs. It doesn't
scrape Nomorobo's restricted carrier feed.

### Hot List (checked every 30 minutes, regenerated by hand)
| File | Contents |
|------|----------|
| `hot_numbers.json` | Top 500 trending numbers from the last 24 hours. Each needs 4 reports spread over at least two hours, from 3 reporters on the same UTC day |
| `hot_ranges.json` | NPA-NXX prefixes where at least 4 trending numbers drew reports from at least 6 reporters between them on one UTC day |
| `spam_domains.json` | Phishing/spam domains from community SMS reports |

### Real-Time Lookup (overlay only)
| Source | What It Returns | Auth |
|--------|----------------|------|
| **SkipCalls** | Spam flag and category | None |

### URL Safety (post-decision)
| Source | What It Checks |
|--------|---------------|
| **Local spam-domain list** | Checks known spam domains on the phone |
| **PhishTank** | Optional link lookup. It receives only the site's base domain |
| **OpenPhish** | Optional feed, checked for updates after six hours of use. Matches stay on the phone |

### Number Place Data (bundled)
The place a number belongs to and its range's original carrier come from Google's [libphonenumber](https://github.com/google/libphonenumber) geocoder and carrier tables (Apache License 2.0), read through David Drysdale's [phonenumbers](https://github.com/daviddrysdale/python-phonenumbers) port. `scripts/generate_number_geodata.py` packs them into `app/src/main/assets/number_geodata.bin`.

## Security

- **Network security config**. Cleartext traffic disabled in production
- **Signing credentials**. Stored in `local.properties`, not hardcoded in build files
- **Restricted FileProvider paths**. Shares only the export, backup and crash-report folders
- **Scoped backup**. Cloud backup includes non-secret settings and an imported language file only. The
  sensitive database is limited to direct device transfer and explicit
  user-created portable backups
- **Damaged database recovery**. Android deletes a database the moment it finds a
  damaged page. Before it does, CallShield copies out your own blocks, allow list and
  rules, puts them into the fresh database and downloads the spam list again
- **APK privacy gate**. Builds package only the five runtime protection feeds.
  Verification rejects raw community submissions and maintainer files
- **Direct-boot boundary**. A minimal device-encrypted mirror keeps explicit
  user blocks active before first unlock. The full database and settings remain
  credential-encrypted
- **Community report abuse controls**. The Worker requires a Cloudflare client
  identity and separates malformed requests from unavailable or corrupt rate-limit state.
  It counts an IPv6 client by its /64, and trending corroboration takes at most two /64s from one /48, so one
  subscriber can't pass as many reporters by rotating addresses. Each client gets 5 reports a minute, each /48 gets
  20 and the whole Worker gets 30, and a body over 10 KB is refused before it's read in full

## Privacy

Call and message decisions run on the phone. No personal data is collected. CallShield makes these network requests:
- The spam database, trending feeds, the new-release notice and the recommended-list catalog, from this public repository on GitHub, or from the feed mirror if you set one
- Live caller enrichment, which is off by default and runs only for locally suspicious calls. The setting names every destination host before a number is shared
- Community reports to the Cloudflare Worker. Each report is committed as a public JSON file to this repository's `data/reports` folder, and the next merge folds it into the database. It holds the reported number, the report type and time, the report's random id, and two reporter IDs that change every day (keyed HMACs of your network's /48 and /64, so the same network can't be linked across days or turned back into an address). An SMS report adds the linked domains and link labels, never message text. The report never holds your IP address. To stop floods and repeat reports, the Worker's short-lived store keys a duplicate check on your IPv4 address or IPv6 /64 until midnight UTC, and when Cloudflare's rate limiter is unavailable its fallback counter does the same for one minute. A network that reports a number on hold for scripted reports gets a mark there too, until midnight UTC, and its reports are dropped until then. All of these expire on their own. The Worker also counts how many reports it stored, refused as repeats or dropped each day, with no number or address in the counts, and keeps those for 90 days
- Local spam-domain checks don't disclose SMS or RCS links. Optional PhishTank lookups send only the site's base domain of SMS and RCS links, never chat or email ones, and the OpenPhish feed is downloaded for local matching. Neither receives message text
- External blocklists you subscribe to, fetched from the addresses you entered or from the recommended lists you added
- The update check, which is off by default. When it's on, it asks GitHub Releases once a week

Strict offline mode (Settings > Advanced) turns every one of these requests off. Blocking keeps running on the database already on the phone.

No API keys. None required, none optional, no credential entry anywhere in the app. No accounts. No analytics. No ads.

## Requirements

- Android 10+ (API 29)
- STIR/SHAKEN requires Android 11+ (API 30)
- Caller ID overlay requires "Display over other apps" permission
- RCS filter requires Notification Access permission
- Speaker on answer requires Android 12+ (API 31) and a one-time `adb` grant

## Installing

Every release from v1.7.37 onward is signed with a new key. The original
keystore password was lost in a machine rebuild, which also meant releases
v1.7.26 through v1.7.29 shipped unsigned and would not install at all, so the
key was rotated rather than recovered.

**Upgrading over an older install can fail with a signature mismatch.** Android
refuses to replace an app with a build signed by a different key, and releases
before v1.7.37 were signed with keys that are no longer available. If the
install fails, you have to uninstall first, which erases your rules and logs,
so export them before you do:

1. Open CallShield, go to **Settings → Advanced → Backup & restore**, and create a portable
   backup. Save it somewhere outside the app, and set a passphrase if the
   backup includes logs.
2. Uninstall CallShield.
3. Install the new APK and restore from that file.

A fresh install is unaffected, and upgrades between v1.7.37 and later releases
work normally.

Still on v1.7.37 or v1.7.38? Those builds can't download protection data
anymore, because the server certificates they trust were replaced in August
2026. Install the latest release over them. It's signed with the same key, so
your settings stay.

Verify an APK before installing it:

```bash
apksigner verify --print-certs CallShield-vX.Y.Z.apk
```

The signer certificate SHA-256 must be:

```
920e583ae6ce9f3863a6b3b8847e927d53a66c38a245e12e30ce124c9f4a75f5
```

Every release also ships a `.sha256` sidecar for the APK itself.

### Permissions look granted but nothing works

Two different Android blocks cause this, and from the outside they look the same.

#### Restricted settings

On Android 13 and later a sideloaded app is put behind **restricted settings**.
The system holds back SMS permissions and notification access from an app that
was installed from a downloaded file, and the permission dialog either never
appears or appears and changes nothing. GrapheneOS and CalyxOS apply this the
same way stock Android does, and it's the most likely reason CallShield sees no
messages after a clean sideload.

To lift it:

1. Long-press the CallShield icon and open **App info** (or Settings → Apps →
   CallShield).
2. Tap the **⋮** menu in the top right and choose **Allow restricted settings**.
3. Confirm with your device PIN or biometric.
4. Reopen CallShield and grant the permissions again. Onboarding rechecks each
   one and will move on by itself once they take.

Setup points you here too. If a permission you went to grant comes back still
off, setup shows this hint with a button that opens App info. An app store or
installer app that installs CallShield itself skips restricted settings, though
the next block can still apply.

#### An installer that holds back SMS and call logs

Since Android 10, SMS and call log access only work when whatever installed the
app allowed them at install time. The phone's own package installer (what your
Files app or browser hands an APK to) does, and so does adb. Some app stores and
installer apps don't. Android then never asks about SMS or call logs, and their
switches in App info flip straight back to **Deny**. Allow restricted settings
doesn't help with this one.

To fix it, download the APK from the
[latest release](https://github.com/SysAdminDoc/CallShield/releases/latest),
open it in your Files app and install it over the copy you have. It installs as
an update, so your settings and history stay. On Android 13 and later you may
then need the restricted settings steps above. When SMS and call logs don't
take, setup names the app that installed CallShield and links the release.

If neither block fits, the permission was just denied. Grant it from
**App info → Permissions**. After you deny a permission twice Android stops
showing the prompt, so onboarding sends you to App info instead of asking again.

### Phones that block apps from unregistered developers

Since 2026-09-30, certified Android phones in Brazil, Indonesia, Singapore and
Thailand enforce Google's developer verification, and Google plans to extend it
to every country in 2027. A phone that enforces it holds back the normal install
of an app whose developer hasn't registered with Google, and CallShield ships
from GitHub without that registration. There are two ways around it.

1. **The advanced flow.** Turn on Developer options (tap **Build number** seven
   times in **Settings → About phone**), then open **Developer options**, which
   many phones keep under **Settings → System**. Turn on **Allow apps from
   unverified developers** and follow the prompts. Android makes you wait one
   day before the switch takes effect. The APK can then be installed from your
   browser or file manager.
2. **ADB.** An install over USB is exempt:

   ```bash
   adb install CallShield-vX.Y.Z.apk
   ```

It isn't confirmed yet whether a phone in those countries refuses a downloaded
APK outright or warns first. If you're there and run into either, an issue with
your phone model and Android version would help pin it down.

## Building

```bash
./gradlew verifyReleaseMetadata verifyReproducibleBuildInputs verifyReleaseSbom verifyReleaseApkReproducibleMetadata
```

`verifyReleaseMetadata` invokes `scripts/verify_release_drift.py`, which prints
the synchronized app and changelog versions, locked dependency summary,
known-advisory dispositions, and source-snapshot provenance. Run the report
directly with `python scripts/verify_release_drift.py` when reviewing metadata
without building an APK.

Requires JDK 17 or 21. AGP 9 won't run on anything older and nothing newer is tested, so point
JAVA_HOME at 17 or 21. With release signing properties configured, the signed APK is
at `app/build/outputs/apk/release/app-release.apk`. Without them, the local
verification build emits `app-release-unsigned.apk`.
Generate the release hash sidecar with:

```powershell
.\scripts\write-release-sha256.ps1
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

`verifyReleaseSbom` also writes `<release-apk-stem>.cdx.json`,
`<release-apk-stem>.provenance.json`, and `<release-apk-stem>.sha256` beside the
APK. The SBOM contains the exact `releaseRuntimeClasspath` coordinates from
`app/gradle.lockfile`, and the verifier fails if the APK, lockfile, SBOM, or
provenance record drift. CallShield releases are built locally, so the signed APK remains
governed by the maintainer release key and its SHA-256 sidecar. The local JSON
provenance is evidence, not a replacement for that signature.

See `docs/reproducible-builds.md` for the dependency-lock and hash-comparison
runbook.

CallShield ships from GitHub Releases only. There's no Google Play or F-Droid
listing and none is planned. Obtainium can follow the releases for you.

**Signing:** Create `local.properties` in the project root with your keystore credentials:
```properties
RELEASE_STORE_FILE=path/to/keystore.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

## Testing

```bash
./gradlew testDebugUnitTest   # 2665 tests
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.sysadmindoc.callshield.platform.TargetSdkBehaviorSmokeTest
./gradlew verifyPipelineTests # Cloudflare Worker (node) + data-pipeline and translation checks (python)
```

The suite is **2665 total JVM unit tests**, run with Robolectric wherever a screen, a service or the database is involved.

Two GitHub workflows run without building the app. **Validation** runs the Worker and
pipeline suites on every push except report-only ones (`run-pipeline-tests.ps1 -CorrectnessOnly`),
and the runner fails if any suite changes a file under `data/`. **Pipeline
liveness** runs weekly: it fails when community reports sit unconsumed for over a week
or a daily or weekly upstream source misses its `stale_after_days`, and it keeps one issue
labelled `pipeline-stalled` open until the next passing run. A source that only imports with
an opt-in flag, such as `--include-saracroche`, is held to its limit once it has been imported.

Run tests, lint, release metadata checks, and artifact builds locally before publishing.

## Translations

CallShield ships in English, Simplified Chinese, Brazilian Portuguese, Spanish and Turkish. A string that isn't translated yet falls back to English. The Portuguese and Spanish text hasn't had a native speaker's review, so corrections are welcome. Pick a language under Settings, or in Android's per-app language screen. To use a language CallShield doesn't ship, export the template from Settings > Appearance > Language file, fill it in and import it. The app switches to it right away, with no new build.
More translations are welcome. See
[docs/TRANSLATING.md](docs/TRANSLATING.md) for the resource layout, the priority
order for partial translations, and `scripts/check_translations.py`, which
verifies format specifiers and plural coverage before a PR lands. Claim a
language in [issue #7](https://github.com/SysAdminDoc/CallShield/issues/7).

## Tech Stack

| Component | Technology |
|-----------|-----------|
| Language | Kotlin 2.4.21 |
| UI | Jetpack Compose BOM 2026.09.00 + Material 3, Material 3 adaptive 1.3.0 |
| Theme | System, Light, Graphite, and true-black AMOLED |
| Database | Room 2.8.5 (SQLite), 10 entities |
| Networking | OkHttp 5.5.1 + certificate pinning |
| JSON | Moshi 1.15.2 |
| ML | Pure Kotlin gradient-boosted tree (20 features) |
| Settings | DataStore Preferences 1.3.0 |
| Background | WorkManager 2.12.0 |
| Community API | Cloudflare Workers |
| URL Safety | Local spam-domain data, with optional PhishTank and OpenPhish |
| Verification | Local Gradle, lint, and release-artifact checks |
| Tests | 2665 JVM unit tests (JUnit) |
| Strings | 2058 string resources and 85 plural groups (translation-ready) |
| Accessibility | 100+ content descriptions, 48dp touch targets |
| Min SDK | 29 (Android 10) |
| Target SDK | 36 |

## License

MIT

The IMC 2025 smishing sample and the Mendeley SMS phishing set in `app/src/test/resources/sms-corpus/` are CC BY 4.0, credited in `IMC25-NOTICE.txt` and `MENDELEY-NOTICE.txt` there.

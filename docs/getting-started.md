# Getting Started with CallShield

## Install

Download `CallShield-vX.Y.Z.apk` from the Assets of the [latest GitHub release](https://github.com/SysAdminDoc/CallShield/releases/latest) and install it. The Source code (zip) and (tar.gz) files listed beside it are the code, not the app, and can't be installed. Android will ask to allow installs from this source if you haven't already.

A few things in this guide are ahead of that APK. They come with the next release and aren't in the v1.16.0 download yet: PhoneBlock lookup, Meeting mode during calendar events, blocking calls from other countries, Italy's 0844, Chile's 809 and Peru's 500 under Regulatory prefixes, keyword list files, sharing a text to Lookup, saving a backup straight to the phone, and emergency contacts on the lock screen. The [changelog](../CHANGELOG.md) has the full list under Unreleased.

### Upgrading from before v1.7.37

Every release from v1.7.37 on is signed with a new key, because the password for the old one was lost. Android refuses to replace an app with a build signed by a different key, so an install over an older release can fail with a signature mismatch. Uninstalling erases your rules and logs, so export them first:

1. Open CallShield, go to **Settings > Advanced > Backup & restore** and create a portable backup. Save it somewhere outside the app, and set a passphrase if the backup includes logs.
2. Uninstall CallShield.
3. Install the new APK and restore from that file.

A fresh install is unaffected, and upgrades between v1.7.37 and later releases work normally.

Still on v1.7.37 or v1.7.38? Those builds can't download protection data anymore, because the server certificates they trust were replaced in August 2026. Install the latest release over them. It's signed with the same key, so your settings stay.

### Permissions look granted but nothing works

Two different Android blocks cause this, and from the outside they look the same.

#### Restricted settings

On Android 13 and later a sideloaded app is put behind **restricted settings**. The system holds back SMS permissions and notification access from an app that was installed from a downloaded file, and the permission dialog either never appears or appears and changes nothing. GrapheneOS and CalyxOS apply this the same way stock Android does, and it's the most likely reason CallShield sees no messages after a clean sideload.

To lift it:

1. Long-press the CallShield icon and open **App info** (or Settings > Apps > CallShield).
2. Tap the **⋮** menu in the top right and choose **Allow restricted settings**.
3. Confirm with your device PIN or biometric.
4. Reopen CallShield and grant the permissions again. Onboarding rechecks each one and moves on by itself once they take.

Setup points you here too. If a permission you went to grant comes back still off, setup shows this hint with a button that opens App info. An app store or installer app that installs CallShield itself skips restricted settings, though the next block can still apply.

#### An installer that holds back SMS and call logs

Since Android 10, SMS and call log access only work when whatever installed the app allowed them at install time. The phone's own package installer (what your Files app or browser hands an APK to) does, and so does adb. Some app stores and installer apps don't. Android then never asks about SMS or call logs, and their switches in App info flip straight back to **Deny**. Allow restricted settings doesn't help with this one.

To fix it, download the APK from the [latest release](https://github.com/SysAdminDoc/CallShield/releases/latest), open it in your Files app and install it over the copy you have. It installs as an update, so your settings and history stay. On Android 13 and later you may then need the restricted settings steps above. When SMS and call logs don't take, setup names the app that installed CallShield and links the release.

If neither block fits, the permission was just denied. Grant it from **App info > Permissions**. After you deny a permission twice Android stops showing the prompt, so onboarding sends you to App info instead of asking again.

### Phones that block apps from unregistered developers

Since September 30, 2026, certified Android phones in Brazil, Indonesia, Singapore and Thailand enforce Google's developer verification, and Google plans to extend it to every country in 2027. A phone that enforces it holds back the normal install of an app whose developer hasn't registered with Google, and CallShield ships from GitHub without that registration. There are two ways around it.

1. **The advanced flow.** Turn on Developer options (tap **Build number** seven times in **Settings > About phone**), then open **Developer options**, which many phones keep under **Settings > System**. Turn on **Allow apps from unverified developers** and follow the prompts. Android makes you wait one day before the switch takes effect. The APK can then be installed from your browser or file manager.
2. **ADB.** An install over USB is exempt:

   ```bash
   adb install CallShield-vX.Y.Z.apk
   ```

It isn't confirmed yet whether a phone in those countries refuses a downloaded APK outright or warns first. If you're there and run into either, an issue with your phone model and Android version would help pin it down.

### Phones supervised with Family Link

On a child's phone managed with Google Family Link, a parent's change can take CallShield's caller ID and spam role away. People using another open-source call blocker report the role reset when a parent changed the daily screen time, when Family Link switched to a bedtime or school-time schedule, and when an app was installed or updated ([Saracroche #49](https://codeberg.org/cbouvat/saracroche-android/issues/49)).

What has worked for them: in Family Link, the parent allows CallShield, gives it unlimited time and allows changing default apps. Then set CallShield as the caller ID and spam app on the child's phone.

CallShield checks every 6 hours and posts "Call screening is off" when the role is gone. The same change can turn CallShield's notifications off too, so open CallShield now and then: Home shows when calls aren't being screened.

## First run

The setup wizard walks through five Android permissions, one screen each. The first two are required. The other three can be skipped and turned on later from Settings.

1. **Phone & messages.** Access to calls, contacts and messages, so screening and the spam checks can read the caller's number and screen texts.
2. **Call screening.** Makes CallShield the call-screening app, so Android asks it about unknown calls before they ring.
3. **Protection alerts** (optional). Notifications for blocked calls, flagged texts, the daily digest and protection health.
4. **Caller ID overlay** (optional). Shows the caller's details and risk over the incoming-call screen.
5. **Notification access** (optional). Lets CallShield read message notifications from Google Messages, Samsung Messages and other apps, so it can flag RCS spam.

Setup then checks that the required access really was granted and asks how strict to be: **Recommended**, **Strict** or **Contacts only**. You can change the level any time on Home or in Settings. After setup, Home runs the first database sync, and once it finishes CallShield is protecting you.

## Setting up a parent's phone

Sit down with the phone for about fifteen minutes. Each step uses a setting that's explained further down.

1. Save the family, the doctors and the pharmacy as contacts first. Contacts get past the spam checks by default.
2. Install CallShield and go through setup. Allow **Protection alerts** and **Caller ID overlay** too, and pick **Recommended**. Contacts only turns away a clinic that calls from a new line.
3. Add the numbers that have to get through under **Rules > Trusted**. Clinics often call from a whole block of lines, so when CallShield offers **Let its whole block of lines through too**, pick the block.
4. In **Settings > Basic**, under **Senior care**, turn on **Make calls hard to miss**. Then choose what helps: a ringer that stays loud enough, the caller's name spoken out loud, or reminders about missed calls.
5. Turn on **Hide block buttons** in the same place, so a doctor isn't blocked by a stray tap.
6. Under **Caregiver**, set a **Trusted person** (you, for example). Turn on **Call time limit** if long calls with strangers are the worry.
7. Turn on **Emergency contacts on the lock screen** and pick one or two people. A tap there calls them with no PIN.
8. Set a **Settings PIN**, so nobody can talk your parent into lowering the protection.
9. Under **Settings > Advanced > Backup & restore**, tap **Save to this phone**, then keep a copy of that file on your own phone. What you set in CallShield comes back from it if the phone is replaced. The PIN, the permissions and any sounds of your own have to be set again.
10. Open **More > Protection test** and tap **Run all tests**. Fix anything it lists, and then call the phone from yours to hear it ring.

Look at **Activity** now and then. If someone real was blocked, open the call and tap **Not spam**.

## Recommended starting profile

The defaults work well for most people. Out of the box you get:

- **Database matching** against 51,000+ reported spam numbers
- **Heuristics** such as neighbor spoofing, STIR/SHAKEN, wangiri and premium-rate detection
- **An on-device ML scorer**, a gradient-boosted tree trained on the spam database
- **SMS content analysis** in English, Spanish, Portuguese, Italian, Turkish and Russian
- **Trending feeds**, checked every 30 minutes
- **Community reporting**, so your reports help everyone else

A few things are off by default and worth a look:

| Setting | What it does | Turn it on if |
|---------|-------------|---------------|
| Notification access (setup, or Settings > Access status) | Screens spam notifications from messaging apps | You use Google or Samsung Messages |
| Caller ID overlay (setup, or Settings > Access status) | Shows the caller's risk over the incoming-call screen | You want the verdict before answering |
| Block unknown numbers | Blocks calls with no caller ID | You rarely get genuine private-number calls |
| Contacts-only mode | Only contacts and trusted callers ring | You want strict protection during a spam wave |
| Check links with PhishTank and OpenPhish | Checks links in texts against phishing lists | You want phishing link detection |

In the UK, from 15 July 2027 networks withhold the number of unverified calls that look like they come from UK mobiles abroad (Ofcom's rules on scam calls from abroad). A contact calling from a trip can then arrive as a hidden call, which Block unknown numbers and the Personal, Sleep, Max and Contacts-only profiles block, and a hidden number can't be matched to a contact. With a UK SIM the switch says so. When you expect a call like that, turn on Expecting a Call.

## Caller ID overlay

With the Overlay permission granted, a caller ID card appears as the phone rings. It shows the number, where it's from and CallShield's own verdict. For a call that looks suspicious on the phone (heuristic score 30 to 59), the default-off **Live caller enrichment** setting also asks SkipCalls about the number, and PhoneBlock as well when **PhoneBlock lookup** is on. PhoneBlock gets the number with its country code, worked out from the phone's region, and is skipped when that can't be told. Clean calls never trigger either.

- The card appears at once with the local verdict, which names its reason (for example "50% risk: High-risk VoIP range"), and updates when SkipCalls answers. A scam, robocall, telemarketer or fraud category flags the call. An answer without one of those categories reads "Reported, no category" and leaves CallShield's own warning in place. SkipCalls gives no report count.
- If SkipCalls can't answer, the card keeps CallShield's own warning and says no source returned a definitive result. With enrichment off it says the verdict came from on-device checks.
- The score is color-coded: green at 0, yellow above 0, orange from 40 and red from 70.
- **Play SIT tone** plays the ITU-T E.180 three-tone sequence, which makes many autodialers mark your number as out of service.
- TalkBack reads the header and the verdict as they change. Text is at least 14sp, every button is a 48dp target, and Search looks the number up in the phone's language.

## Detection ladder

All detection layers implement a shared `IChecker` interface and run in priority order through `CheckerPipeline.run`. The first layer with a verdict wins, and each layer is tested on its own. Priorities are stable numbers, and the ladder below is the live order.

| Priority | Layer | Verdict | How it works |
|---------:|-------|---------|-------------|
| 11000 | **Emergency Number Floor** | Allow | Recognized emergency and public-safety numbers always ring, ahead of every rule (calls only) |
| 10900 | **One-Time Code Floor** | Allow | Short texts carrying a verification code are never flagged, so sign-ins keep working (texts only) |
| 10000 | **Manual Whitelist** | Allow | Numbers you marked as always allowed, emergency contacts included, and the number block an entry covers when you chose one |
|  9000 | **Contact Whitelist** | Allow | Numbers in your phone's contacts always pass through |
|  8800 | **Contacts-Only Mode** | Block | Calls outside your contacts and trusted numbers are blocked |
|  8500 | **STIR/SHAKEN Failed** | Block | Carrier-authenticated caller ID failure gets blocked before heuristic layers |
|  7000 | **User Blocklist** | Block | Your own exact blocks, permanent or temporary |
|  6900 | **System Block List** | Block | Read-only bridge to Android's `BlockedNumberContract`, so blocks made in the stock Phone or Messages app count |
|  5500 | **Wildcard / Regex** | Block | Custom patterns like `+1832555*` or full regex, with an optional schedule and end date |
|  5400 | **Range Patterns** | Block | Length-locked `#` patterns like `+33162######`, with a schedule and a coverage safety rail |
|  5370 | **Emergency Callback** | Allow | For 4 hours after this phone calls an emergency number, unknown callers ring. Contacts-only mode, Block unknown numbers and a failed caller ID check step aside, and nothing downloaded blocks the call. Your own blocks, wildcard and range rules still win |
|  5360 | **Expecting a Call** | Allow | Opt-in window (1 hour, 3 hours or until midnight) from Home or a Quick Settings tile. Unknown and hidden callers ring, and contacts-only mode and meeting mode step aside. Your own blocks, wildcard and range rules and a failed caller ID check still win |
|  5350 | **Temporary Allow** | Allow | One-off false-positive recovery from the Blocked Log. Beats all downloaded data, never your own rules |
|  5320 | **Prefix Rules** | Block | Downloaded wangiri country codes, US premium rate (+1900), international premium |
|  5310 | **Regulatory Prefix** | Block | Blocks ranges regulators set aside for sales calls, each with its own switch in Settings > Telemarketing ranges. Spain 400 (from October 17, 2026) and India 140 (TRAI) are opt-in. Brazil 0303 (ANATEL), Chile 809 (Subtel), Peru 500 (MTC) and Italy 0844 (AGCOM) start on with a SIM from that country. Matches the number with its country code, and without it on a phone from that country |
|  5300 | **STIR/SHAKEN Authenticated** | Allow | Carrier-authenticated caller ID allows through heuristic and ML suspicion, and through a database match only when that row's newest evidence, community reports included, is over a year old and the number isn't trending right now. Explicit blocks still win first. Starts off on a Brazilian SIM, where the companies required to authenticate are the ones placing over 500,000 calls a month |
|  5200 | **Spam Database** | Block | The imported spam database plus the trending-numbers feed |
|  5150 | **Database Prefix Expansion** | Block | Blocks last-two-digit siblings of confirmed database entries once enough of them are listed (one by default, up to ten in Settings) |
|  5000 | **Recently Dialed** | Allow | Numbers you called in the last 24 hours. They're probably calling back |
|  4950 | **Answered Caller** | Allow | Numbers answered repeatedly inside the configured lookback window |
|  4900 | **Repeated Urgent** | Allow | The same number calling twice in 5 minutes rings through |
|  4700 | **Push-Alert Bridge** | Allow | A notification from a ride or delivery app (Uber, DoorDash, Amazon and others) about a driver or a package, or one that gives the caller's number, lets the call through for 10 minutes |
|  4500 | *Campaign Recorder* | None | Side effect only. It records the call for the burst detection below |
|  4310 | **International Calls** | Block | Opt-in. Blocks calls from any country but your own, which it takes from the SIM or the mobile network, unless you allow that country. With no SIM or network it blocks nothing |
|  4300 | **Region Rules** | Block | Opt-in offline blocking outside the US/Canadian regions and country calling codes you allow |
|  4000 | **Quiet Hours** | Block | Block all non-contact calls during configurable hours (calls only) |
|  3500 | **Frequency Auto-Block** | Block | With call log access, numbers with 3+ incoming calls that rang in 7 days get auto-blocked. Screened blocks and silences don't count |
|  3000 | **Heuristic Engine** | Block | North American VoIP ranges, neighbor spoofing, toll-free and rapid-fire checks. International risk checks also run |
|  2500 | **Campaign Burst** | Block | NPA-NXX prefix clustering detects coordinated spam waves |
|  2000 | **ML Spam Scorer** | Block | 20-feature on-device gradient-boosted tree model |
|  1500 | **Meeting Mode** | Silence | Opt-in. While a meeting app you pick shows a call in progress, or a busy calendar event is running if you turned that on, calls from outside your contacts go quietly to voicemail |
|  1400 | **Regulatory Allow** | Allow | Series that TRAI doesn't let call apps block on their own, so every automatic layer above skips them. India 140 on an Indian SIM, 1600 (banks, insurers and government offices) and 1601 (utilities, logistics and courier companies). The last two are on by default with an Indian SIM, and you can turn each one off. Your own rules, quiet hours, contacts-only mode and meeting mode still apply |

One check runs before the ladder for calls. A number you marked as never calling you (a bank's published line, say) is blocked right away, ahead of your contacts and your allow list, because a call showing it has to be spoofed. Emergency numbers can't be marked.

### Text layers

SMS-specific layers run after the shared chain, in their own priority order: **SMS Keyword Rules** (5400, with schedules), **Carrier Scam Label** (4750, a sender your carrier renamed to its scam label, such as Singapore's Likely-SCAM), **SMS Context Trust** (4700, trusted-sender allow), **SMS Burst Protection** (4650) and **SMS Content Analysis** (1900, with 30+ regex patterns, URL shorteners, suspicious TLDs and the spam-domain list).

Both SMS rule layers read the text after fullwidth letters, invisible characters and Cyrillic or Greek letters posing as Latin are undone, and a link or brand name hiding such characters counts against the message. A stranger's first text that fishes for a reply without a link counts too: "Hi mum, this is my new number", "Is this Sarah?", "sorry, wrong number". It has to come from a phone number you've never texted or heard from, and on its own it only blocks in aggressive mode, because a real kid with a new phone writes the same words.

### A flagged text still reaches your inbox

Calls are different from messages here, and the table above is about verdicts, not delivery. CallShield screens calls through Android's `CallScreeningService`, which can actually reject a call. For messages it listens on `SMS_RECEIVED_ACTION`, and since Android 4.4 that broadcast can't be aborted by anyone. Only the default SMS app receives `SMS_DELIVER_ACTION` and controls what lands in the inbox, and becoming the default SMS app would mean replacing your whole messaging app. So an SMS or RCS verdict logs the message, notifies you and feeds the statistics. It doesn't delete the message or stop it arriving.

### More layers

- **Live caller enrichment.** Suspicious calls (heuristic score 30 to 59) can use an explicit, default-off option that checks SkipCalls. Clean calls never trigger it. **PhoneBlock lookup**, also off by default, adds PhoneBlock's community reports to this check and to Check sources, with no account. [Caller ID overlay](#caller-id-overlay) has the details.
- **Region and caller-name rules.** Opt-in offline blocking outside the US states, Canadian provinces, area codes (`+1809`) and country calling codes (`+39`) you allow. Explicit number, system, prefix and wildcard blocks, and all allow layers, keep priority. Area codes absent from the pinned NANP table pass through this regional rule.
- **Blocked caller names.** In the same sheet, list names to block, with `*` for any text and `?` for one character, such as `SCAM LIKELY*`. Android doesn't give a call blocker the caller's name, only the phone app's ringing notification shows it, so CallShield reads the name there and hangs up. You may hear a short ring first. It needs notification access and the Phone and Call logs permissions. Contacts and every allow rule still win, and it won't hang up while you're on another call.
- **Message notification screening.** Once Notification Access is on, Google Messages and Samsung Messages are screened by default. AOSP Messages, SMS Organizer, Signal, WhatsApp, WhatsApp Business, Gmail, Outlook and Thunderbird can each be turned on. A match in a private messenger or an email app shows a separate warning and leaves the original notification alone.
- **URL safety.** Local spam-domain checks stay on the phone. Optional link checks use PhishTank and OpenPhish's feed, which is fetched at most every 12 hours. PhishTank receives only the site's base domain, and never sees links from chat or email apps, which are matched on the phone only.
- **Codes during unknown calls.** When a one-time code arrives during a call from someone who isn't in your contacts, or in the 10 minutes after it, CallShield warns you not to read it out. Bank imposters ask for exactly that code. It warns once per call and never for a contact or a number you've allowed. Silenced calls and calls that rang without a check count too, because you can still pick them up. A call nobody answered stops counting when it stops ringing. A text more than 10 minutes old when it reaches CallShield doesn't count. Android 17 and later hold texts in the standard code formats back from other apps for up to three hours, so there the warning can miss a code unless notification access is on. With it, CallShield sees the code in your texting app's notification. Home and the setup review say so when it's off.
- **Hide codes during calls.** Opt-in. While a call from someone who isn't in your contacts or trusted numbers rings or is under way, or any call in WhatsApp, Signal, Telegram or another calling app meeting mode knows, a notification with a one-time code is taken off the screen. CallShield can't tell who's on a call in those apps, so all of them count. If the code also shows in a summary of several chats, the other chats in that summary are hidden too. The banner can show for a moment before it's gone. A notice says a code is hidden, and Show it now brings it back and leaves codes alone for the rest of that call. After you hang up it comes back by itself, within seconds on Android 11 and later and within half a minute on Android 10, where a hidden code also pops up again every half minute during the call. It covers the message apps you've turned on under Message notification filtering, whether or not that filtering is on. The message itself stays in its app, and CallShield never keeps the text. This notice takes the place of the warning above.
- **Emergency alert status.** Opt-in, for people in Russia. Home and a silent notification show whether a drone, missile or air raid alert is on, from the texts that RSCHS, MCHS and 112 send. An octagon means take cover, a triangle means drone danger, a question mark means it may still be on because no text clearly called it off within 6 hours, and an envelope means a cancel text came. Two dangers are tracked apart, so the end of a missile alert doesn't hide a drone alert. A text from a phone number never changes it. The newest text is quoted, so you can see which place it names. CallShield only knows what the texts said, and they can be late or missing. The alert texts are kept on the phone for a day and never sent anywhere.
- **Remote-control apps during unknown calls.** Fake support and bank callers talk people into installing an app that lets them see and control the phone, such as AnyDesk, TeamViewer, RustDesk or Supremo. When one is installed during a call from someone who isn't in your contacts, or in the 10 minutes after it, CallShield tells you to hang up and remove it, and a tap opens the page with Uninstall. It warns once per app for each call, and never for a contact, a number you've allowed, or an app you already had. It's on by default with a switch under Safety, and shows as a notification, so notifications have to be allowed.
- **Private screens stay out of screen sharing.** While a screen shows the Settings PIN, a private name you gave a trusted number or the question you ask them, it comes out blank in screenshots, recordings and screen sharing, so a caller watching your screen can't read it. The caller ID popup does the same when it shows a name or a question. Every other screen can still be captured. On Android 11 and older, the phone's own keyboard can still show in a recording, so a caller may see which PIN keys you press.
- **Protection stays on during unknown calls.** Turning off call screening, text screening or SMS content analysis, or loosening a contact group limit, while someone who isn't in your contacts is on the line (or in the 10 minutes after) waits until those 10 minutes are up. Scam callers talk people into exactly that. A toast says when it takes effect. Until then the switch shows the change, and turning it back on cancels it. The Off profile and the Quick Settings tile wait the same way. With no such call around, changes apply right away.
- **Taps through another app's window don't lower protection.** An app that draws over others can show one thing and pass your tap to the button under it. On Home's protection levels and switches and on the Settings PIN, a tap with another app's window right over it does nothing and tells you why. When the window is somewhere else on the screen, the first tap warns you and a second one within 10 seconds goes through.
- **Turning protection off from the lock screen needs an unlock.** On a locked phone, the CallShield Quick Settings tile asks you to unlock before it turns protection off, with or without a Settings PIN. Turning protection on works from the lock screen.
- **STIR/SHAKEN.** Blocks calls failing carrier caller ID verification (Android 11 and later). A contact's call that fails it still rings, because relatives on old phone lines fail it too, with a notice that it may not be them.
- **Outgoing call check.** Opt-in, through Android's call redirection role. A call you start to a number on your blocklist, in the spam database, on a premium-rate line (900 and 976 in the US and Canada, 760, 761, 762, 601, 607, 608, 646 and 648 in Portugal, 0900 in Brazil) or on a callback-scam country code is held, and a notification tells you why and offers Call anyway. So is a number that showed up in a text CallShield flagged as spam in the last 30 days. The notification names the day that text came in, since "call us back" scams pair a fake text with the number to call. Marking the sender Not spam lets those numbers ring again. A number CallShield blocked a call or text from in the last 30 days is held too, whatever blocked it, with the day and the reason, so a missed scam call isn't called back from the call log; quiet hours and Meeting mode don't count, since they say nothing about the caller. A code that turns call forwarding on with a number in it, such as `*21*` followed by a number, is held when you dial it during a call from a number you don't know or in the 10 minutes after one: scammers read these out so your calls, and the codes banks send by voice call, go to their phone. Any other time the code goes through. Senior care offers the same switch. Trusted numbers ring through, and so do contacts you haven't blocked yourself. A slow check never delays the call. If you wouldn't see the notification, in car mode or under Do Not Disturb for example, the call goes through.
- **Answer and hang up.** Opt-in. A call CallShield would reject is answered without video and hung up after a delay you set (1 to 10 seconds), so spam can't leave a voicemail. Your microphone stays muted while it's connected, and a second spam call that comes in during that delay gets the same treatment right after. Silent voicemail mode, auto-mute and a meeting-mode silence still go to voicemail, and the short answered call never counts toward trusting the caller. Contributed by tikkamasalla.
- **How rejected calls show up.** In Settings under When a call is blocked, pick Rejected (the default), Missed or Quiet. Quiet turns off the phone's missed-call alert for calls CallShield rejects, and the call still shows in your call log and the blocked log. Missed logs the call as missed instead of rejected on Android versions that support it (API 37.2) and stays rejected on older ones. Silent voicemail mode ignores it, since those calls still ring through.
- **After-call feedback.** A "Was this spam?" notification after suspicious calls, plus an optional Android 11+ post-call screen with block, report, call back and save contact.

### SMS keywords

A keyword on the Rules tab, under **Keywords**, flags every text that has it in it. Upper and lower case count the same unless you turn on **Case-sensitive**. Turn on **Ignore accents** and accents stop counting too: `alfândega` also catches `alfandega`, and `operacao` also catches `operação`. It's off for the keywords you had before.

Ignore accents covers Latin, Greek and Cyrillic letters, along with ones like `ı`, `ł`, `đ` and `ø`. `ß` reads as `ss`, `æ` as `ae` and `œ` as `oe`. Korean, Japanese, Hindi, Arabic, Hebrew and Thai are matched as written. Leave it off for a short word that means something else with an accent, or `ano` will catch `año`.

#### Import and export

**Import** on the Keywords tab adds a whole list at once from a `.txt`, `.csv` or `.json` file. A keyword you already have stays exactly as it is, and a message says how many were added, how many you already had and how many rows were skipped. **Undo** takes out only what that import added. **Export** writes your list as any of the three, so you can back it up, edit it on a computer or share it.

Plain text has one keyword per line. Blank lines and lines starting with `#` are skipped. For a keyword that starts with `#` itself, write `\#`.

```text
# Parcel scams, Portugal
alfândega
taxa de entrega
```

CSV can carry the rest too. The header is optional, and the columns are read in this order without one. Semicolons work as well as commas, and `yes`, `1` or `sim` as well as `true`.

```csv
keyword,description,case_sensitive,ignore_accents
alfândega,Fake customs fee,false,true
MB WAY,Payment scam,true,false
```

JSON uses the same names. A plain array of keywords, `["alfândega", "taxa de entrega"]`, works too.

```json
{
  "format": "callshield-keywords",
  "version": 1,
  "entries": [
    { "keyword": "alfândega", "description": "Fake customs fee", "case_sensitive": false, "ignore_accents": true }
  ]
}
```

When a file doesn't say whether to ignore accents, CallShield turns it on for a keyword written with accents and leaves it off for one without, or for one of three letters or fewer, so `año` doesn't flag every `verano`. A keyword of a single character is skipped, since it would flag almost every text, and so is one over 200 characters. One file can hold up to 5,000 keywords. Save it as UTF-8 if you can. A file Excel saved in the Western European encoding is read as well.

Whether a rule is switched on and its schedule aren't in these files. A [backup](#backup--restore) carries those.

### Rule schedules

Any wildcard, range or SMS keyword rule can be limited to certain days of the week and an hour window. The hour picker supports a window that runs past midnight. `daysMask = 0` means no limit, so rules created before v1.6 behave exactly as they did.

In the next release, a wildcard or range rule can also end on its own. Pick 1, 7 or 30 days when you add it, and the list shows when it ends. A rule that has ended blocks nothing but stays in the list. Turn its switch back on and it asks how long to run this time. Backups keep the end date, and a CallShield from before end dates skips these rules when it restores one.

## Settings reference

The search field at the top finds any setting by its name, description or card. Settings opens on **Basic**: Blocking, Safety, Caregiver, Notifications, Senior care and Appearance. **Advanced** holds what happens to a blocked call, quiet hours, detection, lists, exports and backup. Each section below matches a card in the app, with the DataStore key and default of every setting it holds. Rows without a key open a list, a dialog or an Android screen.

### Protection level

Recommended, Strict or Contacts only (`active_profile_name`, Recommended after setup). A level sets several switches at once. Change one yourself and the card says your settings are custom, with a button to restore the level.

### Access status

Shows whether Phone & messages, Call screening, the caller ID overlay, notifications and notification access are granted, with a Grant or Enable button for each one that isn't. Advanced always shows it. Basic shows it only while something required is missing. In the background CallShield checks every 6 hours: it posts a notice if Android stops sending it calls, and, while Meeting mode or Hide codes during calls is on, if its notification access was taken away. Each notice clears once the access is back.

### Blocking

| Setting | Key | Default |
|---------|-----|---------|
| Block spam calls | `block_calls_enabled` | on |
| Analyze spam SMS | `block_sms_enabled` | on |
| Block unknown numbers | `block_unknown_enabled` | off |

### Safety

| Setting | Key | Default |
|---------|-----|---------|
| Trust contacts | `contact_whitelist_enabled` | on |
| Allowed contact scope | `selected_contact_group_keys` | all contacts |
| Contacts-only mode | `contacts_only_mode_enabled` | off |
| Warn before known-risk outgoing calls | `outgoing_risk_warning_enabled` | off |
| Stop calls to flagged numbers | `outgoing_call_hold_enabled` | off (needs the call redirection role) |
| Hide codes during calls | `hide_codes_during_calls` | off (needs notification access and notifications, plus the Phone permission for phone calls) |
| Warn about remote-control apps during calls | `remote_control_app_warning_enabled` | on |
| Region & caller-name rules | `region_block_enabled`, `allowed_call_regions`, `cnap_block_patterns` | off, all empty (blocked names need notification access, Phone and Call logs) |
| Block international calls | `block_international_calls` | off (needs a SIM or a mobile network, and Contacts access) |
| Allow these countries | `international_allowed_countries` | none |
| Tell me when a call is on 2G | `two_g_call_notice` | off |
| Emergency alert status | `emergency_alert_status` | off (needs the SMS permission) |

Allowed regions take two-letter US state and Canadian province codes (`NY`, `ON`), `TF` for toll-free, and `+` with a calling code for a country (`+39`). A Caribbean country that shares +1 goes in by each of its area codes, so the Dominican Republic is `+1809`, `+1829` and `+1849`. A bare `+1` isn't accepted. The countries allowed past Block international calls go in the same way, except that `+1` alone means the US and Canada there. On a phone with two SIMs, both SIMs' countries are home.

### Caregiver

| Setting | Key | Default |
|---------|-----|---------|
| Call time limit | `call_time_limit_enabled`, `call_time_limit_scope` | off, numbers not in contacts |
| Hang up after | `call_time_limit_minutes` | 10 minutes (5 to 60) |
| No extending for unknown callers | `call_time_limit_strict_unknown` | off |
| Trusted person | `trusted_person_name`, `trusted_person_number` | none |
| Hang up calls nobody answers | `outgoing_ring_timeout_enabled`, `outgoing_ring_timeout_seconds` | off (needs call control, Android 12 and later) |
| Emergency contacts on the lock screen | `lock_screen_call_enabled`, `lock_screen_call_people` | off (needs Android's Phone permission) |
| Settings PIN | `settings_pin_hash` | none |

Thirty seconds before the limit a notice counts down and offers Extend 5 min, or a button that hangs up and opens the dialer with the trusted person's number. The limit never ends a call with an emergency number or an emergency contact, or one in the hours after an emergency call. A call this phone makes can also hang up on its own when nobody answers, and a notification then offers Call again, which opens the dialer with the number filled in. Ending a call needs Android's Answer phone calls permission. **Emergency contacts on the lock screen** keeps a notice there with a button for one or two people. A tap calls them right away, with no PIN or pattern, and works after a restart before the phone has been unlocked. Anyone holding the phone can tap it, so it's off until you turn it on. Android lets no app call 911 or another emergency number, so those can't be picked. The Emergency button on the lock screen calls them. Neither the call time limit nor the limit on calls nobody answers hangs up such a call. If only icons show on the lock screen, choose to show notification content there in Android's settings. A small service keeps the notice at the top there, so from Android 13 on, Android lists CallShield among the active apps while it's on and may tell you that it has run for a long time. Leave it running: Stop takes the button off the lock screen until CallShield starts again. The PIN is 4 to 8 digits and guards Settings and anything that lowers protection. After four wrong tries it locks for 30 seconds, doubling with each wrong try after that, up to an hour. It's stored salted and hashed and never goes into a backup.

### Notifications

| Setting | Key | Default |
|---------|-----|---------|
| Android post-call screen | `post_call_screen_enabled` | off |
| Notifications | Android's notification permission | asked during setup |

### Senior care

| Setting | Key | Default |
|---------|-----|---------|
| Make calls hard to miss | `senior_care_enabled` | off |
| Keep the ringer loud enough | `senior_ringer_floor`, `senior_ringer_floor_percent` | off, 60% |
| Ring louder if not answered | `senior_escalating_ring`, `senior_escalate_after_seconds` | off, after 10 seconds |
| Say who's calling | `senior_speak_caller` | off |
| Attention sound | `senior_attention_sound`, `senior_attention_sounds`, `senior_own_sounds` | off, with Twin bell picked |
| When to change the sound | `senior_attention_rotation`, `senior_attention_since_day` | same sound |
| CallShield's own sounds | `senior_sound_gain_db` | 10 dB over the ringtone |
| Sound shape | `senior_sound_shape` | as recorded |
| Strong vibration | `senior_strong_vibration` | off |
| Vibration pattern | `senior_vibration_pattern` | long pulses |
| Flash the light | `senior_flash_alerts` | off |
| Pulse the screen too | `senior_pulse_screen` | off (needs Display over other apps) |
| Remind about missed calls | `senior_missed_call_reminders`, `senior_reminder_minutes` | off, every 2 minutes |
| Vary the time between reminders | `senior_vary_reminders` | off |
| Say the reminder out loud | `senior_spoken_reminder` | off |
| Remind in a familiar voice | `senior_reminder_recording` | none (the reminder chimes) |
| Show missed calls on a large card | `senior_reminder_card` | off (needs Display over other apps) |
| Opening Recent calls ends reminders | `senior_recents_end_reminders` | off |
| Softer at night | `senior_softer_at_night`, `senior_night_start_minutes`, `senior_night_end_minutes` | off, 10:00 PM to 7:00 AM |
| Ring no louder than | `senior_night_cap_percent` | 40% |
| Trusted callers ring as usual | `senior_night_trusted_exempt` | on |
| Speaker on answer | `senior_speaker_on_answer` | off (Android 12 and later need a one-time command from a computer) |
| Keep the call volume up | `senior_call_volume_floor`, `senior_call_volume_percent` | off, 70% |
| Hide block buttons | `senior_hide_block_buttons` | off |

The rows for Do Not Disturb access, Call logs and contacts, Alarms and reminders and Android flash notifications open the matching Android screen. Calls in some messengers count when notification access is on (the table below). Do Not Disturb is never turned off. Your own sound files and the reminder's recording stay on the phone and out of backups. A recording plays in place of the chime and the spoken words for up to 9 seconds, and stops for a call or when the phone is unlocked. A missed call's reminders end when its notice is tapped or swiped away, when the phone is unlocked, and when you call the person back or pick up their next call, from any number that contact has. The large card's **Call back** calls right away if you allow Android's Phone permission next to the switch; without it, the phone app opens with the number typed in. Turning Senior care off puts the ring and notification volume back, unless you've changed them since.

Which messengers each feature covers:

| App | Louder ring, spoken name, softer nights, and reminders that wait for the call to end | Call-back buttons |
|---|---|---|
| WhatsApp | yes | yes |
| WhatsApp Business | yes | no |
| Telegram | yes | yes |
| Signal | yes | no |
| MAX | no | yes |

The Telegram you download from telegram.org counts too.

Missed-call reminders and the call time limit are for calls through your carrier only. Calls in Facebook Messenger and other apps ring as they always did.

On Android 17, an app with no screen open may set a volume or play a sound only while it shows a notice. While Senior care holds a ring, a spoken name, a reminder or the call volume, and while the caller ID popup plays its tone, a silent **Call sounds** notice shows and goes away when the sound ends. Android lets CallShield start it while it checks a call, from a reminder's alarm and while the popup shows. If the ring stays quiet on Android 17, set CallShield's battery use to Unrestricted in Android's app settings, which lets the notice start at other moments too.

**Ring time and voicemail** is there whether Senior care is on or off. Your carrier decides how long a call rings before voicemail or its assistant picks up, and these buttons open your phone app with the carrier's code typed in. Nothing changes until you press call.

| Button | Code | What it does |
|--------|------|--------------|
| See where missed calls go | `*#61#` | Asks the carrier. Changes nothing |
| Ring for 30 seconds | `**61*<voicemail number>*11*30#` | The longest ring the standard allows. Shows on a phone with one SIM whose voicemail number is known |
| Stop voicemail and assistants | `#004#` | Turns off the forwards for no answer, busy and out of reach |
| Turn them back on | `*004#` | Brings the same forwards back |

Some carriers don't accept these codes and keep the setting in their own app.

### Appearance

| Setting | Key | Default |
|---------|-----|---------|
| Theme | `app_theme` | AMOLED black |
| Language | Android's per-app language | System default |
| Language file | an imported JSON or zip translation | none |
| Messenger call buttons | `messenger_call_buttons_off`, `messenger_call_defaults` | on for each installed app |

### When a call is blocked

| Setting | Key | Default |
|---------|-----|---------|
| Silent voicemail mode | `silent_voicemail_mode` | off |
| Auto-mute low-confidence blocks | `automute_low_confidence_enabled` | off |
| Answer & hang up blocked calls | `answer_hang_up_mode` | off |
| Hang up after (seconds) | `hang_up_delay_seconds` | 1 |
| Call handling by category | `category_call_actions` | every category follows the global setting |

### Quiet hours

| Setting | Key | Default |
|---------|-----|---------|
| Block unknowns during quiet hours | `time_block_enabled` | off |
| Start | `time_block_start_hour` | 22 |
| End | `time_block_end_hour` | 7 |

### Telemarketing ranges

| Setting | Key | Default |
|---------|-----|---------|
| Block Spain 400 telemarketing | `reg_spain_400_enabled` | off |
| Block India 140 promotional | `reg_india_140_enabled` | off |
| Block Brazil 0303 telemarketing | `reg_brazil_0303_enabled` | on with a Brazilian SIM, otherwise off |
| Block Chile 809 telemarketing | `reg_chile_809_enabled` | on with a Chilean SIM, otherwise off |
| Block Peru 500 telemarketing | `reg_peru_500_enabled` | on with a Peruvian SIM, otherwise off |
| Block Italy 0844 telemarketing | `reg_italy_0844_enabled` | on with an Italian SIM, otherwise off |
| Block Italy 0843 surveys | `reg_italy_0843_enabled` | off |
| Protect India 1600 series | `reg_india_1600_allow_enabled` | on with an Indian SIM, otherwise off |
| Protect India 1601 series | `reg_india_1601_allow_enabled` | on with an Indian SIM, otherwise off |

On an Indian SIM, CallShield never blocks a 140 call on its own, because the regulator (TRAI) leaves that choice to you. Turn on Block India 140 promotional to stop those calls. Report spam there shows how to report the number to your operator, in TRAI's DND app or on 1909, and sends nothing to the community list.

### Detection engines

| Setting | Key | Default |
|---------|-----|---------|
| STIR/SHAKEN | `stir_shaken_enabled` | on |
| STIR/SHAKEN authenticated allow | `stir_trusted_allow_enabled` | on, off with a Brazilian SIM |
| Warn on contact calls that fail verification | `contact_verify_warning_enabled` | on |
| Answered-caller trust | `answered_caller_trust_enabled` | on |
| Answered calls | `answered_caller_trust_threshold` | 2 |
| Lookback window (days) | `answered_caller_trust_window_days` | 30 |
| Emergency callback grace | `emergency_callback_grace_enabled` | on |
| Grace window (minutes) | `emergency_callback_grace_window_minutes` | 240 |
| Neighbor spoofing | `neighbor_spoof_enabled` | on |
| Heuristic analysis | `heuristics_enabled` | on |
| SMS content analysis | `sms_content_analysis_enabled` | on |
| Check links with PhishTank and OpenPhish | `urlhaus_remote_lookup_enabled` | off |
| Live caller enrichment | `live_caller_enrichment_enabled` | off |
| SMS burst protection | `sms_burst_detection_enabled` | on |
| Repeat caller auto-block | `freq_escalation_enabled` | on |
| Call count | `freq_threshold` | 3 |
| ML spam scorer | `ml_scorer_enabled` | on |
| Database prefix expansion | `db_prefix_expansion_enabled` | off |
| Message notification screening | `rcs_filter_enabled` | on |
| Choose screened apps | `notification_screening_packages` | the built-in list of messaging apps |
| Push-alert bridge | `push_alert_enabled` | on |
| Configure trusted sources | `push_alert_disabled_packages` | every source trusted |

### Meeting mode

| Setting | Key | Default |
|---------|-----|---------|
| Silence unknown callers in meetings | `meeting_mode_enabled` | off |
| Choose meeting apps | `meeting_mode_packages` | none |
| During calendar events | `meeting_mode_calendar` | off (asks for calendar access) |

During calendar events counts a busy event as a meeting. It reads an event's times, whether you're busy and whether you declined, and nothing about what it's for. All-day events don't count.

### Power mode

| Setting | Key | Default |
|---------|-----|---------|
| Aggressive blocking | `aggressive_mode_enabled` | off |

### Log cleanup

| Setting | Key | Default |
|---------|-----|---------|
| Auto-cleanup old entries | `auto_cleanup_enabled` | off |
| Keep for (7, 14, 30 or 90 days) | `cleanup_retention_days` | 30 |

### Export

Three CSV exports of the blocked log: the everyday log, blocked calls laid out for a regulator or carrier complaint, and a separate file with the original text of blocked messages, which warns you first since it holds message text. On a phone with more than one SIM the everyday log says which SIM each call came in on, like the Blocked log does.

### Backup & restore

Choose which sections go into a backup (rules, settings, the log) and which a restore brings back, and whether a restore merges with what's here or replaces it. **Backup** opens the share sheet, and **Save to this phone** lets you pick a folder and a name for the file. Backups are saved as plain JSON files (`.json`) or, when you set a passphrase, as AES-GCM encrypted files (`.csbackup`). In a plain file anyone who gets it can read the names and reminders you gave your trusted numbers. Settings holds the addresses of the lists you subscribed to and of your mirror. Backups never hold secrets or this phone's sync state.

Android's cloud backup carries only non-secret settings and an imported language file. Your database goes only into a direct phone-to-phone transfer or a backup file you make here. If Android finds the database damaged, CallShield copies out your own blocks, allow list and rules before Android deletes it, puts them into the fresh database and downloads the spam list again.

CallShield also keeps its own copy of your settings on this phone. If a settings file gets damaged, for example when the phone loses power, the last copy goes back in, Settings PIN included, and a notification tells you. If there's no copy, the settings go back to their defaults and the notification asks you to check them.

### External blocklists

Subscribe to number lists published as HTTPS CSV, TXT or JSON (`external_blocklist_subscriptions`, none by default). CallShield previews what a list would change, caps how much it imports and keeps each list under its own source, so removing a list removes only its numbers.

A remote HTTPS list can hold up to 1 MB and 20,000 rows; local CSV and TXT blocklist files stream line by line up to 32 MB and 250,000 rows. Each subscription is fetched again once a day, or on the interval it declares in its header (`# Expires: 12 hours`, or `"expires": "12h"` in JSON), never more often than every six hours and at least weekly. A background download that comes back empty, or with under half the list's numbers, isn't applied. The list keeps its last good copy and its row says why. Each row shows the list's name, the host it comes from, how many numbers it holds and when it last updated, and its switch turns the list off or on. Removing a list takes its numbers out straight away, and Undo puts both back without downloading the list again.

A JSON list can say how many people reported each number (`"reports": 3` or `"total": 3`), and a CSV list can in a column with either name. Under such a list you pick how many reports a number needs before it's used: 1, 2, 3 or 5. The rest are left out and the row says how many. A number without a count counts as one report. A new choice downloads the list again, and every refresh after that keeps to it.

The same card takes caller label lists, from a link or a file. A label list names numbers instead of blocking them ("Label: X, from list Y" on the overlay and the number's page), a label in a spam category blocks the call too, and a YACB database (sia.zip) imports as one.

The card opens with **Recommended lists** for places the bundled database barely covers: OpenCallShield (Colombia, MIT), SpamChile (Chile, GPL-2.0), Turkish Spam Numbers (Turkey, GPL-3.0), Números de spam e burla (Portugal, CC0 1.0) and Lista Hũ (Paraguay, CC BY-NC-SA 4.0, reports since January 2025, since the whole list is past the size limit). Each row shows the country and a link to the license next to Add, and nothing is downloaded until you tap it. A list can also say how it's checked and suggest how many reports a number needs. One that stopped updating says since when. Adding one fetches it straight from its own repository, and none of them is folded into CallShield's database. Each list declares its country's number plan, so a number written the local way (`3131918305`, `03395051735` or `00573390714583` in the Colombian list) is stored as +57 whatever country your phone is in. That holds for the same link typed in by hand, too. The catalog ships in the app and a signed copy is refreshed on every sync, so a list can be added between releases.

### Feed mirror

A second address for CallShield's protection data, for places where GitHub is blocked (`feed_mirror_url`, none by default). CallShield asks GitHub first, then the mirror, then falls back to the copy bundled with the app. For ten minutes after GitHub couldn't be reached at all, the mirror goes first. Every file still has to carry the project's signature, so a mirror can't change the data, though it can hold back updates.

One tap fills in jsDelivr (`https://cdn.jsdelivr.net/gh/SysAdminDoc/CallShield@master/`), which serves the same files and can run up to 12 hours behind. [data/README.md](../data/README.md#mirrors-and-recovery) covers running your own.

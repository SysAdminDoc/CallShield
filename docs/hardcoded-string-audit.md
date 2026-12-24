# Hardcoded String Audit

Last verified: 2026-12-24

What the app shows comes from `res/values/strings.xml` and `plurals.xml`, so a
translation or a language file reaches it. This page lists the text that still
sits in Kotlin, and what stays there on purpose.

## Scope

- `app/src/main/java/com/sysadmindoc/callshield`, 365 Kotlin files.
- Search used:
  - `rg -nP '"[A-Z][a-z]+ [^"]*"' app/src/main/java/com/sysadmindoc/callshield -g '*.kt'` for sentences and names
  - Then narrower searches for literals in Compose text, labels and content descriptions, notification text, toasts, chooser titles and clipboard labels, and for exception text that reaches the screen.

## Still open

- Release notes in What's new. The newest entry is in `ChangelogScreen.kt` and the older ones are in `ChangelogHistory.kt`, all as English literals. They're the published changelog and stay English for now; in any other app language a translated line above them says so (`changelog_notes_in_english`). The headings around them are resources. Moving them needs a resource table or an asset, and `scripts/verify_release_drift.py` reads the newest version out of `ChangelogScreen.kt`, so it has to follow.

## Stays in Kotlin

- Names the code uses: match sources, JSON keys, WorkManager names, DataStore keys, intent extras, file names, URLs, regexes, SQL and host names.
- Data shown as it came: database descriptions (with "Trending community report" for a hot list entry that has none), contact names, places, SMS bodies, the names of apps and companies, and descriptions in imported rules.
- Compose animation labels and test tags.
- Log lines, crash reports and the English messages on `ContributeResult` and the blocklist parsers' exceptions. The screens show a resource chosen by the typed outcome instead.
- The exception text from a pattern that isn't valid regex and from a scan that failed. It goes to the log, and the screen shows a sentence from resources.
- The PASSporT helpers in `StirShakenSemantics.kt`. Nothing in the app shows them yet, so move their text to resources before something does.

## Closed since the first audit (2026-05-17)

- `BlockReasoning` builds its explanations from string resources, in the app's language.
- `CommunityContributor` returns a typed `ContributeOutcome`, and `CommunityReportViewModelDelegate` picks the message for it from resources.
- Times follow the phone's 12 or 24 hour setting and its language (`localizedDateTimeFormat`, `formatHourLabel`, `nightTimeLabel`).
- Phone numbers are grouped the way their own country writes them (`PhoneFormatter`, `InternationalGrouping`).
- The online lookup's note on a number's details, "SkipCalls: Flagged as robocall". The parser keeps the category (`SpamLookupCategory`) and `NumberDetailScreen.kt` picks the sentence for it from resources.
- The invalid regex message in `BlocklistDialogs.kt` and the failed scan message in `SyncViewModelDelegate.kt` no longer quote the exception's English text.

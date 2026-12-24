# Translating CallShield

CallShield ships in English, Simplified Chinese, Brazilian Portuguese, Spanish
and Turkish. New languages are welcome, and partial ones help. Android falls
back to English per string, so a translation that covers the screens people
actually look at is better than none.

The Portuguese and Spanish text hasn't had a native speaker's review yet. If
something reads wrong, a PR that fixes a few lines is as useful as a whole new
language.

The general translation thread is
[issue #7](https://github.com/SysAdminDoc/CallShield/issues/7). Comment there to
claim a language so two people don't translate the same 2,000+ strings.

You can also try a translation on your own phone without building anything.
CallShield loads a JSON language file at runtime. See
[Language files](#language-files) below.

## What to translate

The source of truth is `app/src/main/res/values/strings.xml` (about 2,095 strings
and 87 `<plurals>`). Create `app/src/main/res/values-<locale>/` and put your
translated `<string>` and `<plurals>` elements there. Either layout works,
everything in one `strings.xml` or split into `strings.xml` + `plurals.xml`.
Resource filenames carry no meaning to the Android build.

Locale directory names use Android's qualifier form, not BCP-47:

| Language | Directory |
|---|---|
| Simplified Chinese | `values-zh-rCN` |
| Brazilian Portuguese | `values-pt-rBR` |
| Spanish | `values-es` |
| Turkish | `values-tr` |

**Priority order**, if you are not translating everything:

1. **Call screening and blocking**. The dashboard, the blocked log, the
   after-call notification. This is what users see when the app does its job.
2. **Onboarding and permissions**. The recovery paths. A user who cannot read
   why call screening is off cannot fix it.
3. **Blocklist and rules**. Day-to-day management.
4. **Settings, statistics, the What's new headings**. These can come later.

The release notes in What's new aren't in `strings.xml`. They're the published
changelog and stay in English, so there's nothing to translate there. In any
other language, a translated line above them says they're in English.

## Register the locale

Add your language to `app/src/main/res/xml/locales_config.xml`:

```xml
<locale android:name="zh-CN" />
```

Note the BCP-47 form here (`zh-CN`), which differs from the resource directory
(`values-zh-rCN`). The manifest sets `android:localeConfig`, so this file is what
populates the per-app language picker in Android's system settings. Skip it and
your translation only appears for users whose entire device is set to that
language. It is the single easiest thing to forget.

Then add it to the app's own picker in `ui/AppLanguage.kt`, with its name in its
own language as a `translatable="false"` string. `ShippedLocalesTest` fails if
the two lists disagree.

## Check your work

```bash
python scripts/check_translations.py                  # every locale in the repo
python scripts/check_translations.py --locale zh-rCN  # just yours
python scripts/check_translations.py --dir path/to/values-xx  # before it's in the repo
```

It reports coverage and fails on the things that break at runtime rather than at
build time:

- **Format specifiers that don't match the English.** `%1$s`, `%d` and friends
  must survive translation with the same count and types. Get this wrong and
  `String.format` throws the moment the string is displayed. Which in this app
  can be the call-screening notification, on a device in a language the
  maintainer cannot read. Reordering is fine and expected. That's what the
  positional `%1$s` form is for.
- **Missing plural quantities.** Chinese needs only `other`, while Russian and Polish
  need `one/few/many/other`. The checker knows which.
- **Stale keys** that no longer exist upstream (a warning, not an error).
- **Locales missing from `locales_config.xml`.**

Missing strings are reported as coverage, never as a failure, with one
exception. Each shipped locale has a recorded coverage floor in
`scripts/translation_floors.json`, and the checker fails if coverage drops
below it. A partial translation is fine and expected. A translation quietly
rotting as English strings are added faster than they are translated is not.

If you improve a locale, raise its floor in the same change:

```bash
python scripts/check_translations.py --update-floors
```

`--update-floors` only ever raises a floor, and it still fails when a locale
is below the floor it had. Lowering a floor means editing
`scripts/translation_floors.json` by hand, on purpose, with the reason in the
commit message. A floors file that can't be read fails the check rather than
switching it off. A new locale starts with no floor and only warns until
someone records one.

## Style notes

- Phone numbers are wrapped in Unicode bidi isolates before display, so you do
  not need to do anything special for RTL languages. But do keep `%1$s`
  placeholders intact rather than substituting a literal example number.
- "Trusted" is used consistently for allowlisted callers. Keep one term for it
  in your language rather than alternating synonyms.
- Carrier authentication (STIR/SHAKEN) copy deliberately avoids implying the
  caller is *safe*. It says the caller ID is *authenticated*. Please preserve
  that distinction, it is a correctness matter and not a stylistic one.
- Keep `CallShield` untranslated as the app name.

## Submitting

Open a PR with just the resource files and the `locales_config.xml` line. Please
don't include build outputs, APKs, or version bumps. Those come from the release
process and only make the diff hard to review. Your commits keep your authorship.

## Language files

A translation doesn't have to wait for a release. CallShield can load a JSON
language file at runtime, so you can put the app in a language it doesn't ship,
or reword one it does, and pass the file to whoever needs it. It's the quickest
way to set CallShield up in Russian for a parent, say, and a finished file is a
good start on a real translation PR.

On the phone, go to Settings, Appearance, Language file.

- **Export template** shares a file with every string and plural, each with its
  English. When the app is already showing another language, the template comes
  filled in with what CallShield ships for it. With a file installed, it holds
  that file's text, so you can keep working on it.
- Fill in the `translation` fields, then **Import file**. A summary says how many
  entries applied and lists the keys it skipped, with the reason.
- **Import file** also takes a zip of Android resources: one `values-xx/strings.xml`,
  with `plurals.xml` beside it if you have one. One language per zip.
- **Export file** shares the installed file exactly as it was imported.
  **Remove** takes it out, and Undo puts it back for 30 seconds.

The format is AppManagerNG's (`schema_version` 1), so the same tools and habits
work for both apps:

```json
{
  "schema_version": 1,
  "language_code": "ru",
  "language_name": "Русский",
  "translation_version": 3,
  "translators": ["Your name"],
  "made_with": "CallShield 1.0.0",
  "instructions": "Write each \"translation\" in the language named by language_code...",
  "translations": {
    "settings_language": {
      "original": "Language",
      "translation": "Язык"
    },
    "dashboard_scan_unique_numbers_scanned": {
      "original": {
        "one": "%1$s unique number scanned",
        "other": "%1$s unique numbers scanned"
      },
      "translation": {
        "one": "%1$s уникальный номер проверен",
        "few": "%1$s уникальных номера проверено",
        "many": "%1$s уникальных номеров проверено",
        "other": "%1$s уникального номера проверено"
      }
    }
  }
}
```

Keys are the resource names in `values/strings.xml`. `schema_version`,
`language_code`, `language_name` and `translations` are required, and the rest
is optional. `language_code` is BCP-47 (`ru`, `pt-BR`, `zh-Hant`), and
AppManagerNG's underscore form (`pt_br`) is read too. An empty `translation`
keeps the English.

The template marks entries that need a look with a `status`:

| Status | Meaning |
|---|---|
| `missing` | Not translated yet. |
| `outdated` | The English changed since the file's `original`. The translation still shows, and `previous_original` has the old English. |
| `needs_fix` | Skipped on import. `problem` says why. |
| `unused` | This version of CallShield has no string with that key. It's kept so moving between versions doesn't lose it. |

Import ignores `status`, `problem`, `previous_original`, `made_with`,
`instructions` and AppManagerNG's `debloat` block. The file is checked against
the installed app's English every time it loads, so an update that changes a
string can't make an old translation crash the app. An entry is skipped when:

- its placeholders don't match the English, the same rule
  `check_translations.py` applies (moving them is fine), or Java can't format
  them, like a precision on `%1$d`,
- a plural is missing a form its language needs (Russian and Polish need
  `one`, `few`, `many` and `other`),
- it's a plain string where the English is a plural, or the other way around,
- it holds a control character, or is longer than 4,000 characters,
- the string stays English on every phone (the language names in the picker,
  the fields of an issue report),
- or the key doesn't exist in this version.

The file can be up to 4 MB, with up to 20,000 entries and a `language_name` of
up to 64 characters. English files (`en`, `en-GB` and the rest) are refused,
since English is what the app falls back to.

### Which language shows

A file shows only while the app language is the file's language, so plural
rules, number formats and text direction match its words. Importing a file
switches the app language to it, and the Language list then has an extra entry
like "Русский (language file)". Pick another language and the file stays
installed, hidden, until you pick its language again. Removing it goes back to
the language you had before the import. A file for a language CallShield ships
(`zh-CN`, `pt-BR`, `es`, `tr`) replaces the shipped text wherever it has an
entry. Android's own per-app language page only lists the languages CallShield
ships, so switch to a file's language in the app.

The installed file is part of Android's backup along with CallShield's
settings, so a phone restored from that backup gets it back too.

### What a file reaches

A file covers the text CallShield looks up while it's running. That's every
screen and dialog, the toasts, the caller ID overlay, the home screen widget
and the quick settings tiles. Notifications are covered too, along with the
names of CallShield's notification categories in Android's settings. The one
exception is the release notes in What's new, which stay in English (see
[What to translate](#what-to-translate)). The headings around them and the
line saying they're in English do follow the file.

It also covers what TalkBack reads aloud. The labels on icons and buttons are
app text like any other, so TalkBack says them in the file's language.
CallShield doesn't speak on its own, so there's no other spoken text to
translate.

A file only swaps words. It can't change what a button does or where a link
goes. The text that leaves the phone, the GitHub issue that reporting a number
opens, stays in English on purpose. An entry that could break a screen is
skipped before it's ever shown.

### What a file can't change

Android reads a few labels straight from the installed app, without asking
CallShield. A file can't reach those:

- The app's name and shortcuts on the launcher.
- The quick settings tiles' names in the tile picker.
- CallShield's name on Android's notification access page.

The rest are limits of when CallShield gets a say:

- Text shown before the phone is unlocked for the first time after a restart.
  The file is stored encrypted until then, so that text stays in the app's own
  language.
- On Android 12 and older, notifications, the caller ID overlay and the quick
  settings tiles follow the phone's language, the same as with the shipped
  translations. Set the whole phone to the file's language and they follow it
  too.
- The home screen widget's first frame. It shows the app's own text for a
  moment after you place it, until CallShield fills it in.
- Android's own screens, like permission prompts and the share sheet.
- Styling. A translation is plain text, and any markup in it shows as written.

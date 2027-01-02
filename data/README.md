# CallShield Spam Database

This directory contains the spam number database that the CallShield app pulls from.

## Files

- `spam_numbers.json`: Main spam number database with individual numbers and prefix patterns
- `spam_numbers.txt`: The same numbers for downstream consumers, one E.164 number per line under a short header, signed like the feeds
- `hot_numbers.json`: Recent community velocity feed for exact-number protection. It holds the top 500 trending numbers from the last 24 hours, and each needs 4 reports spread over at least two hours, from 3 reporters on the same UTC day
- `hot_ranges.json`: Recent NPA-NXX campaign ranges derived from the hot feed, where at least 4 trending numbers drew reports from at least 6 reporters between them on one UTC day
- `spam_domains.json`: Maintainer-approved SMS phishing/spam domains
- `community_watch.json`: Pending community numbers that at least two reporters, from two different reporter groups (a /48 or an IPv4 address), flagged on the same UTC day in the last 90 days, with no not-spam report since. Two devices in one group may be one household, so they count as one group's word with at most two devices, and never make the list alone. Phones only label these ("Reported by 2 CallShield users, not confirmed"); the list never blocks on its own
- `spam_model_weights.json`: Versioned on-device GBT and logistic fallback weights
- `list_catalog.json`: The recommended lists Settings offers to add, each with its link, license and country number plan. Phones download a list from its own host only when someone adds it
- `spam_model_holdout.json`: Hashed numbers of the rows the shipped model's training held out, which `evaluate_model.py` scores
- `source-manifest.json`: Feed access, license, geography, attribution, and parser contract
- `source-snapshot.json`: Per-run source health, checksum, accepted/rejected counts, and failures
- `source-freshness.json`: Each upstream source's last successful import and the newest record date for FTC and FCC (the complaint date for FTC, the day FCC published it for FCC). The weekly liveness check compares those dates, rather than fetch times, with `stale_after_days`. A source with an `import_flag` in the manifest is checked once it has been imported, and the failure message names the flag
- `spam_domains_approved.json`: Optional maintainer approval input for domain
  candidates. Add reviewed names to its `approved` array. An invalid shape
  stops the extractor.
- `spam_numbers_approved.json`: Numbers the maintainer checked by hand, usually a spam report filed as a GitHub issue for a number no imported source covers. Each entry gives the number, a `type`, the `reviewed_at` date, an https `reference` to the report and a note on what the review found. The merge publishes each one with a `maintainer_review` evidence record, and an entry it can't check stops the merge. So does a number listed twice. To take an approval back, keep the entry and add `"revoked": true` with a `revoked_at` date. Deleting the entry stops the merge, because it would leave the review in the row
- `spam_numbers_held.json`: Numbers whose community reports are set aside because a script sent them. Each entry gives the number, a `held_at` date and a note on what was seen. The merge and the hot list skip every report for a held number, so reports can't publish it, put it on the watch list or make it trend, and a row that only reports published comes back out at the next merge. The report service reads the file too (within about 15 minutes of a push): it drops reports of a held number, and everything else from the network that sent one until midnight UTC, with the same answer a stored report gets. A row another source backs stays as it is. An entry that can't be checked stops both scripts, and so does a number that's approved and held at once. To lift a hold, delete the entry
- `spam_domains_review.json`: Generated domain candidates awaiting approval
- `not_spam_review.json`: Generated community false-positive review candidates
- `merged_report_ids.json`: Ids of reports merged in the last 14 days, so a report the app resends after its original was merged counts once. The ids are random and already appear in the report files
- `community_pending.sealed.json`: Community-only reports waiting for the promotion threshold: two reports 24 hours apart, and three same-day reporter buckets when the reports carry buckets, all within 30 days. The 30 days run between the reports, so a late merge publishes what a daily one would have. It's sealed, so it doesn't show which numbers are waiting (see [Sealed reports](#sealed-reports))
- `reports/*.json`: Pending community reports, each sealed by the report Worker. Files from before sealing are plain JSON. `reports/rejected/` holds quarantined files
- `report-seal-public.txt`: The public key reports and the pending ledger are sealed with, and its `key_id`
- `nanp-area-codes.csv`: Pinned NANP registry snapshot used to generate the app's area-code table
- `area-code-city-labels.csv`: Existing on-device city labels retained where the pinned region agrees

The area-code snapshot comes from [NumberResearch.org's NANP dataset](https://github.com/infinitumcom/nanp-data/tree/9d909f4d47d59d8eec6dbdaa66257682670f3e4c), built from the NANPA file dated September 17, 2026. The dataset is licensed [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); underlying allocation data is from NANPA and CNA. It describes initial assignments, not the current carrier or location of a ported number. Run `python scripts/generate_area_codes.py` after changing a city label, then use `--check` to verify the generated table. The generator rejects changes to the pinned upstream snapshot until its hash is updated deliberately.

## Consuming this data

These files are fetched directly by the app and, judging by the clone traffic,
by other tooling as well. This section is the contract for anyone reading them
from outside the app.

### Compatibility

`spam_numbers.manifest.json` carries `format_version`, which governs the shard
layout and the legacy snapshot together. Within one `format_version`:

- fields are never removed and never change meaning or type
- new optional fields may be added, so parse permissively and ignore unknown keys
- `version` is a monotonically increasing integer bumped on every content change
- `updated` is the UTC date (`YYYY-MM-DD`) of that change

A breaking change increments `format_version` and ships alongside the old
version for at least 90 days. Current builds should read the manifest and the
256 content-addressed shards under `spam_number_shards/` and fetch only the
shards whose hashes changed.

### Addresses to rely on

Other projects read these files, so the addresses stay as they are:

- `https://raw.githubusercontent.com/SysAdminDoc/CallShield/master/data/spam_numbers.txt`, one number a line
- `https://raw.githubusercontent.com/SysAdminDoc/CallShield/master/data/spam_numbers.json`, every number and range in one file
- `https://raw.githubusercontent.com/SysAdminDoc/CallShield/master/data/spam_numbers.manifest.json`, the shard list, with `format_version`

If one of them ever has to move or change shape, `CHANGELOG.md` and the release
notes say so first, and the old address keeps working for at least 90 days
after that. Check `format_version` before you read the shards, and stop on a
number you don't know.

### Schemas

`spam_numbers.json`

| Field | Type | Notes |
|---|---|---|
| `version` | int | Monotonic; bumped on every content change |
| `updated` | string | UTC `YYYY-MM-DD` |
| `sources` | string[] | Source ids present in this build, matching `source-manifest.json` |
| `numbers[]` | object[] | `number` (E.164), `type`, `reports` (int), `first_seen`, `last_seen`, `description`, `sources[]` |
| `prefixes[]` | object[] | `prefix` (E.164 prefix), `type`, `description`. Prefix rows carry no per-row provenance |

`spam_numbers.manifest.json`

| Field | Type | Notes |
|---|---|---|
| `format_version` | int | Contract version for the shard layout |
| `version` / `updated` | int / string | Mirror the database values above |
| `legacy_path` | string | Where the single-file snapshot still lives |
| `shard_directory` | string | Directory holding the shards |
| `shard_count` | int | Currently 256, keyed by the first byte of the number hash |
| `shards[]` | object[] | Per shard: `id`, `path`, `sha256`, `bytes`, `numbers`, `prefixes`. Fetch only the shards whose `sha256` changed |

`hot_numbers.json`, `hot_ranges.json`, `spam_domains.json`

| Field | Type | Notes |
|---|---|---|
| `generated` | string | ISO-8601 UTC timestamp of the generating run |
| `input_report_digest` | string | SHA-256 of the report queue the run consumed |
| `count` | int | Number of entries, matching the items array |
| `cleared` | bool | **Load-bearing.** `true` means the publisher deliberately published an empty feed; `false` on an empty feed means the run produced nothing and consumers should keep what they already have rather than deleting rows |
| `numbers[]` / `ranges[]` / `domains[]` | array | The entries; each feed also echoes the thresholds it applied |

An empty feed with `cleared: false` should never be treated as an instruction to
delete. That distinction is the whole reason the field exists.

### Cadence

| File | Regenerated | Consumers should poll |
|---|---|---|
| `spam_numbers.json` + shards | When the maintainer runs a merge (see [The daily run](#the-daily-run)) | Every 6 hours |
| `spam_numbers.txt` | With the shards | Every 6 hours |
| `hot_numbers.json`, `hot_ranges.json`, `spam_domains.json`, `community_watch.json` | Same run as the merge | Every 30 minutes |
| `spam_model_weights.json` | On retrain, irregular | With the database |
| `source-manifest.json` | On a feed change | With the database |

Conditional requests are honoured by GitHub raw. Use them.

### Licence and attribution

The repository is MIT, but the data carries obligations inherited from its
upstream feeds, and those travel with any redistribution. `source-manifest.json`
is authoritative: every source declares its `license`, `attribution`,
`redistributable` flag and `geography`. Two that matter in practice:

- **Saracroche** French range data is CC BY-NC-SA 4.0. Attribution must be
  retained and the non-commercial and share-alike terms pass downstream.
- **PhoneBlock** bulk data is not redistributable and is excluded from shipped
  builds. The app can ask phoneblock.net about one number at a time, and only
  when its PhoneBlock lookup switch is on.

Before redistributing any subset, read `redistributable` on every source listed
in the `sources` array of the rows you are taking.


## Contributing

### Report a Spam Number
1. In the app, look the number up (or tap it in Activity) and tap **Report**. That sends an anonymous report, and a number is published once enough different people report it.
2. [Open an issue](../../issues/new?template=spam_report.yml) to add a public note about a number, like what the caller said. Issues aren't read in automatically. The maintainer may check the number by hand against public complaint sites and list it through `spam_numbers_approved.json`.
3. A pull request can add an entry to `spam_numbers_approved.json` with the number, a type, the date you checked it and a link to public complaints about it. Don't edit `spam_numbers.json` itself. The import scripts write it, and a row added by hand skips the evidence checks.

### A number listed by mistake
If CallShield flags or blocks your number and it shouldn't, [open a wrong-listing issue](../../issues/new?template=wrong_listing.yml) with the number, how you're connected to it and what calls it makes. The issue is public, so leave out everything else. The maintainer checks where the listing came from and answers on the issue:

- A listing that comes only from CallShield's anonymous reports can be taken out with the reviewed-corrections step under [Data Sources](#data-sources), and it leaves the database at the next daily data run.
- A listing from a public complaint source, such as the FTC or FCC data, is checked against that source.

People with CallShield can tap **Not spam** on the number's page; those votes feed the same review.

### Format
```json
{
  "number": "+1XXXXXXXXXX",
  "type": "spam|robocall|scam|telemarketer|debt_collector|sms_spam|ai_voice|not_spam|unknown",
  "reports": 1,
  "first_seen": "YYYY-MM-DD",
  "last_seen": "YYYY-MM-DD",
  "description": "Brief description of the call"
}
```

## How the App Uses This Data
1. On first launch (and periodically), the app fetches the signed shard manifest, then only the shards whose hash changed. `spam_numbers.json` stays for older versions of the app and for other projects
2. Numbers are cached locally in a SQLite database for instant offline lookup
3. The app checks the database version number to know when to pull updates
4. Builds package only the five runtime protection feeds, and release verification rejects an APK that carries raw community submissions or maintainer files

## Data Sources

| Source | Method |
|---|---|
| **FCC Consumer Complaints** | Socrata API, 500K records, at least 2 reports per number |
| **FTC Do Not Call** | `api.ftc.gov` (DEMO_KEY unless `FTC_API_KEY` is set) |
| **Saracroche** | French telemarketing ranges, imported as compact prefixes when the maintainer asks for them |
| **PhoneBlock** | Optional authenticated bulk snapshot, maintainer import only |
| **Nomorobo IRS** | Optional carrier-authorized callback-scam CSV feed |
| **ToastedSpam** | Community curated list. It's served over plain HTTP, so the importer skips it unless the maintainer allows insecure sources |
| **Reviewed numbers** | Numbers the maintainer checked by hand, usually after a GitHub report, kept in `spam_numbers_approved.json` |
| **Community Reports** | Anonymous in-app reports, stored through the report Worker |

PhoneBlock requires an account for bulk downloads, so its adapter runs only when the maintainer has access. The app never downloads that list. With PhoneBlock lookup switched on, it sends phoneblock.net the one number being checked. Run `python scripts/import_all_sources.py --include-saracroche` to refresh the French ranges. Add `--phoneblock-limit 5000` and `PHONEBLOCK_API_KEY` only when the maintainer has bulk-feed access. Saracroche range data is published under CC BY-NC-SA 4.0, must keep its attribution and those downstream restrictions, and is accepted only as a `+33` French allocation. A successful non-empty refresh expires removed Saracroche ranges. A failed or empty response keeps the last known good set.

The Nomorobo IRS adapter takes a carrier-authorized callback-scam CSV feed without putting credentials in the app. Pass the HTTPS URL with `--nomorobo-irs-url` (or `NOMOROBO_IRS_FEED_URL`) and, if the feed needs it, the bearer token with `--nomorobo-irs-token` (or `NOMOROBO_IRS_TOKEN`). The adapter stays off unless it's configured, rejects cleartext URLs and doesn't scrape Nomorobo's restricted carrier feed.

Every feed is declared in `source-manifest.json` with its access mode, geography, licence, attribution, parser version, redistribution policy and freshness window. Each importer run writes a local `source-snapshot.json` for release review, and it's left out of the APK on purpose. After the community merge, its health section adds per-source freshness, accepted and quarantine counts, corroboration and bounded false-positive rates, without copying phone numbers, contacts, SMS or call audio.

Anonymous `not_spam` votes never change the database by themselves. Once they outnumber a community-only row's reports, the row becomes a review candidate in `not_spam_review.json`. After an operator marks it `approved: true`, `python scripts/merge_community_reports.py --apply-reviewed-corrections` can decay or remove only that community-only contribution.

FTC and FCC runs keep bounded high-water cursors in `source-cursors.json`, which the importer creates on its first run. They keep caller-ID and callback-business evidence as separate roles, and don't promote unverified complaint-only rows without independent caller corroboration. The importer leaves out complaints with missing or future dates.

### Lookups and link feeds

The app reads two more kinds of source at runtime, and none of them feeds the database.

| Source | What it returns | When |
|---|---|---|
| **SkipCalls** | Spam flag and category, no account | Live caller enrichment for a suspicious call, and Check sources on a number's page |
| **PhoneBlock** | Votes, a rating and a spam confidence from its community, strongest for Germany. Its `/num` lookup needs no account | The same two checks, only when PhoneBlock lookup is on (off by default) |
| **PhishTank** | Whether a link's site is a known phishing site. It receives only the base domain | Optional link checks |
| **OpenPhish** | A phishing feed, downloaded again once it's 12 hours old. Matches stay on the phone. [Its terms](https://openphish.com/terms.html) allow personal use only, so check them before you ship a fork to a company | Optional link checks |

`scripts/probe_live_sources.py` checks that SkipCalls and PhoneBlock still answer the way the app reads them. OpenCNAM and WhoCalledMe were dropped as live sources in September 2026, along with PhoneBlock's hash lookup: those two PhoneBlock endpoints and OpenCNAM require accounts, which CallShield never asks for, and WhoCalledMe's domain is parked. PhoneBlock came back in December 2026 through its number lookup, which doesn't (#77).

### Deploying the report Worker

From a clean checkout, run `npm ci` in `worker/`. It installs exactly what
`package-lock.json` lists. To move to a newer wrangler, raise it in
`package.json`, run `npm install`, and drop the `overrides` once wrangler itself
asks for versions past the floors in `lockfile.test.mjs`. Put the `public_key`
line of `report-seal-public.txt` into `REPORT_SEAL_PUBLIC_KEY` in
`worker/wrangler.toml` (see [Sealed reports](#sealed-reports)). The Worker
answers every report 503 while that's empty. Then:

```sh
npx wrangler login
npx wrangler secret put REPORTER_BUCKET_SECRET
npx wrangler secret put STATS_TOKEN
npx wrangler deploy
```

Use at least 32 random characters for `REPORTER_BUCKET_SECRET` and for
`STATS_TOKEN`. The token unlocks `GET /stats`, the Worker's daily counts of
reports stored, refused as repeats, dropped as held and dropped from a banned
network, each drop also counted for the app's own user agent so you can see
what a ban cost real users. `python scripts/report_service_stats.py` prints
them with the token in `CALLSHIELD_STATS_TOKEN`. Without the token the endpoint
answers 404. An existing
deployment keeps its `GITHUB_TOKEN` secret. For a new Worker, first create a
fine-grained GitHub token with Contents read and write access to this repo and
run `npx wrangler secret put GITHUB_TOKEN`. Wrangler provisions the `RATE_LIMIT`
KV namespace from `wrangler.toml` and binds the three rate limiters (per client,
per /48 and Worker-wide). The duplicate, report-id and ban markers and the
daily counts live in the `ReportMarkers` Durable Object, created on the first
deploy. A new object starts with empty seven-day report-id dedup state, so
previously accepted ids can be sent again until that window expires. While a
report is being written to GitHub, its id is held there for up to two minutes,
so a copy that arrives in the meantime is asked to retry in a minute instead
of being stored twice. The Worker keeps running after the app hangs up, so a
stored report always gets its marks.

### Report Worker limits

The Worker requires a Cloudflare client identity and tells malformed requests apart from rate-limit state that's unavailable or corrupt. It counts an IPv6 client by its /64, and trending corroboration takes at most two /64s from one /48, so one subscriber can't pass as many reporters by rotating addresses. Each client gets 5 reports a minute, each /48 gets 20 and the whole Worker gets 30. A body over 10 KB is refused before it's read in full.

### Sealed reports

This repository is public, and anyone can report any number. So the Worker
seals every report before it commits it, and the merge keeps its ledger of
numbers still waiting on the threshold sealed too. One report never puts a
number in public. A number shows up once enough people report it: in the
database after it passes the review, and on the trending and watch lists at
their own thresholds.

A sealed file is a JSON envelope:

```json
{
  "sealed": 1,
  "alg": "RSA-OAEP-256+A256GCM",
  "key_id": "first 16 hex digits of SHA-256 over the public key's SPKI DER",
  "reported_at": "2026-12-12T20:00:00.000Z",
  "wrapped_key": "base64",
  "iv": "base64, 12 bytes",
  "data": "base64, ciphertext with its 16-byte tag"
}
```

`data` is the report's JSON, the same text the Worker stored before it sealed
reports, encrypted with AES-256-GCM under a key and IV made for that one
report. `wrapped_key` is that AES key encrypted with RSA-OAEP (SHA-256, with
MGF1 SHA-256) under a 3072-bit RSA public key. `reported_at` stays readable
because the weekly liveness check ages the queue by it, and that check runs
without the private key. The ledger's envelope has no `reported_at`.

The Worker names a file `r_<report id>.json`, or `r_<milliseconds>_<8 hex>.json`
when an older app sends no id. Its commit message is "Community report" and
the id's first eight characters. Neither names the number. Files from before
sealing are plain JSON named after the number, and every script reads both.

**The keys.** The public key is the `public_key` line of
`report-seal-public.txt`, and the Worker gets the same value in
`REPORT_SEAL_PUBLIC_KEY`. If that variable is empty, or isn't an RSA key of
3072 bits or more, the Worker stores nothing and answers 503, and the app's
outbox sends the report again later. The private key stays on the
maintainer's machine at `~/.callshield/report-seal-private.pem` and never
enters this repository. Keep a second copy of it offline. A lost private key
can't be recovered, and every report and ledger sealed with it stays closed
for good. The pair is made once:

```bash
py -3.11 scripts/report_seal.py keygen --out-private ~/.callshield/report-seal-private.pem > data/report-seal-public.txt
```

`keygen` refuses to write over a key, saves the private key with mode 0600
where the system supports it, and prints only the two lines
`report-seal-public.txt` holds. `report_seal.py public` prints them again from
the private key.

**Changing the key.** Make the new pair with `keygen` under another file name
and keep the old private key. Put the new public key in
`report-seal-public.txt` and in the Worker's `REPORT_SEAL_PUBLIC_KEY`, and
deploy the Worker. Then pull, and move the queue and the ledger over:

```bash
py -3.11 scripts/report_seal.py reseal --old-key <old private key> --new-key <new private key>
```

It opens every file before it writes one, stops with nothing changed when a
file opens with neither key, and can be run again if it's cut off. Commit the
result and let the next data run use the new key. A report the old Worker
stored in between is picked up by running it once more.

**Opening reports.** `merge_community_reports.py`, `generate_hot_list.py` and
`extract_spam_domains.py` open sealed reports with the private key named by
`--seal-key <path>`, else by `CALLSHIELD_REPORT_SEAL_KEY`, else the one at
`~/.callshield/report-seal-private.pem`. With no key there, a sealed report
stops them before they write anything. They exit with code 2 and print one
line naming the path they looked at. A report sealed with another key stops
them the same way, and the line names that key's `key_id`. The merge moves a
sealed file the right key can't open to `reports/rejected/`, as it does with a
plain file that won't parse. `probe_live_sources.py --sample` reads the ledger
and takes `--seal-key` too. `pipeline_liveness.py` needs no key, since it only
counts files and reads `reported_at`.

**The pending ledger.** `community_pending.sealed.json` is the same envelope
around the ledger's JSON, with one more field: `"zip": "deflate"` means the
JSON was compressed (zlib) before it was encrypted. Every merge opens it, updates it and seals it again
with the key in `report-seal-public.txt`, so the merge stops if that file has
no key, or if it holds a different key than the private one. The first merge
that finds the old plain `community_pending.json` reads it, writes the sealed
ledger and deletes the plain file. Commit that deletion with the merge's other
changes.

## Regenerating the Database and Model (local)

The database, hot lists, and on-device ML model are **maintained locally** and
committed to the repo. There is **no CI/GitHub Actions pipeline**, and the app
pulls the committed `data/*.json` from this repo's raw URL. Regenerate on a
maintainer machine with Python 3.14.11 or later. Older ones run it too, but
Python 3.11 has no release with the fix for CVE-2026-103995, and 3.12 and 3.13 have it
from 3.12.17 and 3.13.19. The daily run says so in its log:

```bash
pip install -r scripts/requirements.txt   # requests, scikit-learn, numpy

# 1. Rebuild the number database from all free public sources
python scripts/import_all_sources.py                       # writes data/spam_numbers.json
# This step and the merge in step 3 rewrite the shards and spam_numbers.txt
# along with spam_numbers.json.
# The FTC API is read with api.data.gov's shared DEMO_KEY unless FTC_API_KEY is
# set. api.ftc.gov gives DEMO_KEY 10 requests a day (reset at 00:00 UTC), so a
# run without a key fetches the newest 400 records. FTC gets thousands of complaints a day, so a keyless run reads newest-first down to
# its cursor and skips whatever the budget can't reach. A free key from
# api.data.gov lifts that to the full window, and a keyed run reads forward from
# its cursor.
# ToastedSpam serves plain HTTP only (no TLS), so it is skipped by default and a
# poisoned response can't ship hard-blocked numbers. Include it only from a
# trusted network: python scripts/import_all_sources.py --allow-insecure-sources

# 2. Regenerate the hot lists FIRST. They read data/reports/*.json, which the
#    merge step consumes. Each output records the report-queue digest, and the
#    merge refuses to run until all three derived feeds match that digest.
#    Steps 2 and 3 open sealed reports with the private key (see "Sealed
#    reports" above). Pass --seal-key <path> when it isn't in the default place.
python scripts/generate_hot_list.py                        # trending numbers / NPA-NXX ranges
python scripts/extract_spam_domains.py                     # trending spam domains

# When a feed shrinks sharply the generators fail closed and keep the published
# one. --allow-collapse accepts the smaller feed once you've checked the drop is
# real. An empty feed also has to be named in --cleared, which tells every device
# to drop its local rows for that feed. Phones treat an empty feed without
# cleared=true as an outage (they retry every sync and Protection test warns), so
# the generators refuse to write one. It's per feed on purpose: approving an
# empty numbers feed must not wipe campaign ranges. A feed that was already
# published empty and cleared can stay empty on a quiet day without either flag.
python scripts/generate_hot_list.py --allow-collapse --cleared numbers,ranges
python scripts/extract_spam_domains.py --allow-collapse --cleared domains

# 3. Fold anonymous community reports into the main DB (consumes + clears data/reports/*.json;
#    junk/fictional numbers are dropped, unreadable reports quarantined to data/reports/rejected/)
python scripts/merge_community_reports.py

# The hot list and the merge stop before writing anything (exit 2) when the
# reports look scripted: a number at least four reporters sent, half of whom
# also sent one same other number. The hot list reads the queue, the merge the
# queue and two weeks of its ledger. Each stop lists the numbers; hold them in
# spam_numbers_held.json and rerun, or pass --allow-floods to both once you've
# checked that real people sent them.

# 4. Retrain the on-device GBT scorer and emit versioned weights
python scripts/train_spam_model.py --output data/spam_model_weights.json

# 5. Evaluate the shipped model before committing (local quality gate)
python scripts/evaluate_model.py            # exits non-zero if it flags too many clean numbers, or
                                            # held-out F1 falls below the floor
python scripts/test_ml_feature_contract.py  # once the fixture's case scores match the new
                                            # model, fails if Protection test's ML samples flip

# 6. Sign what devices will download. The app refuses an unsigned or
#    mismatched feed and keeps its last good copy, and the validation
#    workflow fails a push that carries one.
python scripts/feed_signing.py sign
```

The merge holds a number supported only by community reports in the sealed
`community_pending.sealed.json` until two of its reports arrive at least 24 hours
apart. If those reports have reporter buckets, the number also needs three
different buckets on one UTC day. The Worker's bucket changes at midnight, so
buckets from different days could all be one person. Pending
reports expire after 30 days. The merge applies this rule to older
community-only database rows too, including a run with no queued reports.
Rows backed by FCC, FTC or another source aren't held by this gate.

The main lines of US hospitals and nursing homes are never listed, whatever
people complain about, since scammers fake those numbers and a call about a
relative has to ring. The import, the hot list and the merge take the numbers
from the two files Medicare publishes (Hospital General Information and
Provider Information) and leave them out on every run. The files name no
license, so the copy stays on the machine that runs the pipeline
(`%LOCALAPPDATA%\CallShield\provider-lines.json`) and nothing from them is
committed. It's downloaded again after 7 days. If that fails the saved copy is
used and the log gives its age, and with no copy at all the scripts stop before
writing anything. Reports about such a number stay in the sealed ledger, and the
merge lists them at the end of its output for the maintainer to look at.

Some reported numbers can't pass that gate at all. A German number reported
once has no FCC or FTC record to back it, and few other people will report it.
When the maintainer has checked such a number against public complaint sites,
it goes in `spam_numbers_approved.json` with a link to the report. The merge
then publishes it, keeping the pending community reports in its count, and the
review is the row's own evidence, so later reports can't demote it.

The pending ledger keeps a reviewed number's community reports, including
ones that arrive after the review, with their real days and reporters. A
revoked approval comes off at the next merge. The row keeps whatever its other
sources say and loses the review's evidence and description. A row with
community reports goes back to the usual gate on those reports alone, so it
stays if they carry it and is held if they don't. A row the review alone was
holding up is unpublished.

Every evidence record carries `expires_at_epoch_ms`, and phones stop matching
a downloaded number or range once its last record expires, so a row
stays live while any of its evidence is. The manifest's
`evidence_ttl_days` sets that lifetime for each source: a year for complaint
feeds, 90 days for Saracroche ranges, two years for a maintainer review and ten
years for the database's own snapshot record. `stale_after_days` only decides
when the weekly check calls an import overdue. Until 2026-09-28 the two were
the same number, which put every row on a 14 to 30 day clock. Each import now
recomputes stored expiries from the manifest, and the weekly check fails when
published rows are within 30 days of expiring.

`train_spam_model.py` prints the learned per-feature weights and writes a
version-stamped `spam_model_weights.json` (GBT trees + a logistic-regression
fallback) with `spam_model_holdout.json` beside it: hashes of the 20% of rows
training held out. `evaluate_model.py` checks two things. First, false alarms:
it scores numbers the way the app does, with the area code taken out, and
exits non-zero when over 0.5% of random valid numbers or 1% of the reviewed
legitimate ones are flagged. Then it scores exactly the held-out rows with the
exported trees alone (so it catches export drift the trainer's sklearn-side
metrics hide), and exits non-zero when that F1 drops below `--min-f1` (0.45),
when the manifest belongs to another model, or when under 80% of a class can
still be found. `train_budgeted_model.py` and `evaluate_model.py --at-budget`
train and compare candidates for the next model at that same budget. Rebuilding the split from the current
database would mix in rows the model trained on. The pipeline suite runs it on
every check; stratified k-fold cross-validation stays as an informational
estimate (`--skip-cv` leaves it out). The negatives are synthetic: random
numbers in low-spam NANP area codes from a fixed seed, not real call history,
so the precision figure measures how the model treats ordinary-looking numbers.
The import and merge scripts bump the database `version` themselves, so there's
nothing to edit by hand. Signing is the last step: a signed file changed after
step 6 no longer matches its `.sig`, needs `feed_signing.py sign` again, and
fails the validation run if it's pushed as it is. Commit the regenerated
`data/*.json` together with their `.sig` files.

### The daily run

`scripts/run_daily_pipeline.py` does steps 1, 2, 3 and 6 above in order and
publishes the result, so the feeds don't wait for someone to run four scripts:

```bash
python scripts/run_daily_pipeline.py --dry-run     # print the plan, run nothing
python scripts/run_daily_pipeline.py               # the whole run
python scripts/run_daily_pipeline.py --no-import   # leave out the source import
python scripts/run_daily_pipeline.py --no-push     # commit, but don't publish
```

It brings the clone up to `origin/master` first, because the hot list counts
the last 24 hours of reports and the Worker commits them on GitHub. Then it
imports the FTC and FCC complaints in one run (with Saracroche once its last
import is ten days old), rebuilds the hot list and the domain feed, merges the
report queue, signs the feeds, runs `test_feed_signing.py`, commits `data/` with
a `data:` subject and pushes. Reports keep landing on GitHub meanwhile, so it
puts its commit on top of them and tries the push up to five times. Files you're
editing outside `data/` are left alone and stay out of the commit.

Last, once the data is out, it runs `scripts/check_live_pins.py`, which
compares the app's certificate pins with the chain each pinned host serves that
day. Hosts change certificate authorities between releases, and phones on the
current release can't reach a host whose chain holds none of its pins, so this
catches the change the next morning instead of at the next release. A host it
can't reach is logged and doesn't fail the run.

The project README quotes the database's size and version, and
`verify_release_drift.py` fails CI when they're wrong, so the run rewrites those
spots and commits `README.md` along with the data. If you have edits of your own
in `README.md`, it leaves the file to you and the old size stays until the next
run after you commit them.

It needs git 2.40 or newer and refuses to start when:

- `data/` has uncommitted changes that a stopped run didn't leave (untracked
  report files are fine)
- the feed signing key or the report seal key can't be loaded
- the clone isn't on `master`, or holds unpushed commits that change more than
  `data/` and the size in `README.md`, since the push would publish them too
- another run's lock is under 12 hours old
  (`.git/callshield-daily-pipeline.lock`, deleted when a run ends)

An FTC or FCC read that hits a rate limit or loses the network ends there. The
cursor stays saved, the log says which source wasn't refreshed, and the run
goes on. Everything else stops the run before the commit, and the last lines of
the log name the step:

| Exit code | What happened |
|---|---|
| 0 | The feeds are published (or committed, with `--no-push`) |
| 1 | It refused to start, or a step or the push failed |
| 2 | The hot list or the merge refused to publish: the flood check listed numbers, a feed would have gone empty, or there was no copy of the hospital and nursing home lines to check against |
| 3 | The data went out, but a pinned host's chain holds none of the app's pins. The log names the host and its live keys: put them in `HttpClient.pinnedEndpointPins` and ship a release |

Exit code 2 means a person has to decide, and every run ends there until someone
does. If the numbers in the log are a flood, add them to
`data/spam_numbers_held.json` and commit that file, and the next run publishes it
with the rest. If real people sent them, rerun the named step by hand with
`--allow-floods` (for a feed that really should shrink or empty,
`--allow-collapse` and `--cleared`), then run the steps after it, sign and
commit. The daily run never passes those flags itself.

The merge's flood check looks at the last 14 days of merged reports as well, so
numbers you allowed stop the daily run again until those reports are older than
that. Until then, finish each day's run by hand the same way.

After any stop, what the finished steps wrote stays in `data/`, and a note in
`.git/callshield-daily-pipeline-stopped.json` says which step ended the run and
how. The next run sees the note, carries on from those files and goes through
every step again. To start over instead, drop the changes with
`git checkout -- data`, which also puts the cursors back, so the next run imports
the same days again. If only the push failed, the commit is safe in the clone and
the next run publishes it.

**Every day by itself.** `scripts/register-daily-pipeline.ps1` adds a Windows
Task Scheduler task for your account that runs the command from this clone:

```powershell
powershell -File scripts/register-daily-pipeline.ps1 -WhatIf      # show the task, add nothing
powershell -File scripts/register-daily-pipeline.ps1              # every day at 06:00
powershell -File scripts/register-daily-pipeline.ps1 -At 05:30    # another time
powershell -File scripts/register-daily-pipeline.ps1 -Unregister  # remove it
```

It needs no elevation and writes no key into the task. The run reads
`FTC_API_KEY` and the key paths from your user environment and `~/.callshield`,
as it does by hand. It runs while you're signed in, locked or not, because the
push uses the Git sign-in saved in your Windows session, and a run missed while
the PC was off starts once it's back on. Each run is appended to
`%LOCALAPPDATA%\CallShield\daily-pipeline.log` (`-LogFile` picks another place).
Task Scheduler shows the exit code as the task's Last Run Result, so a run that
stopped reads 0x1, 0x2 or 0x3 there instead of 0x0, and the log says why.

### Feed signatures

Nine files carry a detached signature beside them: `spam_numbers.json`,
`spam_numbers.manifest.json`, `hot_numbers.json`, `hot_ranges.json`,
`spam_domains.json`, `community_watch.json`, `spam_model_weights.json`, `app_release.json` and `list_catalog.json`. Each `<file>.sig` holds a
base64 DER ECDSA P-256 (SHA-256) signature over the file's exact bytes, line
endings included. Shards aren't signed one by one: the signed manifest carries
each shard's SHA-256, and the app checks every shard against it.

`app_release.json` names the newest release: its versionCode and versionName,
its tag page and the APK's SHA-256. Phones read it on their six-hour sync and when someone taps Sync database, and
a build with a lower versionCode shows a Home card linking to the release page.
`python scripts/write_app_release.py` writes and signs it from the Gradle
version and the release APK (or `--sha256` with the hash from the release's
sidecar). Commit it only after `gh release create` has published the tag, or
the card links to a page that isn't there yet. The app refuses a notice whose
link isn't this repository's tag page for that version.

`list_catalog.json` is the Recommended lists section of Settings > External
blocklists. The APK bundles the copy it was built with, and each sync downloads
the signed one. A phone shows whichever has the higher `revision`. Each entry
gives an `id`, a `name`, the list's HTTPS `url`, `homepage`, `license` and
`license_url`, its `format` (`json`, `csv` or `txt`) and its country's number
plan: the ISO `country`, the `calling_code`, the `trunk_prefix` dialed before a
national number (empty when the country has none) and the `national_lengths`
a national number can have. The phone uses the plan to turn a row like
`03395051735` into `+573395051735` before it stores it. A list that stopped
updating keeps its place with a `last_updated` day, which the app shows beside
it, and comes out once that day is a year old. `enabled_by_default`
must be `false`: nothing on the list is fetched until someone adds it. The app
leaves out an entry it can't use and still shows the rest, so
`scripts/test_list_catalog.py` checks every entry in the pipeline suites. To add
a list, append its entry, raise `revision`, run `python scripts/feed_signing.py
sign` and commit the file with its `.sig`. A list must fit the subscription
limits (1 MB, 20,000 rows) and must never become a database source.

Lista Hũ's full export is 4.6 MB, so its entry asks the site's API for the
reports since a fixed date (`added_from=2025-01-01`, about 575 KB in October
2026, growing about 25 KB a month). Move the date forward a year, raise
`revision` and sign again before the response nears 1 MB, around 2028.

`spam_numbers.txt` is signed the same way for anyone who takes the list
without the app. It's written with the shards, holds every number whose
sources allow redistribution (range prefixes stay out, since Saracroche's are
CC BY-NC-SA), and starts with four `#` lines naming the database version, the
sources and the licence. Check it against either public key below before you
use it, the same way the app checks its feeds.

The app compiles in the public keys it accepts
(`app/src/main/java/com/sysadmindoc/callshield/data/remote/FeedSignature.kt`)
and refuses a feed whose signature is missing or doesn't verify, keeping the
data it already has. That makes a feed's integrity independent of TLS pinning,
which is what failed from 2026-08-02 when GitHub's certificate changed.

Two keys are trusted, both P-256:

| Key | Public key (SubjectPublicKeyInfo, base64) |
|---|---|
| Signing key | `MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAESGK0kjIAEM7FP2RBLbWctHhYVP7LcNVJmWiuh6k6hkBGHfVXaqw+TOaSVQtbZLZeN5OThnqd0WTEF/CkBJ2gdA==` |
| Backup key | `MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE3eBrWqtgDaKc2HFC6EPtENrh8nlCH/bZ5PstgPpIJBVL8ZEf35UfwtbqWKJ/fQDi1pYKLmvMv/0OC3KSug/fxg==` |

The private keys stay on the maintainer's machine and never enter this
repository. `feed_signing.py` reads the signing key from
`CALLSHIELD_FEED_SIGNING_KEY`, or from `~/.callshield/feed-signing-key.pem`.
It refuses to sign with a key the app doesn't list, and it leaves a signature
alone while it still verifies, so an unchanged feed doesn't get a new `.sig` on
every run.

**Rotating a key.** Create the new key with
`python scripts/feed_signing.py generate-key <path>`, add the public key it
prints to `FeedSignature.kt`, and ship a release. Once that release is the one
people run, sign with the new key (`sign` re-signs every feed, since the old
signatures don't verify under it) and drop the old key from the app in a later
release. If the signing key is lost, sign with the backup key, which every
release already trusts, then rotate a new backup in. A leaked key has to come
out of the app in an urgent release, and installs that don't update keep
trusting it, which is why the backup key should stay offline.

### Mirrors and recovery

The app downloads from `raw.githubusercontent.com` first. If that host is
blocked where someone lives, or this repository ever moves, Settings > Feed
mirror takes a second base URL. The app fetches the signed manifest through
it and saves the address only if that verifies. It appends the same paths it asks GitHub
for (`data/hot_numbers.json`, `data/hot_numbers.json.sig`, the manifest, the
shards) and tries the mirror after every GitHub branch has failed. For ten
minutes after GitHub couldn't be reached at all (a timeout, a refused
connection, a name that won't resolve), the mirror goes first, so a sync
behind a block doesn't wait out a timeout for every file. The copy bundled in
the APK is still the last resort.

Any static HTTPS host can be a mirror if it serves this `data/` tree byte for
byte, `.sig` files included. It needs no certificate pin. A mirrored feed goes
through the same signature check as one from GitHub, and a mirrored manifest
through the same version, date and digest checks, so a mirror can't hand out
unsigned data or roll a device back to an older database. jsDelivr is the
quickest mirror, and the app fills it in with one tap:

```
https://cdn.jsdelivr.net/gh/SysAdminDoc/CallShield@master/
```

jsDelivr caches files for up to 12 hours, so a phone using it can run half a
day behind. If the repository moves, the same URL pattern works with the new
owner and name, and users need the new address in Settings until a release
changes the default.

A cache can pair a newly published file with the previous signature. From
GitHub the app fetches both again at the commit the branch points to, which
can't mismatch. A mirror gets no second try, so the app refuses the pair and
keeps what it has until the mirror's cache catches up.

## The ML scorer and text-screening checks

The on-device scorer is a gradient-boosted tree of 50 trees over 20 features, with a logistic-regression fallback. It's pure Kotlin with no TFLite or other ML library, and it runs in microseconds.

| Feature | Description |
|---|---|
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

The maintainer trains it by hand from the CallShield database (50K positive and 50K negative samples). The scorer uses the threshold stored in the weights file, which is 0.648 for the model that ships today. The quality gate in step 5 above scores the 20% of rows training held out and fails when F1 drops below 0.45.

### Text-screening test sets

SMS content regressions use a separate CC0 corpus that CallShield wrote itself. It covers eight languages, the three sender forms, each kind of link, legitimate messages and hard negatives, and the test reports precision, recall and false-positive rate by language and message type without shipping personal data. Every spam message it catches is checked again in disguise (zero-width characters between letters, Cyrillic look-alike letters, fullwidth text, a hidden character in its link) and each copy has to be caught too: `./gradlew :app:testDebugUnitTest --tests com.sysadmindoc.callshield.data.SmsEvaluationCorpusTest`.

The same test runs 5,000 real smishing reports sampled from the IMC 2025 dataset (Agarwal, Papasavva, Suarez-Tangil and Vasek, "Fishing for Smishing", CC BY 4.0) in 63 languages. It prints recall for each language, with precision and false alarms taken from the clean messages above, and each large language has a floor it can't drop below. Content rules alone catch 30% of those reports, and 27% of the wrong number and "hi mum" scams. On the half of the sample the rules weren't written against it's 26%, and that's the fairer number. Part of the gap is the dataset. It replaced every link with a placeholder, so the link rules see a link but never its host. `python scripts/sample_imc25_corpus.py` redraws the sample from a pinned copy of the dataset, and `IMC25-NOTICE.txt` next to it in `app/src/test/resources/sms-corpus/` credits it.

A second set keeps the rules honest. Mishra and Soni's SMS Phishing Dataset (Mendeley Data, 2022, CC BY 4.0) comes from a different collection, and no rule was written against it. It has 562 phishing texts, 435 older prize and ringtone spam texts (mostly UK and India, 2003 to 2012) and 4,834 real clean ones. Both sets are scored at aggressive mode's bar. There the rules catch 38% of the phishing and 14% of the spam, and they flag 23 of the clean texts. Recall can't drop below those numbers and the clean count can't rise. `python scripts/sample_mendeley_sms_corpus.py` rebuilds it from the pinned download, and `MENDELEY-NOTICE.txt` credits it.

## Checks on GitHub

Two GitHub workflows run without building the app. **Validation** runs the Worker and pipeline suites on every push except report-only ones (`run-pipeline-tests.ps1 -CorrectnessOnly`), and the runner fails if any suite changes a file under `data/`. **Pipeline liveness** runs weekly. It fails when community reports sit unconsumed for over a week or a daily or weekly upstream source misses its `stale_after_days`, and it keeps one issue labelled `pipeline-stalled` open until the next passing run. A source that only imports with an opt-in flag, such as `--include-saracroche`, is held to its limit once it has been imported.

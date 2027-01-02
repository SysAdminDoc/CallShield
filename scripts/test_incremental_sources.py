#!/usr/bin/env python3
"""Regression tests for bounded FTC/FCC imports and complaint promotion rules."""

import contextlib
import importlib.util
import io
import json
import tempfile
from datetime import datetime, timezone
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = ROOT / "scripts"


def load_importer():
    spec = importlib.util.spec_from_file_location(
        "import_all_sources_incremental_test", SCRIPTS_DIR / "import_all_sources.py"
    )
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    module.FTC_PIECES_DIR = None
    return module


class FakeResponse:
    def __init__(self, payload, status_code=200, headers=None):
        self.payload = payload
        self.status_code = status_code
        self.headers = headers or {}
        self.text = json.dumps(payload)

    def raise_for_status(self):
        if self.status_code >= 400:
            raise RuntimeError(f"HTTP {self.status_code}")

    def json(self):
        return self.payload


def test_fcc_retains_roles_and_spoof_signals():
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    requests_seen = []
    try:
        def fake_get(url, **kwargs):
            requests_seen.append((url, kwargs))
            return FakeResponse(
                [
                    {
                        "id": "fcc-1",
                        "issue_date": "2026-08-01T00:00:00.000",
                        ":created_at": "2026-08-03T05:06:29.585Z",
                        "issue": "Unwanted Calls",
                        "type_of_call_or_messge": "Telemarketing",
                        "caller_id_number": "+12125561201",
                        "advertiser_business_phone_number": "+13105561201",
                    },
                    {
                        "id": "fcc-2",
                        "issue_date": "2026-08-02T00:00:00.000",
                        ":created_at": "2026-08-03T05:06:29.585Z",
                        "issue": "My own number is being spoofed",
                        "type_of_call_or_messge": "Robocall",
                        "caller_id_number": "+12125561202",
                    },
                ]
            )

        module.requests.get = fake_get
        module.time.sleep = lambda _seconds: None
        entries = module.fetch_fcc(max_records=10)

        by_role = {(entry["number"], entry["complaint_role"]): entry for entry in entries}
        assert by_role[("+12125561201", "caller_id")]["reports"] == 1
        assert by_role[("+13105561201", "callback_business")]["reports"] == 0
        assert by_role[("+13105561201", "callback_business")]["spoof_signal"] == "callback_number_only"
        spoofed = by_role[("+12125561202", "caller_id")]
        assert spoofed["reports"] == 0
        assert spoofed["spoof_signal"] == "explicit_spoof_claim"
        assert requests_seen[0][1]["params"]["$order"].startswith(":created_at DESC")
        assert entries.cursor["id"] == "fcc-2"
        assert entries.complete
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_future_fcc_row_cannot_poison_the_cursor():
    module = load_importer()
    original_get = module.requests.get
    requests_seen = []
    try:
        def fake_get(url, **kwargs):
            requests_seen.append(kwargs["params"])
            created = "2026-09-26T05:06:29.585Z"
            return FakeResponse([
                {"id": "missing", "issue_date": None, ":created_at": created, "caller_id_number": "+12125561203"},
                {"id": "46486", "issue_date": "9999-12-15T00:00:00.000", ":created_at": created, "caller_id_number": "+12125561201"},
                {"id": "valid", "issue_date": "2026-09-24T00:00:00.000", ":created_at": created, "caller_id_number": "+12125561202"},
            ])

        module.requests.get = fake_get
        result = module.fetch_fcc(
            max_records=3,
            cursor={"timestamp": "9999-12-15T00:00:00.000", "id": "46486"},
        )
        assert "issue_date IS NOT NULL" in requests_seen[0]["$where"], requests_seen
        assert ":created_at >=" not in requests_seen[0]["$where"], requests_seen
        # Missing and future issue dates are refused as rows but do not steer the cursor.
        assert [row["number"] for row in result] == ["+12125561202"], result
        assert result.cursor == {"timestamp": "2026-09-26T05:06:29.585Z", "id": "valid", "field": ":created_at"}, result.cursor

        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "source-cursors.json"
            module.save_source_cursors({"fcc_complaints": {"timestamp": "9999-12-15", "id": "46486"}}, path)
            assert module.load_source_cursors(path) == {}, path.read_text(encoding="utf-8")
            path.write_text(json.dumps({"schema_version": 1, "sources": {
                "fcc_complaints": {"timestamp": "9999-12-15", "id": "46486"}
            }}), encoding="utf-8")
            assert module.load_source_cursors(path) == {}
    finally:
        module.requests.get = original_get


def test_fcc_resumes_by_arrival_so_back_dated_batches_land():
    # The 2026-09-26 batch arrived after the cursor had reached issue date 09-26
    # (a typo row) and held 535 rows dated 2006-01-19 to 09-25. An issue_date
    # high-water mark skipped every one of them.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    requests_seen = []
    try:
        def fake_get(url, **kwargs):
            requests_seen.append(kwargs["params"])
            created = "2026-09-26T05:06:29.585Z"
            return FakeResponse([
                {"id": "9152342", "issue_date": "2025-12-01T00:00:00.000", ":created_at": created, "caller_id_number": "+12125561211"},
                {"id": "9152364", "issue_date": "2006-01-19T00:00:00.000", ":created_at": created, "caller_id_number": "+12125561212"},
            ])

        module.requests.get = fake_get
        module.time.sleep = lambda _seconds: None
        cursor = {"timestamp": "2026-09-26T00:59:00.000Z", "id": "9140121", "field": ":created_at"}
        result = module.fetch_fcc(max_records=10, cursor=cursor)

        where = requests_seen[0]["$where"]
        assert ":created_at >= '2026-09-26T00:59:00.000'" in where, where
        assert requests_seen[0]["$order"].startswith(":created_at ASC"), requests_seen[0]
        assert sorted(row["number"] for row in result) == ["+12125561211", "+12125561212"], result
        assert result.cursor == {"timestamp": "2026-09-26T05:06:29.585Z", "id": "9152364", "field": ":created_at"}, result.cursor

        # A cursor saved before the switch measured issue_date: start over from the newest rows.
        requests_seen.clear()
        module.fetch_fcc(max_records=10, cursor={"timestamp": "2026-09-26T00:00:00.000", "id": "9140121"})
        assert ":created_at >=" not in requests_seen[0]["$where"], requests_seen
        assert requests_seen[0]["$order"].startswith(":created_at DESC"), requests_seen

        # Socrata ids are numbers; text order put 10000000 before 9999999.
        assert module._cursor_key("t", "10000000") > module._cursor_key("t", "9999999")

        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "source-cursors.json"
            module.save_source_cursors({"fcc_complaints": result.cursor}, path)
            assert module.load_source_cursors(path) == {"fcc_complaints": result.cursor}
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_incremental_window_retries_and_advances_cursor():
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    responses = [
        FakeResponse({}, status_code=403),
        FakeResponse(
            {
                "data": [
                    {
                        "id": "ftc-2",
                        "attributes": {
                            "created-date": "2026-08-02T00:00:00Z",
                            "company-phone-number": "+12125561203",
                            "subject": "Robocall",
                            "recorded-message-or-robocall": "Y",
                        },
                    }
                ]
            }
        ),
    ]
    requests_seen = []
    delays = []
    try:
        def fake_get(url, **kwargs):
            requests_seen.append((url, kwargs))
            return responses.pop(0)

        module.requests.get = fake_get
        module.time.sleep = delays.append
        # A key of its own has the budget to read forward from its cursor.
        result = module.fetch_ftc(
            max_records=1,
            cursor={"timestamp": "2026-08-01T00:00:00Z", "id": "ftc-1"},
            api_key="a-key-of-its-own",
        )

        assert result.complete
        assert [entry["number"] for entry in result] == ["+12125561203"]
        assert result.cursor == {"timestamp": "2026-08-02T00:00:00Z", "id": "ftc-2"}
        assert len(requests_seen) == 2
        params = requests_seen[0][1]["params"]
        assert params["items_per_page"] == 1
        assert params["sort_order"] == "asc"
        assert params["created_date_from"] == '"2026-08-01T00:00:00Z"'
        assert params["created_date_to"].startswith('"')
        assert delays == [5]
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_keyless_ftc_run_reads_the_newest_window():
    # DEMO_KEY fetches 400 records a run while FTC files thousands a day, so
    # reading forward from the cursor fell further behind every day.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    requests_seen = []
    newest = [
        {"id": f"ftc-{9 - n}", "attributes": {"created-date": f"2026-09-26T0{9 - n}:00:00Z",
                                            "company-phone-number": f"+1212556130{n}", "subject": "Robocall"}}
        for n in range(3)
    ] + [
        # The inclusive lower bound returns the cursor's own record again.
        {"id": "ftc-1", "attributes": {"created-date": "2026-08-01T00:00:00Z",
                                       "company-phone-number": "+12125561399", "subject": "Robocall"}}
    ]
    try:
        def fake_get(url, **kwargs):
            requests_seen.append(kwargs["params"])
            return FakeResponse({"data": newest})

        module.requests.get = fake_get
        module.time.sleep = lambda _seconds: None
        result = module.fetch_ftc(
            max_records=50,
            cursor={"timestamp": "2026-08-01T00:00:00Z", "id": "ftc-1"},
            api_key=module.FTC_DEMO_KEY,
        )

        assert result.complete
        assert requests_seen[0]["sort_order"] == "desc", requests_seen[0]
        assert requests_seen[0]["created_date_from"] == '"2026-08-01T00:00:00Z"'
        assert sorted(row["number"] for row in result) == ["+12125561300", "+12125561301", "+12125561302"]
        assert result.cursor == {"timestamp": "2026-09-26T09:00:00Z", "id": "ftc-9"}, result.cursor
        assert module._fetch_stats(result, "2026-09-26T10:00:00+00:00")["newest_record_date"] == "2026-09-26"
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_keyless_ftc_run_stops_before_the_shared_budget_runs_out():
    # Something else on this address had used four of DEMO_KEY's ten requests,
    # so the eight-page run hit a 429 and recorded a failed import.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    remaining = iter(range(5, -1, -1))
    requests_seen = []
    try:
        def fake_get(url, **kwargs):
            params = kwargs["params"]
            requests_seen.append(params)
            first = params["offset"]
            records = [
                {"id": f"ftc-{first + n}", "attributes": {"created-date": "2026-09-26T08:00:00Z",
                                                          "company-phone-number": f"+1212557{(first + n) % 10000:04d}"}}
                for n in range(params["items_per_page"])
            ]
            return FakeResponse({"data": records}, headers={"X-Ratelimit-Remaining": str(next(remaining))})

        module.requests.get = fake_get
        module.time.sleep = lambda _seconds: None
        result = module.fetch_ftc(max_records=5000, api_key=module.FTC_DEMO_KEY)

        assert result.complete, result.error
        assert len(requests_seen) == 4, len(requests_seen)
        assert len(result) == 4 * module.FTC_PAGE_SIZE

        # A key of its own has an hourly limit too. A keyed run that ran into it
        # failed on the 429 and threw away everything it had read.
        remaining = iter(range(5, -1, -1))
        requests_seen.clear()
        result = module.fetch_ftc(max_records=300, api_key="a-key-of-its-own")
        assert result.complete, result.error
        assert len(requests_seen) == 4, len(requests_seen)
        assert result.cursor is not None
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_cursors_and_snapshot_are_durable_and_attributed():
    module = load_importer()
    with tempfile.TemporaryDirectory() as directory:
        cursor_path = Path(directory) / "source-cursors.json"
        cursors = {"fcc_complaints": {"timestamp": "2026-08-02", "id": "fcc-2"}}
        module.save_source_cursors(cursors, cursor_path)
        assert module.load_source_cursors(cursor_path) == cursors
        cursor_path.write_text(json.dumps({"schema_version": 99, "sources": cursors}), encoding="utf-8")
        assert module.load_source_cursors(cursor_path) == {}

    manifest = module.load_source_manifest(ROOT / "data" / "source-manifest.json")
    entry = {
        "first_seen": "2026-08-02",
        "last_seen": "2026-08-02",
        "complaint_role": "caller_id",
        "spoof_signal": "unverified_caller_id",
    }
    evidence = module.source_evidence(
        manifest,
        "fcc_complaints",
        entry,
        retrieved_at="2026-08-10T12:00:00+00:00",
    )
    assert evidence["complaint_role"] == "caller_id"
    snapshot = module.source_snapshot(
        manifest,
        {
            "fcc_complaints": {
                "status": "ok",
                "accepted": 1,
                "cursor": {"timestamp": "2026-08-02", "id": "fcc-2"},
            }
        },
        fetched_at="2026-08-10T12:00:00+00:00",
    )
    fcc_row = next(row for row in snapshot["sources"] if row["id"] == "fcc_complaints")
    assert fcc_row["attribution"].startswith("US Federal Communications Commission")
    assert fcc_row["cursor"]["id"] == "fcc-2"


def test_source_freshness_keeps_what_a_run_did_not_fetch():
    module = load_importer()
    previous = {"ftc_complaints": "2026-08-01T00:00:00+00:00", "toastedspam": "2026-08-10T00:00:00+00:00"}
    stats = {
        "ftc_complaints": {"status": "ok", "last_success_at": "2026-09-21T12:00:00+00:00"},
        # Skipped or failed this run: its earlier success must survive.
        "toastedspam": {"status": "not_requested", "last_success_at": None},
        "fcc_complaints": {"status": "error", "last_success_at": None},
    }
    merged = module.merge_source_freshness(previous, stats)
    assert merged == {
        "ftc_complaints": "2026-09-21T12:00:00+00:00",
        "toastedspam": "2026-08-10T00:00:00+00:00",
    }, merged

    dated = module.merge_source_record_dates(
        {"fcc_complaints": "2026-08-01"},
        {"fcc_complaints": {"newest_record_date": "2026-09-24"},
         "ftc_complaints": {"newest_record_date": None}},
    )
    assert dated == {"fcc_complaints": "2026-09-24"}, dated

    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "source-freshness.json"
        assert module.load_source_freshness(path) == {}
        module.save_source_freshness(merged, path, dated)
        assert module.load_source_freshness(path) == merged
        assert module.load_source_freshness(path, "newest_record_date") == dated
        # The liveness gate reads the same file under the same key.
        assert json.loads(path.read_text(encoding="utf-8"))["last_success"] == merged
        path.write_text(json.dumps({"schema_version": 99, "last_success": merged}), encoding="utf-8")
        assert module.load_source_freshness(path) == {}


def test_merge_writes_its_records_beside_the_database():
    # The snapshot and the freshness record went to the real data/ directory
    # whatever DB_FILE said, so every test merge overwrote them. A merge that
    # carries stats would stamp fake successful imports into the record the
    # weekly liveness check reads, hiding a source that had really gone stale.
    module = load_importer()
    with tempfile.TemporaryDirectory() as directory:
        directory = Path(directory)
        db_path = directory / "spam_numbers.json"
        db_path.write_text(
            json.dumps({"version": 1, "updated": "2026-08-10", "numbers": [], "prefixes": []}),
            encoding="utf-8",
        )
        module.DB_FILE = db_path
        stats = {"ftc_complaints": {"status": "ok", "accepted": 0,
                                    "last_success_at": "2026-09-21T12:00:00+00:00",
                                    "newest_record_date": "2026-08-02"}}
        module.merge_into_database([], min_reports=1, source_names={"ftc_complaints"}, source_stats=stats)

        snapshot = json.loads((directory / "source-snapshot.json").read_text(encoding="utf-8"))
        statuses = {row["id"]: row["status"] for row in snapshot["sources"]}
        assert statuses["ftc_complaints"] == "ok", statuses
        freshness = module.load_source_freshness(directory / "source-freshness.json")
        assert freshness == {"ftc_complaints": "2026-09-21T12:00:00+00:00"}, freshness
        assert module.load_source_freshness(directory / "source-freshness.json", "newest_record_date") == {
            "ftc_complaints": "2026-08-02"
        }


def test_import_leaves_out_hospital_and_nursing_home_lines():
    # Three hospitals and a nursing home sat in the database on old complaints,
    # so their calls never rang. A listed one comes out and a new one never goes in.
    module = load_importer()
    listed, incoming, spam = "+12122340930", "+12122340931", "+12122340932"

    def row(number):
        return {"number": number, "type": "robocall", "reports": 5, "description": "FCC complaint",
                "first_seen": "2026-08-01", "last_seen": "2026-08-02"}

    with tempfile.TemporaryDirectory() as directory:
        module.DB_FILE = Path(directory) / "spam_numbers.json"
        module.DB_FILE.write_text(
            json.dumps({"version": 1, "updated": "2026-08-10", "numbers": [row(listed), row(spam)], "prefixes": []}),
            encoding="utf-8",
        )
        for version in (2, 2):
            # The second run has nothing left to take out, so the version stays.
            module.merge_into_database([row(incoming)], min_reports=1, provider_lines=frozenset({listed, incoming}))
            database = json.loads(module.DB_FILE.read_text(encoding="utf-8"))
            assert {entry["number"] for entry in database["numbers"]} == {spam}, database["numbers"]
            assert database["version"] == version, database["version"]


def test_import_moves_old_evidence_onto_the_manifest_lifetime():
    # 2026-09-28: all 51,362 rows carried evidence due to lapse between 10-09
    # and 10-25, and the app then dropped a row at its earliest expiry (its latest
    # since 2026-09-30). An import with
    # nothing new must still restamp them and publish a new version.
    module = load_importer()
    with tempfile.TemporaryDirectory() as directory:
        directory = Path(directory)
        db_path = directory / "spam_numbers.json"
        thirty_days = int(datetime(2026, 10, 23, tzinfo=timezone.utc).timestamp() * 1000)
        row = {
            "number": "+18056377456",
            "type": "robocall",
            "reports": 59,
            "first_seen": "2015-07-28",
            "last_seen": "2026-09-21",
            "description": "FCC: Unwanted Calls",
            "sources": ["legacy_import"],
            "evidence": [
                {
                    "source_id": "github_database",
                    "retrieved_at": "2026-09-23T00:00:00+00:00",
                    "expires_at_epoch_ms": thirty_days,
                }
            ],
        }
        db_path.write_text(
            json.dumps({"version": 49, "updated": "2026-09-26", "numbers": [row], "prefixes": []}),
            encoding="utf-8",
        )
        module.DB_FILE = db_path
        module.merge_into_database([], min_reports=1, source_names={"ftc_complaints"})

        database = json.loads(db_path.read_text(encoding="utf-8"))
        assert database["version"] == 50, database["version"]
        expires = database["numbers"][0]["evidence"][0]["expires_at_epoch_ms"]
        assert expires == int(datetime(2036, 9, 20, tzinfo=timezone.utc).timestamp() * 1000), expires

        # Nothing left to move: a rerun publishes nothing new.
        module.merge_into_database([], min_reports=1, source_names={"ftc_complaints"})
        assert json.loads(db_path.read_text(encoding="utf-8"))["version"] == 50


def test_new_complaints_require_independent_caller_corroboration():
    module = load_importer()
    with tempfile.TemporaryDirectory() as directory:
        directory = Path(directory)
        db_path = directory / "spam_numbers.json"
        db_path.write_text(
            json.dumps(
                {
                    "version": 1,
                    "updated": "2026-08-10",
                    "numbers": [],
                    "prefixes": [],
                }
            ),
            encoding="utf-8",
        )
        module.DB_FILE = db_path
        entries = [
            {
                "number": "+12125561211",
                "type": "robocall",
                "reports": 9,
                "first_seen": "2026-08-01",
                "last_seen": "2026-08-10",
                "description": "FTC complaint",
                "evidence": [
                    {
                        "source_id": "ftc_complaints",
                        "complaint_role": "caller_id",
                        "spoof_signal": "unverified_originating_number",
                    }
                ],
            },
            {
                "number": "+12125561212",
                "type": "robocall",
                "reports": 2,
                "first_seen": "2026-08-01",
                "last_seen": "2026-08-10",
                "description": "Independent complaints",
                "evidence": [
                    {
                        "source_id": "ftc_complaints",
                        "complaint_role": "caller_id",
                        "spoof_signal": "unverified_originating_number",
                    },
                    {
                        "source_id": "fcc_complaints",
                        "complaint_role": "caller_id",
                        "spoof_signal": "unverified_caller_id",
                    },
                ],
            },
            {
                "number": "+12125561213",
                "type": "robocall",
                "reports": 2,
                "first_seen": "2026-08-01",
                "last_seen": "2026-08-10",
                "description": "Spoof claim only",
                "evidence": [
                    {
                        "source_id": "ftc_complaints",
                        "complaint_role": "caller_id",
                        "spoof_signal": "explicit_spoof_claim",
                    },
                    {
                        "source_id": "fcc_complaints",
                        "complaint_role": "caller_id",
                        "spoof_signal": "explicit_spoof_claim",
                    },
                ],
            },
        ]
        module.merge_into_database(entries, min_reports=1, source_names={"ftc_complaints", "fcc_complaints"})
        result = json.loads(db_path.read_text(encoding="utf-8"))
        numbers = {entry["number"] for entry in result["numbers"]}
        assert numbers == {"+12125561212"}


def test_ftc_demo_key_run_stays_inside_the_hourly_budget():
    # api.ftc.gov gives the shared DEMO_KEY 10 requests a day. A 5,000-record
    # run needs 100, hit the limit part way through and recorded nothing, so
    # the freshness gate read FTC as never imported.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    requests_seen = []
    try:
        def fake_get(url, **kwargs):
            params = kwargs["params"]
            requests_seen.append(params)
            first = params["offset"]
            return FakeResponse(
                {
                    "data": [
                        {
                            "id": f"ftc-{first + n}",
                            "attributes": {
                                "created-date": f"2026-08-01T00:{(first + n) // 60 % 60:02d}:{(first + n) % 60:02d}Z",
                                "company-phone-number": f"+1212556{(first + n) % 10000:04d}",
                                "subject": "Robocall",
                                "recorded-message-or-robocall": "Y",
                            },
                        }
                        for n in range(params["items_per_page"])
                    ]
                }
            )

        module.requests.get = fake_get
        module.time.sleep = lambda _seconds: None

        result = module.fetch_ftc(max_records=5000, api_key=module.FTC_DEMO_KEY)

        assert result.complete
        assert result.cursor is not None
        assert len(requests_seen) == module.FTC_DEMO_KEY_REQUEST_BUDGET, len(requests_seen)
        assert module.FTC_DEMO_KEY_REQUEST_BUDGET < 10, "the FTC API allows DEMO_KEY 10 requests a day"
        assert sum(params["items_per_page"] for params in requests_seen) == module.FTC_DEMO_KEY_REQUEST_BUDGET * module.FTC_PAGE_SIZE
        assert {params["api_key"] for params in requests_seen} == {"DEMO_KEY"}

        # A key of its own is not budgeted.
        requests_seen.clear()
        result = module.fetch_ftc(max_records=1300, api_key="a-key-of-its-own")

        assert result.complete
        assert len(requests_seen) == 26, len(requests_seen)
        assert {params["api_key"] for params in requests_seen} == {"a-key-of-its-own"}
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def _ftc_window_server(total, requests_seen, budget=None):
    """Fake api.ftc.gov holding `total` complaints, one a minute from 2026-11-01.

    `budget` is a dict whose "left" count drops on every request; at zero the
    server answers 429 the way api.ftc.gov did on 2026-11-15.
    """

    def created(n):
        return f"2026-11-{1 + n // 1440:02d}T{n // 60 % 24:02d}:{n % 60:02d}:00Z"

    rows = [
        {"id": f"ftc-{n:06d}", "attributes": {"created-date": created(n),
                                             "company-phone-number": f"+1212558{n % 10000:04d}",
                                             "subject": "Robocall"}}
        for n in range(total)
    ]

    def fake_get(url, **kwargs):
        params = kwargs["params"]
        requests_seen.append(params)
        if budget is not None:
            if budget["left"] <= 0:
                return FakeResponse(
                    {"error": {"code": "OVER_RATE_LIMIT"}},
                    status_code=429,
                    headers={"X-Ratelimit-Remaining": "0", "Retry-After": "1601"},
                )
            budget["left"] -= 1
        lower = params.get("created_date_from", '""').strip('"')
        window = [row for row in rows if row["attributes"]["created-date"] >= lower]
        if params["sort_order"] == "desc":
            window.reverse()
        page = window[params["offset"]:params["offset"] + params["items_per_page"]]
        return FakeResponse({"data": page}, headers={"X-Ratelimit-Remaining": "19000"})

    return fake_get, rows


def test_keyed_ftc_run_reads_its_whole_backlog():
    # Capped at 5,000 records, a keyed run read about 14 hours of the 8,600
    # complaints FTC publishes a day, so its cursor went 2026-10-28, 10-29,
    # 10-30 while the newest record stood at 11-12, and liveness flagged FTC.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    requests_seen = []
    try:
        fake_get, rows = _ftc_window_server(12_000, requests_seen)
        module.requests.get = fake_get
        module.time.sleep = lambda _seconds: None
        cursor = {"timestamp": rows[0]["attributes"]["created-date"], "id": rows[0]["id"]}

        with contextlib.redirect_stdout(io.StringIO()):
            result = module.fetch_ftc(cursor=cursor, api_key="a-key-of-its-own")

        assert result.complete, result.error
        assert {params["sort_order"] for params in requests_seen} == {"asc"}
        newest = rows[-1]
        assert result.cursor == {"timestamp": newest["attributes"]["created-date"], "id": newest["id"]}, result.cursor
        assert module._fetch_stats(result, "2026-11-15T00:00:00+00:00")["newest_record_date"] == "2026-11-09"
        assert sum(entry["reports"] for entry in result) == len(rows) - 1

        # The run ceiling bounds one run without skipping anything: the next
        # run picks up right after the last record the first one read.
        requests_seen.clear()
        with contextlib.redirect_stdout(io.StringIO()):
            first = module.fetch_ftc(max_records=500, cursor=cursor, api_key="a-key-of-its-own")
            second = module.fetch_ftc(max_records=500, cursor=first.cursor, api_key="a-key-of-its-own")
        # Each window starts with the cursor's own record again (the lower bound
        # is inclusive), which counts toward the 500 but isn't kept.
        assert first.cursor == {"timestamp": rows[499]["attributes"]["created-date"], "id": rows[499]["id"]}, first.cursor
        assert second.cursor["id"] == rows[998]["id"], second.cursor
        kept = [entry["number"] for run in (first, second) for entry in run for _ in range(entry["reports"])]
        assert sorted(kept) == sorted(row["attributes"]["company-phone-number"] for row in rows[1:999])
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_keyed_ftc_run_keeps_what_it_read_before_a_429():
    # On 2026-11-15 a keyed catch-up read 10,000 records oldest-first, then
    # api.ftc.gov answered 429 with X-Ratelimit-Remaining 0. The run threw all
    # 10,000 away and kept the 10-30 cursor, so the backlog never shrank.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    requests_seen = []
    budget = {"left": 100}
    try:
        fake_get, rows = _ftc_window_server(12_000, requests_seen, budget)
        module.requests.get = fake_get
        module.time.sleep = lambda _seconds: None
        cursor = {"timestamp": rows[0]["attributes"]["created-date"], "id": rows[0]["id"]}

        with contextlib.redirect_stdout(io.StringIO()):
            first = module.fetch_ftc(cursor=cursor, api_key="a-key-of-its-own")

        assert first.complete, first.error
        assert "429" in (first.error or ""), first.error
        assert first.cursor == {"timestamp": rows[4999]["attributes"]["created-date"], "id": rows[4999]["id"]}, first.cursor
        stats = module._fetch_stats(first, "2026-11-15T00:00:00+00:00")
        assert stats["status"] == "ok" and stats["newest_record_date"] == "2026-11-04", stats

        # Once the window frees up, the next run resumes right after the last
        # record kept: nothing skipped, nothing counted twice.
        budget["left"] = 10_000
        with contextlib.redirect_stdout(io.StringIO()):
            second = module.fetch_ftc(cursor=first.cursor, api_key="a-key-of-its-own")
        assert second.complete and second.error is None, second.error
        kept = [entry["number"] for run in (first, second) for entry in run for _ in range(entry["reports"])]
        assert sorted(kept) == sorted(row["attributes"]["company-phone-number"] for row in rows[1:])

        # Newest-first has a gap behind it, so a 429 there still keeps nothing.
        budget["left"] = 1
        with contextlib.redirect_stdout(io.StringIO()):
            unkeyed = module.fetch_ftc(max_records=100, api_key=module.FTC_DEMO_KEY)
        assert not unkeyed.complete and list(unkeyed) == [] and unkeyed.cursor is None, unkeyed.cursor
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_keyed_ftc_run_stays_under_the_per_minute_limit():
    # On 2026-11-15 api.ftc.gov answered about half of a keyed run's pages with
    # 429 (Retry-After 25 to 59) while X-Ratelimit-Remaining still read 19,300:
    # a per-minute limit the headers never show. Pages 0.5s apart ran into it,
    # retries 5, 10 and 20 seconds later ignored Retry-After, and the run gave
    # up after 6,600 records with 105,000 still behind its cursor.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    requests_seen = []
    clock = [0.0]
    accepted = []
    retry_waits = []
    limited = [False]
    try:
        window_get, rows = _ftc_window_server(3_000, requests_seen)

        def fake_get(url, **kwargs):
            # Fifteen pages in any sixty seconds, like the clean run at one page
            # every four seconds; Retry-After says when the oldest ages out.
            recent = [stamp for stamp in accepted if stamp > clock[0] - 60]
            if len(recent) >= 15:
                limited[0] = True
                retry_after = int(recent[0] + 60 - clock[0]) + 1
                return FakeResponse(
                    {"error": {"code": "OVER_RATE_LIMIT"}},
                    status_code=429,
                    headers={"X-Ratelimit-Remaining": "0", "Retry-After": str(retry_after)},
                )
            accepted.append(clock[0])
            return window_get(url, **kwargs)

        def fake_sleep(seconds):
            if limited[0]:
                retry_waits.append(seconds)
                limited[0] = False
            clock[0] += seconds

        module.requests.get = fake_get
        module.time.sleep = fake_sleep
        cursor = {"timestamp": rows[0]["attributes"]["created-date"], "id": rows[0]["id"]}

        with contextlib.redirect_stdout(io.StringIO()):
            result = module.fetch_ftc(cursor=cursor, api_key="a-key-of-its-own")

        assert result.complete and result.error is None, result.error
        newest = rows[-1]
        assert result.cursor == {"timestamp": newest["attributes"]["created-date"], "id": newest["id"]}, result.cursor
        assert sum(entry["reports"] for entry in result) == len(rows) - 1
        # Every retry waited at least as long as the server asked.
        assert all(wait >= 1 for wait in retry_waits), retry_waits
        assert len(retry_waits) <= len(accepted) // 4, (len(retry_waits), len(accepted))
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_merge_summary_counts_only_numbers_that_stayed():
    # The 2026-09-25 refresh printed "Added: 294,619" while the total stood
    # still: every one of them was a single uncorroborated complaint that the
    # filter dropped a few lines later.
    module = load_importer()
    with tempfile.TemporaryDirectory() as directory:
        directory = Path(directory)
        db_path = directory / "spam_numbers.json"
        db_path.write_text(
            json.dumps({"version": 1, "updated": "2026-08-10", "numbers": [], "prefixes": []}),
            encoding="utf-8",
        )
        module.DB_FILE = db_path
        ftc = {"source_id": "ftc_complaints", "complaint_role": "caller_id", "spoof_signal": "unverified_originating_number"}
        fcc = {"source_id": "fcc_complaints", "complaint_role": "caller_id", "spoof_signal": "unverified_caller_id"}
        entries = [
            {
                "number": "+12125561221",
                "type": "robocall",
                "reports": 1,
                "first_seen": "2026-08-01",
                "last_seen": "2026-08-10",
                "description": "One complaint",
                "evidence": [ftc],
            },
            {
                "number": "+12125561222",
                "type": "robocall",
                "reports": 2,
                "first_seen": "2026-08-01",
                "last_seen": "2026-08-10",
                "description": "Independent complaints",
                "evidence": [ftc, fcc],
            },
        ]
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            module.merge_into_database(entries, min_reports=2, source_names={"ftc_complaints", "fcc_complaints"})
        summary = output.getvalue()
        assert "  Added:   1\n" in summary, summary
        assert "  Total:   1\n" in summary, summary


def test_a_stopped_ftc_read_goes_on_from_its_saved_pieces():
    # On 2027-01-01 a catch-up was stopped 83 minutes in and had nothing to show for it.
    module = load_importer()
    original_get = module.requests.get
    original_sleep = module.time.sleep
    module.ftc_api_key = lambda: "a-key-of-its-own"
    requests_seen = []
    try:
        serve, rows = _ftc_window_server(12_000, requests_seen)
        cursor = {"timestamp": rows[0]["attributes"]["created-date"], "id": rows[0]["id"]}
        module.time.sleep = lambda _seconds: None

        def stopped_halfway(url, **kwargs):
            if len(requests_seen) >= 150:
                raise KeyboardInterrupt
            return serve(url, **kwargs)

        with tempfile.TemporaryDirectory() as directory, contextlib.redirect_stdout(io.StringIO()):
            module.FTC_PIECES_DIR = Path(directory) / "ftc-window"
            module.requests.get = stopped_halfway
            try:
                module.fetch_ftc_window(cursor=cursor)
                raise AssertionError("the read wasn't stopped")
            except KeyboardInterrupt:
                pass
            requests_seen.clear()
            module.requests.get = serve
            result = module.fetch_ftc_window(cursor=cursor)
            assert len(requests_seen) < 150, len(requests_seen)
            kept = [entry["number"] for entry in result for _ in range(entry["reports"])]
            assert sorted(kept) == sorted(row["attributes"]["company-phone-number"] for row in rows[1:])
            assert result.complete and result.error is None, result.error
            assert result.cursor["id"] == rows[-1]["id"], result.cursor

            # Once an import has moved the cursor to the end, the pieces are spent.
            after = module.fetch_ftc_window(cursor=result.cursor)
            assert list(after) == [] and after.cursor == result.cursor, after.cursor
            assert list(module.FTC_PIECES_DIR.glob("*")) == []
    finally:
        module.requests.get = original_get
        module.time.sleep = original_sleep


def test_fcc_read_reaches_back_to_a_lagging_ftc_cursor():
    # On 2026-12-22 the FTC cursor stood at 11-18 and the FCC's at 12-18. The
    # import read a month of FTC complaints beside four days of FCC ones, so a
    # number both agencies had reported in November counted as uncorroborated.
    module = load_importer()
    fcc_cursor = {"timestamp": "2026-12-18T06:36:43.628Z", "id": "9505875", "field": ":created_at"}
    ftc_cursor = {"timestamp": "2026-11-18 11:34:46", "id": "9ca7"}
    wheres = []

    def fake_get(url, params=None, timeout=0, **_):
        if "opendata.fcc.gov" not in url:
            record = {
                "id": "a1",
                "attributes": {
                    "company-phone-number": "2125561234",
                    "created-date": "2026-11-20 10:00:00",
                    "subject": "Other",
                },
            }
            return FakeResponse({"data": [record, {**record, "id": "a2"}]})
        wheres.append(params["$where"])
        if "2026-12-18T06:36:43" in params["$where"]:
            return FakeResponse([])
        return FakeResponse(
            [
                {
                    "id": "9400001",
                    ":created_at": "2026-11-21T06:00:00.000Z",
                    "issue_date": "2026-11-20T00:00:00.000",
                    "caller_id_number": "212-556-1234",
                    "type_of_call_or_messge": "Prerecorded Voice",
                }
            ]
        )

    with tempfile.TemporaryDirectory() as directory:
        directory = Path(directory)
        module.DB_FILE = directory / "spam_numbers.json"
        module.DB_FILE.write_text(
            json.dumps({"version": 1, "updated": "2026-12-18", "numbers": [], "prefixes": []}), encoding="utf-8"
        )
        saved = {}
        module.load_source_cursors = lambda: {"fcc_complaints": fcc_cursor, "ftc_complaints": ftc_cursor}
        module.save_source_cursors = saved.update
        module.load_provider_lines = frozenset
        module.requests.get, real_get = fake_get, module.requests.get
        module.time.sleep, real_sleep = lambda _: None, module.time.sleep
        module.sys.argv, real_argv = ["import_all_sources.py"], module.sys.argv
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                module.main()
        finally:
            module.requests.get, module.time.sleep, module.sys.argv = real_get, real_sleep, real_argv
        numbers = {row["number"] for row in json.loads(module.DB_FILE.read_text(encoding="utf-8"))["numbers"]}
    assert "2026-11-18T00:00:00" in wheres[0], wheres
    assert numbers == {"+12125561234"}, numbers
    # The FCC read ended in November. Its cursor stays where it already was.
    assert saved["fcc_complaints"] == fcc_cursor, saved
    assert saved["ftc_complaints"]["timestamp"] == "2026-11-20 10:00:00", saved

    # With the FTC caught up, the FCC reads on from its own cursor as before.
    caught_up = {"fcc_complaints": fcc_cursor, "ftc_complaints": {"timestamp": "2026-12-19 08:00:00", "id": "b"}}
    assert module.fcc_start_cursor(caught_up) == fcc_cursor
    assert module.fcc_start_cursor({"fcc_complaints": fcc_cursor}) == fcc_cursor
    assert module.fcc_start_cursor({}) is None


def test_ftc_cursor_waits_for_the_fcc():
    # A new number needs both agencies in one run. With the FCC down, moving the
    # FTC cursor on passed over that window's numbers for good.
    module = load_importer()
    cursors = {
        "fcc_complaints": {"timestamp": "2026-12-18T06:36:43.628Z", "id": "9505875", "field": ":created_at"},
        "ftc_complaints": {"timestamp": "2026-12-17 08:00:00", "id": "9ca7"},
    }

    def fake_get(url, params=None, timeout=0, **_):
        if "opendata.fcc.gov" in url:
            raise module.requests.RequestException("FCC is down")
        record = {
            "id": "a1",
            "attributes": {
                "company-phone-number": "2125561234",
                "created-date": "2026-12-18 10:00:00",
                "subject": "Other",
            },
        }
        return FakeResponse({"data": [record]})

    with tempfile.TemporaryDirectory() as directory:
        module.DB_FILE = Path(directory) / "spam_numbers.json"
        module.DB_FILE.write_text(
            json.dumps({"version": 1, "updated": "2026-12-18", "numbers": [], "prefixes": []}), encoding="utf-8"
        )
        saved = {}
        module.load_source_cursors = lambda: dict(cursors)
        module.save_source_cursors = saved.update
        module.load_provider_lines = frozenset
        module.requests.get, real_get = fake_get, module.requests.get
        module.time.sleep, real_sleep = lambda _: None, module.time.sleep
        module.sys.argv, real_argv = ["import_all_sources.py"], module.sys.argv
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                module.main()
        finally:
            module.requests.get, module.time.sleep, module.sys.argv = real_get, real_sleep, real_argv
    assert {**cursors, **saved} == cursors, saved


def main():
    test_fcc_retains_roles_and_spoof_signals()
    test_future_fcc_row_cannot_poison_the_cursor()
    test_fcc_resumes_by_arrival_so_back_dated_batches_land()
    test_incremental_window_retries_and_advances_cursor()
    test_keyless_ftc_run_reads_the_newest_window()
    test_keyless_ftc_run_stops_before_the_shared_budget_runs_out()
    test_cursors_and_snapshot_are_durable_and_attributed()
    test_source_freshness_keeps_what_a_run_did_not_fetch()
    test_merge_writes_its_records_beside_the_database()
    test_import_leaves_out_hospital_and_nursing_home_lines()
    test_import_moves_old_evidence_onto_the_manifest_lifetime()
    test_new_complaints_require_independent_caller_corroboration()
    test_ftc_demo_key_run_stays_inside_the_hourly_budget()
    test_keyed_ftc_run_reads_its_whole_backlog()
    test_keyed_ftc_run_keeps_what_it_read_before_a_429()
    test_keyed_ftc_run_stays_under_the_per_minute_limit()
    test_merge_summary_counts_only_numbers_that_stayed()
    test_a_stopped_ftc_read_goes_on_from_its_saved_pieces()
    test_fcc_read_reaches_back_to_a_lagging_ftc_cursor()
    test_ftc_cursor_waits_for_the_fcc()
    print("incremental source tests: OK")


if __name__ == "__main__":
    main()

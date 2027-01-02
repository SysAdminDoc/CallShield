#!/usr/bin/env python3
"""The hospital and nursing home lines: the download, the saved copy, and no copy at all."""

import contextlib
import io
import json
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import provider_lines  # noqa: E402

NOW = datetime(2027, 1, 1, 12, tzinfo=timezone.utc)


def medicare(files: dict[str, bytes]):
    """Stands in for data.cms.gov: a catalog entry per dataset, and the file each one names."""
    asked = []

    def fetch(url: str) -> bytes:
        asked.append(url)
        for dataset, body in files.items():
            file_url = f"https://data.cms.gov/files/{dataset}.csv"
            if url == provider_lines.CATALOG_URL + dataset:
                return json.dumps({"distribution": [{"downloadURL": file_url}]}).encode()
            if url == file_url:
                return body
        raise OSError("data.cms.gov is down")

    fetch.asked = asked
    return fetch


def csv_of(numbers: list[str]) -> bytes:
    return ('"Facility Name","Telephone Number"\n' + "".join(f'"A place","{n}"\n' for n in numbers)).encode()


def load(path: Path, fetch, now: datetime) -> tuple[frozenset, str]:
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        lines = provider_lines.load_provider_lines(cache_file=path, fetch=fetch, now=now)
    return lines, output.getvalue()


def main() -> None:
    provider_lines.DATASETS = (("hosp", "hospitals", 2), ("home", "nursing homes", 1))
    down = medicare({})
    good = medicare({"hosp": csv_of(["(212) 234-0101", "(212) 234-0102", ""]), "home": csv_of(["6142340103"])})
    expected = {"+12122340101", "+12122340102", "+16142340103"}
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "cache" / "provider-lines.json"

        # No copy and no download: the run has to stop.
        try:
            load(path, down, NOW)
        except provider_lines.ProviderLinesError as error:
            assert "Nothing new is published" in str(error), error
        else:
            raise AssertionError("a run with no copy of the lines went on")

        lines, _ = load(path, good, NOW)
        assert lines == expected, lines

        # A fresh copy is used without asking again.
        before = len(good.asked)
        assert load(path, good, NOW + timedelta(days=provider_lines.REFRESH_DAYS - 1))[0] == expected
        assert len(good.asked) == before

        # An old copy still serves when the download fails or comes back cut short, and its age is logged.
        later = NOW + timedelta(days=30)
        cut_short = medicare({"hosp": csv_of(["(212) 234-0101"]), "home": csv_of(["6142340103"])})
        for broken in (down, cut_short):
            lines, printed = load(path, broken, later)
            assert lines == expected, lines
            assert "30 day(s) old" in printed, printed
    print("ok")


if __name__ == "__main__":
    main()

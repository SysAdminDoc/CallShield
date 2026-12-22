"""Generate the region table for Russian mobile numbers (+7 9xx).

libphonenumber's geocoder names only the country for Russian mobile ranges,
so a +7 9xx caller showed the operator its range was given to but no region
(#55). The region of every 9xx range is in the Russian numbering plan
register kept by the Ministry of Digital Development
(https://opendata.digital.gov.ru/registry/numeric), an official document.
That host doesn't answer from here, so this reads the register through
phoneoperator (https://github.com/MrProLopstar/phoneoperator, MIT License),
which downloads it every week and bundles it as src/data/mobile.ts. The file
is fetched as data at a pinned commit and checked against a pinned SHA-256;
nothing from that project runs.

Only the region is kept. Ranges the register files under the whole country
("Российская Федерация") are left out, a city and its oblast always read
the same way round, and neighboring ranges with the same region are joined.
The register names regions in Russian only, so the app shows the Russian
name whatever its language.

Layout of app/src/main/assets/ru_mobile_regions.bin (big-endian, "varint"
is unsigned LEB128):

    "CSRM"  magic
    u8      format version (1)
    u8 + ascii  where the data came from (project, commit, register date)
    zlib stream:
        varint region count, then per region varint length + UTF-8
        varint range count, then per range three varints: the gap since
            the previous range's end (the first counts from -1), the
            range's length minus one, and its region index. A number is
            its ten national digits minus 9000000000.

--check fetches the pinned file again (or reads --source), rebuilds the
asset and fails when it differs from the committed one. It then compares
the regions with MTS's public copy of the register's DEF-9xx extract from
February 2019 (--mts, a file or URL) and prints how many shared numbers and
ranges name the same region. The register has moved ranges since 2019, so
a difference there never fails the check.
"""

from __future__ import annotations

import argparse
import bisect
import hashlib
import html
import json
import re
import sys
import urllib.request
import zlib
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "app/src/main/assets/ru_mobile_regions.bin"

SOURCE_PROJECT = "MrProLopstar/phoneoperator"
SOURCE_COMMIT = "93dca55668b6b0a1789ed431f4c2a9c132fa31db"
SOURCE_FILE = "src/data/mobile.ts"
SOURCE_URL = f"https://raw.githubusercontent.com/{SOURCE_PROJECT}/{SOURCE_COMMIT}/{SOURCE_FILE}"
SOURCE_SHA256 = "5ed14ed96b54ae066f4db9a092641f7d074eb5d9877b339b2fc7eb578f31f020"
REGISTER_DATE = "2026-12-14"
MTS_URL = "https://static.mts.ru/uploadmsk/contents/1655/Kody_DEF-9kh.htm"

MAGIC = b"CSRM"
FORMAT_VERSION = 1
FIRST_NUMBER = 9_000_000_000
LAST_NUMBER = 9_999_999_999
NATIONWIDE = "Российская Федерация"
MAX_ASSET_BYTES = 300 * 1024
USER_AGENT = "CallShield-data-generator"


def fetch(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=120) as response:
        return response.read()


def read_source(path: str | None) -> bytes:
    raw = Path(path).read_bytes() if path else fetch(SOURCE_URL)
    digest = hashlib.sha256(raw).hexdigest()
    if digest != SOURCE_SHA256:
        raise SystemExit(f"{SOURCE_FILE} at {SOURCE_COMMIT[:12]} has SHA-256 {digest}, expected {SOURCE_SHA256}")
    return raw


def parse_source(raw: bytes) -> list[tuple[int, int, str]]:
    """The register's 9xx ranges as (first, last, place), in order."""
    text = raw.decode("utf-8")
    updated = re.search(r"export const UPDATED: string = '(\d{4}-\d{2}-\d{2})';", text)
    places = re.search(r"export const PLACES: readonly string\[\] = (\[.*?\]);\n", text, re.S)
    ranges = re.search(r'export const RANGES: string = "([0-9a-z,;]*)";', text)
    if not (updated and places and ranges):
        raise SystemExit(f"{SOURCE_FILE} doesn't have the expected UPDATED, PLACES and RANGES")
    if updated.group(1) != REGISTER_DATE:
        raise SystemExit(f"{SOURCE_FILE} is the register of {updated.group(1)}, expected {REGISTER_DATE}")
    names = json.loads(places.group(1))
    rows = []
    end = -1
    for entry in ranges.group(1).split(";"):
        fields = entry.split(",")
        if len(fields) != 4:
            raise SystemExit(f"malformed range {entry!r}")
        gap, length, _operator, place = (int(field, 36) for field in fields)
        start = end + 1 + gap
        end = start + length
        if place >= len(names):
            raise SystemExit(f"range {entry!r} names place {place} of {len(names)}")
        rows.append((start, end, names[place]))
    if not rows or rows[0][0] < FIRST_NUMBER or rows[-1][1] > LAST_NUMBER:
        raise SystemExit("ranges fall outside 900 000 00 00 to 999 999 99 99")
    return rows


def region_of(place: str) -> str | None:
    """The region a register place names, written one way, or None for the whole country."""
    # phoneoperator writes "town|region" where the register names a town.
    region = " ".join(place.split("|")[-1].split())
    region = re.sub(r"\s*/([^/]+)/", r" (\1)", region)
    if not region or region == NATIONWIDE:
        return None
    parts = [part.strip() for part in region.split(",")]
    # "Город Москва, Московская область" and "Московская область, Город Москва" are one region.
    parts.sort(key=lambda part: 0 if part.startswith("Город ") else 1)
    return ", ".join(parts)


def tidy(rows: list[tuple[int, int, str]]) -> list[tuple[int, int, str]]:
    kept: list[tuple[int, int, str]] = []
    for start, end, place in rows:
        region = region_of(place)
        if region is None:
            continue
        if kept and kept[-1][1] + 1 == start and kept[-1][2] == region:
            kept[-1] = (kept[-1][0], end, region)
        else:
            kept.append((start, end, region))
    return kept


def varint(value: int) -> bytes:
    if value < 0:
        raise ValueError(f"negative varint {value}")
    out = bytearray()
    while True:
        byte = value & 0x7F
        value >>= 7
        if value:
            out.append(byte | 0x80)
        else:
            out.append(byte)
            return bytes(out)


def payload(rows: list[tuple[int, int, str]]) -> bytes:
    names = sorted({region for _, _, region in rows})
    index = {name: position for position, name in enumerate(names)}
    out = bytearray(varint(len(names)))
    for name in names:
        encoded = name.encode("utf-8")
        out += varint(len(encoded)) + encoded
    out += varint(len(rows))
    previous = -1
    for start, end, region in rows:
        first, last = start - FIRST_NUMBER, end - FIRST_NUMBER
        out += varint(first - previous - 1) + varint(last - first) + varint(index[region])
        previous = last
    return bytes(out)


def source_tag() -> bytes:
    return f"{SOURCE_PROJECT}@{SOURCE_COMMIT} register {REGISTER_DATE}".encode("ascii")


def build(rows: list[tuple[int, int, str]]) -> bytes:
    tag = source_tag()
    return MAGIC + bytes([FORMAT_VERSION, len(tag)]) + tag + zlib.compress(payload(rows), 9)


def read_asset(blob: bytes) -> tuple[bytes, list[tuple[int, int, str]]]:
    """The source tag and ranges of an asset, read the way the app reads it."""
    if blob[:4] != MAGIC or blob[4] != FORMAT_VERSION:
        raise ValueError("not a mobile region asset")
    tag = blob[6 : 6 + blob[5]]
    data = zlib.decompress(blob[6 + blob[5] :])
    position = 0

    def read_varint() -> int:
        nonlocal position
        value = shift = 0
        while True:
            byte = data[position]
            position += 1
            value |= (byte & 0x7F) << shift
            if byte < 0x80:
                return value
            shift += 7

    names = []
    for _ in range(read_varint()):
        length = read_varint()
        names.append(data[position : position + length].decode("utf-8"))
        position += length
    rows = []
    previous = -1
    for _ in range(read_varint()):
        first = previous + 1 + read_varint()
        last = first + read_varint()
        rows.append((first + FIRST_NUMBER, last + FIRST_NUMBER, names[read_varint()]))
        previous = last
    if position != len(data):
        raise ValueError(f"{len(data) - position} trailing bytes")
    return tag, rows


def comparable(name: str) -> str:
    """A region name with the 2019 extract's abbreviations and word order evened out."""
    text = name.split("|")[-1].lower().replace("ё", "е")
    text = re.sub(r"\s*/([^/]+)/", r" (\1)", text)
    text = text.replace("обл.", "область").replace("г. ", "город ").replace(" и ", ", ")
    text = re.sub(r"\s*-\s*", "-", text)
    text = text.replace("ханты-мансийский-югра ао", "ханты-мансийский автономный округ-югра")
    text = re.sub(r"\bао\b", "автономный округ", text)
    text = text.replace("кемеровская область-кузбасс", "кемеровская область")
    text = text.replace("чувашская республика-чувашия", "чувашская республика")
    text = text.replace("республика удмуртская", "удмуртская республика")
    return ", ".join(sorted(part.strip() for part in text.split(",")))


def mts_rows(raw: bytes) -> list[tuple[int, int, str]]:
    text = raw.decode("utf-8")
    cells = [" ".join(html.unescape(re.sub(r"<[^>]+>", " ", cell)).split()) for cell in re.findall(r"<t[dh][^>]*>(.*?)</t[dh]>", text, re.S | re.I)]
    if cells[:6] != ["АВС/ DEF", "От", "До", "Емкость", "Оператор", "Регион"] or (len(cells) - 6) % 6:
        raise ValueError("not the DEF-9xx extract table")
    rows = []
    for at in range(6, len(cells), 6):
        code, start, end, _size, _operator, region = cells[at : at + 6]
        rows.append((int(code + start), int(code + end), region))
    rows.sort()
    return rows


def compare_with_mts(rows: list[tuple[int, int, str]], location: str) -> None:
    try:
        raw = Path(location).read_bytes() if Path(location).exists() else fetch(location)
        old = mts_rows(raw)
    except (OSError, ValueError) as error:
        print(f"Skipped the 2019 MTS comparison: {error}")
        return
    starts = [start for start, _, _ in rows]
    same_numbers = shared_numbers = same_ranges = shared_ranges = 0
    for first, last, old_region in old:
        position = max(bisect.bisect_right(starts, first) - 1, 0)
        overlap = agreeing = 0
        while position < len(rows) and rows[position][0] <= last:
            start, end, region = rows[position]
            count = min(end, last) - max(start, first) + 1
            if count > 0:
                overlap += count
                if comparable(region) == comparable(old_region):
                    agreeing += count
            position += 1
        if overlap:
            shared_ranges += 1
            shared_numbers += overlap
            same_numbers += agreeing
            same_ranges += agreeing == overlap
    print(
        f"2019 MTS extract: {len(old):,} ranges, {shared_ranges:,} overlap the register of {REGISTER_DATE}. "
        f"Same region for {same_ranges / shared_ranges:.2%} of those ranges and {same_numbers / shared_numbers:.2%} "
        f"of their {shared_numbers:,} numbers; the rest moved since 2019 or are named differently there."
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true", help="fail if the committed asset differs from the pinned register")
    parser.add_argument("--source", help="read the pinned mobile.ts from this file instead of fetching it")
    parser.add_argument("--mts", default=MTS_URL, help="the 2019 MTS DEF-9xx extract (file or URL) --check compares with")
    parser.add_argument("--output", default=str(OUTPUT), help="where to write the asset")
    args = parser.parse_args()

    source_rows = parse_source(read_source(args.source))
    rows = tidy(source_rows)
    expected = build(rows)
    if len(expected) > MAX_ASSET_BYTES:
        raise SystemExit(f"the asset is {len(expected):,} bytes, over the {MAX_ASSET_BYTES:,} byte budget")
    output = Path(args.output)
    summary = (
        f"{len(source_rows):,} register ranges, {len(rows):,} after joining, "
        f"{len({region for _, _, region in rows})} regions, {sum(end - start + 1 for start, end, _ in rows):,} numbers"
    )
    if args.check:
        try:
            committed = read_asset(output.read_bytes())
        except (OSError, ValueError, IndexError, zlib.error) as error:
            print(f"{output.name} can't be read: {error}")
            return 1
        if committed != (source_tag(), rows):
            print(f"{output.name} differs from {SOURCE_PROJECT}@{SOURCE_COMMIT[:12]} (register {REGISTER_DATE})")
            return 1
        print(f"{output.name} matches {SOURCE_PROJECT}@{SOURCE_COMMIT[:12]} (register {REGISTER_DATE}): {summary}.")
        compare_with_mts(rows, args.mts)
        return 0
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(expected)
    print(f"Wrote {output.name} ({len(expected):,} bytes): {summary}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

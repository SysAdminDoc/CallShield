"""Generate the offline number place and carrier asset.

libphonenumber's geocoder names the place a number range belongs to (a city,
a region, or for mobile ranges in some countries the province), and its
carrier table names the operator a range was first given to. This packs both,
in English plus Russian where phonenumbers has it, into
app/src/main/assets/number_geodata.bin so the app can say where a caller is
from without any network.

The data is Google's libphonenumber (https://github.com/google/libphonenumber,
Apache License 2.0), read through David Drysdale's phonenumbers port
(https://github.com/daviddrysdale/python-phonenumbers).

A ported number keeps its range's carrier here, which is why the app calls it
the original carrier.

Layout (all integers big-endian, "varint" is unsigned LEB128):

    "CSGD"  magic
    u8      format version (1)
    u8 + ascii  phonenumbers version
    u8      language count, then per language u8 + ascii ("en", "ru")
    u16     chunk count
    per chunk: u16 calling code, u32 offset from the start of the file,
               u32 compressed length
    chunks, each a zlib stream holding:
        varint string count, then per string varint length + UTF-8
        two tables, geocoder then carrier, each:
            varint group count, then per group (one per prefix length):
                u8 prefix length (digits after the calling code)
                varint entry count
                entry count varints: prefix value minus the previous one,
                    values ascending (the first is the value itself)
                per language, entry count varints: string index + 1, or 0
                    when that language has no name for the prefix

A lookup takes the longest prefix that has a name in the wanted language or
in English, the way phonenumbers' own geocoder does. --check regenerates the
asset and fails when its content differs from the committed one.
"""

from __future__ import annotations

import argparse
import struct
import sys
import zlib
from collections import Counter, defaultdict
from pathlib import Path

import phonenumbers
from phonenumbers.carrierdata import CARRIER_DATA
from phonenumbers.geodata import GEOCODE_DATA

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "app/src/main/assets/number_geodata.bin"
PHONENUMBERS_VERSION = "9.0.42"
MAGIC = b"CSGD"
FORMAT_VERSION = 1
LANGUAGES = ("en", "ru")
TABLES = (GEOCODE_DATA, CARRIER_DATA)
MAX_PREFIX_DIGITS = 9


def calling_code_of(prefix: str) -> str | None:
    """The calling code [prefix] starts with. Calling codes are prefix-free."""
    for length in (1, 2, 3):
        code = prefix[:length]
        if len(code) == length and int(code) in phonenumbers.COUNTRY_CODE_TO_REGION_CODE:
            return code
    return None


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


def collect() -> dict[str, list[dict[str, dict[str, str]]]]:
    """Per calling code, per table: national prefix -> {language: name}."""
    chunks: dict[str, list[dict[str, dict[str, str]]]] = defaultdict(lambda: [{} for _ in TABLES])
    for table_index, table in enumerate(TABLES):
        for prefix, names in table.items():
            kept = {language: names[language] for language in LANGUAGES if names.get(language)}
            if not kept:
                continue
            code = calling_code_of(prefix)
            national = prefix[len(code) :] if code else ""
            if not code or not national:
                raise SystemExit(f"prefix {prefix} has no calling code and national part")
            chunks[code][table_index][national] = kept
    return chunks


def chunk_payload(tables: list[dict[str, dict[str, str]]]) -> bytes:
    counts: Counter[str] = Counter()
    for table in tables:
        for names in table.values():
            counts.update(names.values())
    strings = sorted(counts, key=lambda name: (-counts[name], name))
    index = {name: position for position, name in enumerate(strings)}

    out = bytearray(varint(len(strings)))
    for name in strings:
        encoded = name.encode("utf-8")
        out += varint(len(encoded)) + encoded
    for table in tables:
        groups: dict[int, list[str]] = defaultdict(list)
        for national in table:
            groups[len(national)].append(national)
        out += varint(len(groups))
        for length in sorted(groups):
            if length > MAX_PREFIX_DIGITS:
                # The app reads each prefix as a 32-bit Int.
                raise SystemExit(f"a {length}-digit national prefix won't fit the app's reader")
            prefixes = sorted(groups[length], key=int)
            out += struct.pack(">B", length) + varint(len(prefixes))
            previous = 0
            for national in prefixes:
                value = int(national)
                out += varint(value - previous)
                previous = value
            for language in LANGUAGES:
                for national in prefixes:
                    name = table[national].get(language)
                    out += varint(index[name] + 1 if name is not None else 0)
    return bytes(out)


def header(codes: list[str], lengths: list[int]) -> bytes:
    out = bytearray(MAGIC)
    out += struct.pack(">B", FORMAT_VERSION)
    version = phonenumbers.__version__.encode("ascii")
    out += struct.pack(">B", len(version)) + version
    out += struct.pack(">B", len(LANGUAGES))
    for language in LANGUAGES:
        out += struct.pack(">B", len(language)) + language.encode("ascii")
    out += struct.pack(">H", len(codes))
    offset = len(out) + len(codes) * 10
    for code, length in zip(codes, lengths):
        out += struct.pack(">HII", int(code), offset, length)
        offset += length
    return bytes(out)


def generate() -> bytes:
    if phonenumbers.__version__ != PHONENUMBERS_VERSION:
        raise SystemExit(f"phonenumbers {phonenumbers.__version__} is installed; the asset is pinned to {PHONENUMBERS_VERSION}")
    chunks = collect()
    codes = sorted(chunks, key=int)
    compressed = [zlib.compress(chunk_payload(chunks[code]), 9) for code in codes]
    return header(codes, [len(blob) for blob in compressed]) + b"".join(compressed)


class Reader:
    """Reads the asset the way the app does, for --check and the tests."""

    def __init__(self, blob: bytes):
        self.blob = blob
        if blob[:4] != MAGIC or blob[4] != FORMAT_VERSION:
            raise ValueError("not a number geodata asset")
        position = 5
        version_length = blob[position]
        self.version = blob[position + 1 : position + 1 + version_length].decode("ascii")
        position += 1 + version_length
        self.languages = []
        for _ in range(blob[position]):
            position += 1
            length = blob[position]
            self.languages.append(blob[position + 1 : position + 1 + length].decode("ascii"))
            position += length
        position += 1
        (count,) = struct.unpack_from(">H", blob, position)
        position += 2
        self.index: dict[str, tuple[int, int]] = {}
        for _ in range(count):
            code, offset, length = struct.unpack_from(">HII", blob, position)
            self.index[str(code)] = (offset, length)
            position += 10
        self._chunks: dict[str, list[dict[int, dict[int, list[str | None]]]]] = {}

    def payload(self, code: str) -> bytes:
        offset, length = self.index[code]
        return zlib.decompress(self.blob[offset : offset + length])

    def chunk(self, code: str):
        if code in self._chunks:
            return self._chunks[code]
        data = self.payload(code)
        position = 0

        def read_varint() -> int:
            nonlocal position
            value = 0
            shift = 0
            while True:
                byte = data[position]
                position += 1
                value |= (byte & 0x7F) << shift
                if byte < 0x80:
                    return value
                shift += 7

        strings = []
        for _ in range(read_varint()):
            length = read_varint()
            strings.append(data[position : position + length].decode("utf-8"))
            position += length
        tables = []
        for _ in TABLES:
            groups: dict[int, dict[int, list[str | None]]] = {}
            for _ in range(read_varint()):
                length = data[position]
                position += 1
                count = read_varint()
                values = []
                value = 0
                for _ in range(count):
                    value += read_varint()
                    values.append(value)
                names: dict[int, list[str | None]] = {value: [] for value in values}
                for _ in self.languages:
                    for value in values:
                        string_index = read_varint()
                        names[value].append(strings[string_index - 1] if string_index else None)
                groups[length] = names
            tables.append(groups)
        if position != len(data):
            raise ValueError(f"chunk {code} has {len(data) - position} trailing bytes")
        self._chunks[code] = tables
        return tables

    def lookup(self, e164_digits: str, table: int, language: str) -> str | None:
        """The name for the longest prefix of [e164_digits] with one in [language] or English."""
        code = calling_code_of(e164_digits)
        if code is None or code not in self.index:
            return None
        national = e164_digits[len(code) :]
        groups = self.chunk(code)[table]
        wanted = self.languages.index(language) if language in self.languages else None
        english = self.languages.index("en")
        for length in sorted(groups, reverse=True):
            if length > len(national):
                continue
            names = groups[length].get(int(national[:length]))
            if names is None:
                continue
            name = (names[wanted] if wanted is not None else None) or names[english]
            if name is not None:
                return name
        return None


def same_content(left: bytes, right: bytes) -> bool:
    """Equal header and equal chunk payloads; zlib builds may compress the same bytes differently."""
    try:
        a, b = Reader(left), Reader(right)
    except (ValueError, IndexError):
        return False
    if (a.version, a.languages, list(a.index)) != (b.version, b.languages, list(b.index)):
        return False
    try:
        return all(a.payload(code) == b.payload(code) for code in a.index)
    except zlib.error:
        return False


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true", help="Fail if the committed asset differs")
    args = parser.parse_args()
    expected = generate()
    if args.check:
        if not OUTPUT.exists() or not same_content(OUTPUT.read_bytes(), expected):
            print(f"{OUTPUT.name} differs from phonenumbers {PHONENUMBERS_VERSION}")
            return 1
        print(f"{OUTPUT.name} matches phonenumbers {PHONENUMBERS_VERSION}.")
        return 0
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_bytes(expected)
    print(f"Wrote {OUTPUT.relative_to(ROOT).as_posix()} ({len(expected)} bytes, {len(Reader(expected).index)} calling codes).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

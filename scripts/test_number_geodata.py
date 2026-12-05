#!/usr/bin/env python3
"""Regression tests for the offline number place and carrier asset."""

import importlib.util
import random
import sys
from pathlib import Path

import phonenumbers
from phonenumbers import PhoneNumber
from phonenumbers.carrierdata import CARRIER_DATA, CARRIER_LONGEST_PREFIX
from phonenumbers.geodata import GEOCODE_DATA, GEOCODE_LONGEST_PREFIX
from phonenumbers.prefix import _prefix_description_for_number

ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = ROOT / "scripts"
SEED = 20261205
SAMPLE = 4000


def load_generator():
    spec = importlib.util.spec_from_file_location("generate_number_geodata_test", SCRIPTS_DIR / "generate_number_geodata.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


GENERATOR = load_generator()
READER = GENERATOR.Reader(GENERATOR.OUTPUT.read_bytes())
TABLES = ((GEOCODE_DATA, GEOCODE_LONGEST_PREFIX), (CARRIER_DATA, CARRIER_LONGEST_PREFIX))


def number_for(e164_digits: str) -> PhoneNumber:
    code = GENERATOR.calling_code_of(e164_digits)
    national = e164_digits[len(code) :]
    numobj = PhoneNumber(country_code=int(code), national_number=int(national))
    zeros = len(national) - len(national.lstrip("0"))
    if zeros:
        numobj.italian_leading_zero = True
        if zeros > 1:
            numobj.number_of_leading_zeros = zeros
    return numobj


def phonenumbers_answer(e164_digits: str, table: int, language: str) -> str | None:
    data, longest = TABLES[table]
    return _prefix_description_for_number(data, longest, number_for(e164_digits), language) or None


def sample_numbers(rng: random.Random, table: int) -> list[str]:
    """Numbers under sampled prefixes (a few digits past each), plus random ones that may have no data."""
    data = TABLES[table][0]
    prefixes = sorted(data)
    numbers = []
    for prefix in rng.sample(prefixes, SAMPLE):
        if not GENERATOR.calling_code_of(prefix):
            continue
        tail = "".join(rng.choice("0123456789") for _ in range(rng.randint(0, 5)))
        numbers.append(prefix + tail)
    codes = sorted(str(code) for code in phonenumbers.COUNTRY_CODE_TO_REGION_CODE)
    for _ in range(SAMPLE // 4):
        code = rng.choice(codes)
        numbers.append(code + "".join(rng.choice("0123456789") for _ in range(rng.randint(4, 10))))
    return numbers


def test_sampled_lookups_match_phonenumbers():
    rng = random.Random(SEED)
    for table in (0, 1):
        checked = 0
        for digits in sample_numbers(rng, table):
            for language in ("en", "ru"):
                expected = phonenumbers_answer(digits, table, language)
                actual = READER.lookup(digits, table, language)
                assert actual == expected, f"table {table} +{digits} {language}: asset {actual!r}, phonenumbers {expected!r}"
                checked += 1
        assert checked > SAMPLE, checked


def test_every_russian_name_survives():
    for table, (data, _) in enumerate(TABLES):
        for prefix, names in data.items():
            if "ru" in names:
                assert READER.lookup(prefix, table, "ru") == names["ru"], prefix


def test_known_places_and_carriers():
    assert READER.lookup("74951234567", 0, "en") == "Moscow"
    assert READER.lookup("74951234567", 0, "ru") == "Московская обл."
    assert READER.lookup("78619913378", 0, "en") == "Krasnodar Territory"
    assert READER.lookup("79031234567", 1, "en") == "Beeline"
    assert READER.lookup("79031234567", 1, "ru") == "Билайн"
    assert READER.lookup("442079460018", 0, "en") == "London"
    # No Russian name for London: English stands in, as in phonenumbers.
    assert READER.lookup("442079460018", 0, "ru") == "London"
    # A language the asset doesn't carry reads English.
    assert READER.lookup("442079460018", 0, "es") == "London"
    assert READER.lookup("12012001234", 0, "en") == "Jersey City, NJ"
    assert READER.lookup("80012345678", 0, "en") is None


def test_only_english_and_russian_are_packed():
    assert READER.languages == ["en", "ru"]
    assert READER.version == GENERATOR.PHONENUMBERS_VERSION


def test_committed_asset_matches_the_generator():
    assert GENERATOR.same_content(GENERATOR.OUTPUT.read_bytes(), GENERATOR.generate())
    assert not GENERATOR.same_content(GENERATOR.OUTPUT.read_bytes(), GENERATOR.generate()[:-1] + b"\x00")


def main():
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    test_sampled_lookups_match_phonenumbers()
    test_every_russian_name_survives()
    test_known_places_and_carriers()
    test_only_english_and_russian_are_packed()
    test_committed_asset_matches_the_generator()
    print("number geodata tests: OK")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Regression tests for Senior care's built-in attention sounds."""

import importlib.util
import math
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = ROOT / "scripts"
WINDOW = 1024
MAX_TOTAL_BYTES = 600 * 1024


def load_generator():
    spec = importlib.util.spec_from_file_location("generate_attention_sounds_test", SCRIPTS_DIR / "generate_attention_sounds.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


GENERATOR = load_generator()
RENDERED = {name: GENERATOR.render(name) for name in GENERATOR.SOUNDS}


def power_by_frequency(samples: list[float]) -> dict[float, float]:
    """Plain DFT of the loudest window, Hann weighted: frequency to power."""
    starts = range(0, len(samples) - WINDOW, WINDOW)
    start = max(starts, key=lambda at: sum(value * value for value in samples[at : at + WINDOW]))
    window = [value * (0.5 - 0.5 * math.cos(2 * math.pi * index / WINDOW)) for index, value in enumerate(samples[start : start + WINDOW])]
    cosines = [math.cos(2 * math.pi * index / WINDOW) for index in range(WINDOW)]
    sines = [math.sin(2 * math.pi * index / WINDOW) for index in range(WINDOW)]
    power = {}
    for step in range(WINDOW // 2):
        real = sum(value * cosines[step * index % WINDOW] for index, value in enumerate(window))
        imaginary = sum(value * sines[step * index % WINDOW] for index, value in enumerate(window))
        power[step * GENERATOR.RATE / WINDOW] = real * real + imaginary * imaginary
    return power


def test_there_are_five() -> None:
    assert len(RENDERED) == 5, sorted(RENDERED)


def test_length() -> None:
    for name, samples in RENDERED.items():
        seconds = len(samples) / GENERATOR.RATE
        assert 2.0 <= seconds <= 4.0, f"{name} lasts {seconds:.2f} s"


def test_peak_is_loud_without_clipping() -> None:
    for name, samples in RENDERED.items():
        peak = 20 * math.log10(max(abs(value) for value in samples))
        assert -1.2 <= peak <= -0.8, f"{name} peaks at {peak:.2f} dBFS"


def test_starts_sharply_and_ends_in_silence() -> None:
    for name, samples in RENDERED.items():
        early = max(abs(value) for value in samples[: int(0.02 * GENERATOR.RATE)])
        assert early > 0.5, f"{name} starts softly ({early:.2f})"
        assert abs(samples[-1]) < 1e-9, f"{name} ends on {samples[-1]}, which clicks"


def test_most_energy_sits_where_it_carries() -> None:
    for name, samples in RENDERED.items():
        power = power_by_frequency(samples)
        share = sum(value for freq, value in power.items() if 1000 <= freq <= 3000) / sum(power.values())
        assert share >= 0.6, f"{name} has {share:.0%} of its energy between 1000 and 3000 Hz"


def test_same_samples_every_time() -> None:
    name = "attention_sonar"
    assert GENERATOR.render(name) == RENDERED[name]


def test_shipped_files_are_there_and_small() -> None:
    files = [GENERATOR.OUTPUT_DIR / f"{name}.ogg" for name in RENDERED]
    missing = [path.name for path in files if not path.is_file()]
    assert not missing, f"missing {missing}"
    for path in files:
        assert path.read_bytes()[:4] == b"OggS", f"{path.name} isn't an OGG file"
    total = sum(path.stat().st_size for path in files)
    assert total < MAX_TOTAL_BYTES, f"the five sounds take {total} bytes"


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    tests = [value for name, value in sorted(globals().items()) if name.startswith("test_") and callable(value)]
    for test in tests:
        test()
        print(f"ok {test.__name__}")
    print(f"{len(tests)} attention sound tests passed")


if __name__ == "__main__":
    main()

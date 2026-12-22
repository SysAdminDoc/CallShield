#!/usr/bin/env python3
"""Synthesize Senior care's built-in attention sounds (#53).

Every sound is worked out from sine waves here: no recording, no sample and no
download goes in, so the files carry nobody else's rights. Two runs give the
same samples.

What makes a sound easy to notice through a wall or with some hearing loss is
the same for all five: most of the energy sits between 1000 and 3000 Hz, each
hit starts sharply, and the pauses between hits are uneven so the ear doesn't
tune them out.

The app ships them as OGG Vorbis in app/src/main/res/raw, encoded by ffmpeg
(libvorbis). The WAV beside it exists only while encoding.

Usage:
    py -3.11 scripts/generate_attention_sounds.py
    py -3.11 scripts/generate_attention_sounds.py --wav-dir some/folder   # keep WAVs to listen to
"""

from __future__ import annotations

import argparse
import math
import shutil
import struct
import subprocess
import sys
import tempfile
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUTPUT_DIR = ROOT / "app" / "src" / "main" / "res" / "raw"
RATE = 22_050
PEAK = 10 ** (-1 / 20)
"""About -1 dBFS: loud, with room left for the encoder's overshoot."""
FADE_SECONDS = 0.008
ATTACK_SECONDS = 0.002
VORBIS_QUALITY = "5"
FULL_SCALE = 32_767


def silence(seconds: float) -> list[float]:
    return [0.0] * int(round(seconds * RATE))


def add(track: list[float], at: float, sound: list[float]) -> None:
    """Mix [sound] into [track] from [at] seconds; anything past the end is dropped."""
    start = int(round(at * RATE))
    for index, value in enumerate(sound):
        if start + index >= len(track):
            break
        track[start + index] += value


def attack(index: int) -> float:
    return min(1.0, index / (ATTACK_SECONDS * RATE))


def strike(partials: list[tuple[float, float, float]], seconds: float) -> list[float]:
    """One struck note: (frequency, level, decay seconds) for each partial."""
    out = []
    for index in range(int(seconds * RATE)):
        t = index / RATE
        out.append(attack(index) * sum(level * math.exp(-t / decay) * math.sin(2 * math.pi * freq * t) for freq, level, decay in partials))
    return out


def held(partials: list[tuple[float, float]], seconds: float, release: float = 0.012) -> list[float]:
    """One held note with a sharp start and a short release: (frequency, level) for each partial."""
    count = int(seconds * RATE)
    tail = max(1, int(release * RATE))
    out = []
    for index in range(count):
        t = index / RATE
        gain = attack(index) * min(1.0, (count - index) / tail)
        out.append(gain * sum(level * math.sin(2 * math.pi * freq * t) for freq, level in partials))
    return out


def twin_bell() -> list[float]:
    """An old twin-bell alarm clock: two bells hit in turn, in short uneven bursts."""
    # Bell partials aren't whole multiples of the first, which is what makes it metal.
    low = [(1180.0, 1.0, 0.10), (1953.0, 0.8, 0.07), (2689.0, 0.55, 0.05), (3890.0, 0.2, 0.03)]
    high = [(1390.0, 1.0, 0.09), (2264.0, 0.8, 0.06), (2871.0, 0.5, 0.045), (4310.0, 0.18, 0.025)]
    track = silence(3.2)
    at = 0.0
    for hits, rest in ((10, 0.22), (8, 0.36), (12, 0.0)):
        for hit in range(hits):
            add(track, at, strike(low if hit % 2 == 0 else high, 0.26))
            at += 0.066
        at += rest
    return track


def horn() -> list[float]:
    """A small horn: short and long blasts thick with harmonics."""
    # Two reeds a third apart. The low notes stay quiet and the harmonics carry it.
    partials = []
    for base in (392.0, 494.0):
        for harmonic in range(1, 9):
            freq = base * harmonic
            level = 1.0 if 1000 <= freq <= 3000 else 0.35
            partials.append((freq, level / math.sqrt(harmonic)))
    track = silence(3.0)
    for at, seconds in ((0.0, 0.18), (0.30, 0.18), (0.72, 0.62), (1.62, 0.18), (1.90, 0.18), (2.20, 0.18)):
        add(track, at, held(partials, seconds))
    return track


def sonar() -> list[float]:
    """Pings with silence between them, each with a faint echo."""
    track = silence(3.6)
    for at, freq in ((0.0, 1500.0), (0.55, 2100.0), (1.45, 1500.0), (1.85, 2100.0), (2.75, 2500.0)):
        ping = [(freq, 1.0, 0.13), (freq * 1.004, 0.4, 0.13), (freq * 2, 0.08, 0.05)]
        add(track, at, strike(ping, 0.6))
        add(track, at + 0.19, [value * 0.18 for value in strike(ping, 0.4)])
    return track


def caution_chime() -> list[float]:
    """The two-strike chime of a cockpit caution, three times with uneven rests."""
    first = [(1320.0, 1.0, 0.22), (2640.0, 0.5, 0.14), (3960.0, 0.12, 0.07)]
    second = [(1056.0, 1.0, 0.28), (2112.0, 0.6, 0.18), (3168.0, 0.15, 0.08)]
    track = silence(3.8)
    for at in (0.0, 1.0, 2.35):
        add(track, at, strike(first, 0.9))
        add(track, at + 0.24, strike(second, 1.1))
    return track


def two_tone() -> list[float]:
    """Two notes trading places, the European siren way, in groups of uneven length."""
    # The 800 Hz note leans on its second and third harmonics, which sit in the band that carries.
    low = [(800.0, 0.55), (1600.0, 0.8), (2400.0, 0.5)]
    high = [(1500.0, 1.0), (3000.0, 0.25)]
    track = silence(3.4)
    at = 0.0
    for swaps, length, rest in ((4, 0.17, 0.24), (6, 0.12, 0.38), (4, 0.22, 0.0)):
        for swap in range(swaps):
            add(track, at, held(low if swap % 2 == 0 else high, length))
            at += length
        at += rest
    return track


SOUNDS = {
    "attention_twin_bell": twin_bell,
    "attention_horn": horn,
    "attention_sonar": sonar,
    "attention_caution_chime": caution_chime,
    "attention_two_tone": two_tone,
}


def render(name: str) -> list[float]:
    """The finished samples for [name], from -1 to 1: even level, peak at [PEAK], the end faded."""
    raw = SOUNDS[name]()
    top = max(abs(value) for value in raw)
    # A gentle bend lifts the quieter parts toward the peak, so the sound is louder at the same top.
    bent = [math.tanh(1.6 * value / top) for value in raw]
    top = max(abs(value) for value in bent)
    out = [value / top * PEAK for value in bent]
    fade = int(FADE_SECONDS * RATE)
    for index in range(fade):
        out[-1 - index] *= index / fade
    return out


def write_wav(path: Path, samples: list[float]) -> None:
    with wave.open(str(path), "wb") as target:
        target.setnchannels(1)
        target.setsampwidth(2)
        target.setframerate(RATE)
        target.writeframes(b"".join(struct.pack("<h", round(value * FULL_SCALE)) for value in samples))


def encode(ffmpeg: str, source: Path, target: Path) -> None:
    subprocess.run(
        [
            ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(source),
            "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact",
            "-c:a", "libvorbis", "-q:a", VORBIS_QUALITY, str(target),
        ],
        check=True,
    )


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--wav-dir", type=Path, help="also keep the WAV files here")
    parser.add_argument("--output", type=Path, default=OUTPUT_DIR)
    args = parser.parse_args()
    ffmpeg = shutil.which("ffmpeg")
    if ffmpeg is None:
        print("ffmpeg (with libvorbis) isn't on PATH", file=sys.stderr)
        return 1
    args.output.mkdir(parents=True, exist_ok=True)
    if args.wav_dir:
        args.wav_dir.mkdir(parents=True, exist_ok=True)
    total = 0
    with tempfile.TemporaryDirectory() as scratch:
        for name in SOUNDS:
            samples = render(name)
            wav = (args.wav_dir or Path(scratch)) / f"{name}.wav"
            write_wav(wav, samples)
            target = args.output / f"{name}.ogg"
            encode(ffmpeg, wav, target)
            total += target.stat().st_size
            print(f"{target.name}: {len(samples) / RATE:.1f} s, {target.stat().st_size} bytes")
    print(f"Total: {total} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())

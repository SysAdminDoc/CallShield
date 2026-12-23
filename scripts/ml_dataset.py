#!/usr/bin/env python3
"""What the on-device number model is trained, tuned and judged on.

The v3 model drew its clean numbers from 20 area codes and its spam numbers
from every database row, so it learned the area code and nothing else held it
to a false-alarm rate. These are the rules that replace that:

  * Spam: rows the FTC and the FCC both hold complaints about, under the same
    corroboration rule the importer uses for new rows. A row an app user ever
    reported stays out, and so does a published customer-service line, which
    both agencies list because spoofed calls show it.
  * Clean: random valid North American numbers, every area code in service
    equally likely, plus the reviewed legitimate numbers below.
  * Each number belongs to one split for good, picked by its hash. A database
    update or another seed never moves a number between splits, and the test
    split is only for judging a finished model.
  * A model may flag at most RANDOM_FLAG_BUDGET of the random numbers and
    LEGITIMATE_FLAG_BUDGET of the reviewed ones.
"""

from __future__ import annotations

import bisect
import hashlib
import json
import math
import random
from collections.abc import Callable, Iterable, Mapping
from dataclasses import dataclass
from pathlib import Path

from import_all_sources import complaint_is_corroborated
from probe_live_sources import BUSINESS_LINES
from train_spam_model import TOLL_FREE_PREFIXES, is_scoreable, load_all_valid_nanp_npas

RANDOM_FLAG_BUDGET = 0.005
LEGITIMATE_FLAG_BUDGET = 0.01

# Upper bounds, in percent, of each split's share of the hash space.
SPLIT_BOUNDS = (("train", 50), ("validation", 70), ("test", 100))
SPLITS = tuple(name for name, _ in SPLIT_BOUNDS)
SPLIT_SALT = "callshield-ml-split-1:"

COMPLAINT_SOURCES = frozenset({"ftc_complaints", "fcc_complaints"})
COMMUNITY_SOURCES = frozenset({"community", "community_reports"})

# Ordinary numbers the model once flagged for their area code alone, the same
# ones SpamMLAreaCodeGuardTest.kt holds the app to. The first is the toll-free
# order-status sender from discussion #9. The last is Protection test's clean
# sample.
ORDINARY_NUMBERS = (
    "+18337214963",
    "+18002753318",
    "+18884617205",
    "+18774306291",
    "+18665123847",
    "+18553908172",
    "+18447261935",
    "+14157340123",
    "+16467218830",
    "+19172064518",
    "+12133847291",
    "+14048216637",
    "+17138402916",
    "+12125551234",
)


def reviewed_legitimate() -> tuple[str, ...]:
    """The published customer-service lines and the ordinary numbers above."""
    return tuple(dict.fromkeys(BUSINESS_LINES + ORDINARY_NUMBERS))


def split_of(number: str) -> str:
    """The one split [number] belongs to, whatever the database holds today."""
    bucket = int(hashlib.sha256((SPLIT_SALT + number).encode("utf-8")).hexdigest()[:8], 16) % 100
    for name, bound in SPLIT_BOUNDS:
        if bucket < bound:
            return name
    raise AssertionError("SPLIT_BOUNDS must end at 100")


def in_split(numbers: Iterable[str], split: str) -> list[str]:
    return [number for number in numbers if split_of(number) == split]


def is_corroborated_spam(row: Mapping) -> bool:
    """Both complaint agencies hold evidence, one of them for the caller ID and
    not every record says the number was spoofed. The database's own snapshot
    (`github_database`) isn't a second source, and a row an app user reported
    doesn't count at all."""
    evidence = [item for item in row.get("evidence") or [] if isinstance(item, dict)]
    source_ids = {item.get("source_id") for item in evidence}
    if COMMUNITY_SOURCES & (source_ids | set(row.get("sources") or [])):
        return False
    return COMPLAINT_SOURCES <= source_ids and complaint_is_corroborated(row)


def corroborated_spam(rows: Iterable[Mapping]) -> list[str]:
    """The numbers of [rows] the model may learn or be judged on as spam."""
    legitimate = set(reviewed_legitimate())
    return sorted(
        {
            row["number"]
            for row in rows
            if row.get("number")
            and row["number"] not in legitimate
            and is_scoreable(row["number"])
            and is_corroborated_spam(row)
        }
    )


def random_valid_numbers(split: str, count: int, exclude: set[str], seed: int = 20261222) -> list[str]:
    """[count] different valid numbers of [split], every area code in service
    equally likely, none of them in [exclude].

    An exchange runs 200 to 999 without the N11 service codes, and a line
    number runs 0000 to 9999. The v3 negatives stopped at exchange 899 and left
    out 0000 and 9999, so a round number could only ever look like spam.
    """
    area_codes = load_all_valid_nanp_npas()
    rng = random.Random(f"{seed}:{split}")
    numbers: dict[str, None] = {}
    while len(numbers) < count:
        exchange = rng.randint(200, 999)
        if exchange % 100 == 11:
            continue
        number = f"+1{rng.choice(area_codes)}{exchange}{rng.randint(0, 9999):04d}"
        if number not in exclude and split_of(number) == split:
            numbers[number] = None
    return list(numbers)


def load_database(path: Path) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def share_interval(flagged: int, total: int, z: float = 1.96) -> tuple[float, float]:
    """The 95% Wilson interval of a share."""
    if total == 0:
        return 0.0, 1.0
    share = flagged / total
    center = share + z * z / (2 * total)
    spread = z * math.sqrt(share * (1 - share) / total + z * z / (4 * total * total))
    scale = 1 + z * z / total
    return max(0.0, (center - spread) / scale), min(1.0, (center + spread) / scale)


class CleanScores:
    """Scores of one clean group and the share of it a threshold may flag. With
    [interval] the top of the share's 95% interval has to fit too, which only a
    large group can prove."""

    def __init__(self, scores: Iterable[float], budget: float, interval: bool):
        self.scores = sorted(scores)
        self.budget = budget
        self.interval = interval

    def allows(self, threshold: float) -> bool:
        total = len(self.scores)
        if total == 0:
            return True
        flagged = total - bisect.bisect_left(self.scores, threshold)
        share = share_interval(flagged, total)[1] if self.interval else flagged / total
        return share <= self.budget


def threshold_at_budget(groups: list[CleanScores], decimals: int = 6) -> float:
    """The lowest threshold that keeps every clean group inside its budget.

    Lower always catches more, so this is also the best recall the budget
    allows. Rounded up to the [decimals] the model file keeps, as
    calibrate_threshold does.
    """
    scale = 10**decimals
    candidates = sorted({math.ceil(score * scale) / scale for group in groups for score in set(group.scores)}, reverse=True)
    # Above every score seen, for a model whose top score already flags too many.
    best = candidates[0] + 1 / scale
    for threshold in candidates:
        if not all(group.allows(threshold) for group in groups):
            break
        best = threshold
    return best


# How a threshold is picked. The budget alone lets a model spend it all on
# toll-free numbers: they're 7 of 460 area codes, so a model can flag one in ten
# of them and still show 0.15% overall. 57 of the 64 reviewed numbers are
# toll-free, too few to see a rate like that, so the guarded rule holds random
# toll-free numbers to the reviewed numbers' 1% as well.
THRESHOLD_RULES = ("budget", "budget_and_toll_free_guard")


def is_toll_free(number: str) -> bool:
    return number[2:5] in TOLL_FREE_PREFIXES


def pick_threshold(score: Callable[[str], float], clean_random: list[str], legitimate: list[str], rule: str) -> float:
    random_scores = [score(number) for number in clean_random]
    groups = [
        CleanScores(random_scores, RANDOM_FLAG_BUDGET, interval=True),
        CleanScores([score(number) for number in legitimate], LEGITIMATE_FLAG_BUDGET, interval=False),
    ]
    if rule == "budget_and_toll_free_guard":
        toll_free = [value for number, value in zip(clean_random, random_scores) if is_toll_free(number)]
        groups.append(CleanScores(toll_free, LEGITIMATE_FLAG_BUDGET, interval=True))
    return threshold_at_budget(groups)


@dataclass(frozen=True)
class SplitRows:
    """Everything of one split a model is tuned or judged on."""

    spam: list[str]
    random: list[str]
    legitimate: list[str]


def split_rows(database: Mapping, split: str, random_count: int) -> SplitRows:
    rows = database["numbers"]
    legitimate = reviewed_legitimate()
    exclude = {row["number"] for row in rows} | set(legitimate)
    return SplitRows(
        spam=in_split(corroborated_spam(rows), split),
        random=random_valid_numbers(split, random_count, exclude),
        legitimate=in_split(legitimate, split),
    )

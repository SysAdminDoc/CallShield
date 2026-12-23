#!/usr/bin/env python3
"""Train candidates for the next on-device number model at a false-alarm budget.

The rows, splits and budget are in ml_dataset.py. Three kinds of candidate, all
on the 20-feature contract the app already reads:

  no_gate     all 20 features, scored once
  gate        all 20 features, scored the way the app does today: again with the
              area code taken out, and the lower score stands
  area_blind  the area-code features held at 0 in training, so the trees can't
              split on them and the app wouldn't need its second pass

Tree depth and the weight of the reviewed numbers are picked for each kind and
each threshold rule by cross-validation inside the train and validation splits.
The winner is fitted on the train split alone and gets its threshold on the
validation split. The test split stays unread here: `evaluate_model.py
--at-budget` judges the files this writes.

Spam and clean rows weigh the same in total, so a score still reads as a
percentage the app can show.

These are candidates, not something to publish. One that beats the shipped
model also needs logistic fallback weights, new golden vectors in
ml_feature_fixtures.json and a signature.

Measured 2026-12-22 on database version 73 (ml_v4_comparison.json): no candidate
caught any of the 140 held-out spam rows, and v3 with the gate caught one, so v3
and its gate stayed. What sets these spam rows apart is that more than half are
toll-free. The digits after the area code look like anyone's, and a model that
isn't allowed to flag a number for its area code has little else to go on.

STIR/SHAKEN attestation can't be tried as an input yet: no source of labeled
numbers records how a call was attested.

Usage:
    python train_budgeted_model.py --output-dir build/ml
    python evaluate_model.py --at-budget data/spam_model_weights.json build/ml/*.json
"""

from __future__ import annotations

import argparse
import itertools
import math
import sys
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
from sklearn.ensemble import GradientBoostingClassifier

from evaluate_model import AREA_CODE_FEATURES, NumberScorer, feature_vector
from ml_dataset import THRESHOLD_RULES, SplitRows, load_database, pick_threshold, split_rows
from pipeline_io import atomic_write_json
from train_spam_model import DB_FILE, FEATURE_NAMES, FEATURE_SCHEMA_VERSION, export_tree

MODEL_VERSION = 4
N_ESTIMATORS = 50
LEARNING_RATE = 0.1
TREE_DEPTHS = (2, 3, 4)
# Weight of one reviewed number against one random number.
LEGITIMATE_WEIGHTS = (1.0, 50.0)


@dataclass(frozen=True)
class Kind:
    name: str
    area_blind: bool
    area_code_gate: bool


KINDS = (
    Kind("no_gate", area_blind=False, area_code_gate=False),
    Kind("gate", area_blind=False, area_code_gate=True),
    Kind("area_blind", area_blind=True, area_code_gate=False),
)


def fit(
    spam: list[str], clean_random: list[str], legitimate: list[str], area_blind: bool, depth: int, legitimate_weight: float
) -> dict:
    """Fit one ensemble and return it in the model file's shape, without a threshold."""
    features = np.array([feature_vector(number) for number in spam + clean_random + legitimate])
    if area_blind:
        features[:, [FEATURE_NAMES.index(name) for name in AREA_CODE_FEATURES]] = 0.0
    labels = np.array([1] * len(spam) + [0] * (len(clean_random) + len(legitimate)))
    clean_weight = len(clean_random) + legitimate_weight * len(legitimate)
    weights = np.concatenate(
        [
            np.full(len(spam), clean_weight / len(spam)),
            np.ones(len(clean_random)),
            np.full(len(legitimate), legitimate_weight),
        ]
    )
    gbt = GradientBoostingClassifier(
        n_estimators=N_ESTIMATORS,
        max_depth=depth,
        learning_rate=LEARNING_RATE,
        min_samples_leaf=10,
        random_state=42,
    )
    gbt.fit(features, labels, sample_weight=weights)
    spam_prior = float(gbt.init_.class_prior_[1])
    return {
        "version": MODEL_VERSION,
        "feature_schema_version": FEATURE_SCHEMA_VERSION,
        "generated": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "model_type": "gbt",
        "n_estimators": N_ESTIMATORS,
        "learning_rate": LEARNING_RATE,
        "initial_score": round(math.log(spam_prior / (1.0 - spam_prior)), 8),
        "trees": [export_tree(stage[0]) for stage in gbt.estimators_],
        "feature_names": FEATURE_NAMES,
    }


def cross_validate(train: SplitRows, validation: SplitRows, folds: int) -> dict[tuple[str, str], tuple[int, float]]:
    """The (depth, reviewed-number weight) that catches the most left-out spam
    for each kind of candidate and threshold rule.

    Only spam and reviewed numbers are few enough to need folds. The random
    numbers keep their roles: the train split's teach, the validation split's
    set the threshold.
    """
    spam = train.spam + validation.spam
    legitimate = train.legitimate + validation.legitimate
    caught: dict[tuple[str, str, int, float], int] = {}
    for depth, weight, area_blind in itertools.product(TREE_DEPTHS, LEGITIMATE_WEIGHTS, (False, True)):
        for fold in range(folds):
            model = fit(
                [number for index, number in enumerate(spam) if index % folds != fold],
                train.random,
                [number for index, number in enumerate(legitimate) if index % folds != fold],
                area_blind,
                depth,
                weight,
            )
            left_out = [number for index, number in enumerate(spam) if index % folds == fold]
            for kind in (kind for kind in KINDS if kind.area_blind == area_blind):
                scorer = NumberScorer(model, area_code_gate=kind.area_code_gate)
                for rule in THRESHOLD_RULES:
                    threshold = pick_threshold(scorer.score, validation.random, legitimate, rule)
                    hits = sum(1 for number in left_out if scorer.score(number) >= threshold)
                    key = (kind.name, rule, depth, weight)
                    caught[key] = caught.get(key, 0) + hits

    best: dict[tuple[str, str], tuple[int, float]] = {}
    for (kind, rule), group in itertools.groupby(sorted(caught, key=lambda key: key[:2]), key=lambda key: key[:2]):
        # A tie goes to the shallower trees, then to the lighter weight.
        winner = max(group, key=lambda key: (caught[key], -key[2], -key[3]))
        best[kind, rule] = winner[2:]
    for (kind, rule, depth, weight), hits in sorted(caught.items()):
        picked = "  <- picked" if best[kind, rule] == (depth, weight) else ""
        print(f"  {kind:10s} {rule:28s} depth {depth} reviewed x{weight:<4.0f} {hits:3d} of {len(spam)}{picked}", flush=True)
    return best


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="Train budgeted candidates for the on-device number model.")
    parser.add_argument("--output-dir", type=Path, required=True, help="Where the candidates go, anywhere but data/")
    parser.add_argument("--random-train", type=int, default=50_000, help="Random clean numbers to train on")
    parser.add_argument("--random-validation", type=int, default=200_000, help="Random clean numbers to set thresholds on")
    parser.add_argument("--folds", type=int, default=5)
    args = parser.parse_args()
    data = DB_FILE.parent.resolve()
    output = args.output_dir.resolve()
    if output == data or data in output.parents:
        parser.error("--output-dir can't be inside data/, where the shipped model lives")

    database = load_database(DB_FILE)
    print(f"Database version {database.get('version')} ({database.get('updated')}), {len(database['numbers']):,} rows")
    train = split_rows(database, "train", args.random_train)
    validation = split_rows(database, "validation", args.random_validation)
    for name, rows in (("train", train), ("validation", validation)):
        print(f"  {name}: {len(rows.spam)} spam, {len(rows.random):,} random valid, {len(rows.legitimate)} reviewed legitimate")

    print(f"\nSpam caught in {args.folds}-fold cross-validation, train and validation splits:", flush=True)
    best = cross_validate(train, validation, args.folds)

    print()
    legitimate = train.legitimate + validation.legitimate
    for kind, rule in itertools.product(KINDS, THRESHOLD_RULES):
        depth, weight = best[kind.name, rule]
        model = fit(train.spam, train.random, train.legitimate, kind.area_blind, depth, weight)
        scorer = NumberScorer(model, area_code_gate=kind.area_code_gate)
        model["threshold"] = pick_threshold(scorer.score, validation.random, legitimate, rule)
        model["threshold_rule"] = rule
        model["area_code_gate"] = kind.area_code_gate
        path = args.output_dir / f"{kind.name}-{rule}.json"
        atomic_write_json(path, model)
        hits = sum(1 for number in validation.spam if scorer.score(number) >= model["threshold"])
        print(
            f"{path.name}: depth {depth}, reviewed x{weight:.0f}, threshold {model['threshold']:.6f}, "
            f"validation spam caught {hits} of {len(validation.spam)}",
            flush=True,
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

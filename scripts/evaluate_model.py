#!/usr/bin/env python3
"""
CallShield On-Device Spam Scorer — Model Evaluator

Reports precision / recall / F1 / accuracy for `data/spam_model_weights.json`
as part of local verification (roadmap 2.6.3). Four views are produced:

  0. False alarms on the phone: the score the app really acts on, which is the
     trees' score with the area code taken out (`SpamMLScorer.areaNeutralScore`),
     against the budget in ml_dataset.py. Random valid numbers from every area
     code and the reviewed legitimate numbers both have to stay inside it.
  1. Held-out metrics of the trees by themselves: scores the SHIPPED weights
     the way `SpamMLScorer.scoreGbt` does (sigmoid over initial_score plus
     Σ leaf·learning_rate), before the area-code gate, at the model's own
     threshold, on the 20% evaluation split training never saw. The trainer
     writes that split's numbers (hashed) to data/spam_model_holdout.json, and
     only those rows are scored: rebuilding the split from today's database
     would mix in rows the model was trained on. This catches damaged weights.
     It isn't what a phone catches: the clean rows come from 20 area codes, so
     most of this F1 is the area code, which the app no longer lets decide.
  2. Full-set metrics of the trees by themselves, on every sample. The shipped
     weights were trained on a subset of this data, so the full-set figures are
     in-sample and therefore optimistic.
  3. Cross-validated metrics — stratified k-fold on the same GBT config, giving
     an unbiased generalization estimate at sklearn's 0.5 threshold (not the
     shipped threshold).

Exits non-zero when a clean set goes over the budget, when the trees' held-out
F1 falls below `--min-f1`, or when the manifest belongs to another model or no
longer resolves.

The negatives are synthetic: random numbers in NANP area codes with little
spam, generated from a fixed seed. No real call history labels them.

`--at-budget` compares models instead of checking one. Each is judged once on
the test split (see ml_dataset.py) at a threshold picked on the validation split
at the same budget. train_budgeted_model.py makes the candidates.

Usage:
    python evaluate_model.py
    python evaluate_model.py --model data/spam_model_weights.json --min-f1 0.45
    python evaluate_model.py --folds 5
    python evaluate_model.py --at-budget data/spam_model_weights.json build/ml/*.json --record scripts/ml_v4_comparison.json
"""

import argparse
import json
import math
from collections.abc import Iterable, Sequence
from functools import lru_cache
from pathlib import Path

import numpy as np
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.model_selection import StratifiedKFold

from ml_dataset import (
    LEGITIMATE_FLAG_BUDGET,
    RANDOM_FLAG_BUDGET,
    THRESHOLD_RULES,
    SplitRows,
    in_split,
    is_toll_free,
    load_database,
    pick_threshold,
    random_valid_numbers,
    reviewed_legitimate,
    share_interval,
    split_rows,
)
from pipeline_io import atomic_write_json
from train_spam_model import (
    DB_FILE,
    FEATURE_NAMES,
    FEATURE_SCHEMA_VERSION,
    HIGH_SPAM_NPAS,
    HOLDOUT_FILE_NAME,
    OUTPUT_FILE,
    TOLL_FREE_PREFIXES,
    build_dataset,
    extract_features,
    holdout_digest,
    is_scoreable,
)

# Features that only restate the area code. Mirrors areaCodeFeatureIndices in
# SpamMLScorer.kt; test_ml_feature_contract.py keeps the two in step.
AREA_CODE_FEATURES = ("toll_free", "high_spam_npa", "geographic_distance")

# Random valid numbers behind the budget check. 50,000 puts a 0.5% share within
# 0.06 points, and the check stays under a minute.
BUDGET_CHECK_NUMBERS = 50_000
# Random valid numbers per split in a comparison, about 3,000 of them toll-free.
COMPARISON_NUMBERS = 200_000

# Held-out rows the evaluator must still find in today's candidates. Spam rows
# leave the database over time; below this the gate would measure too little.
MIN_HOLDOUT_COVERAGE = 0.8


def resolve_holdout(
    manifest: dict,
    positives: list[str],
    negatives: list[str],
) -> tuple[list[tuple[str, int]], dict[str, float]]:
    """The manifest's rows as (number, label), found among today's candidates,
    and the share of each class that was found."""
    wanted = {1: set(manifest.get("positives", [])), 0: set(manifest.get("negatives", []))}
    rows: list[tuple[str, int]] = []
    found: dict[int, set[str]] = {1: set(), 0: set()}
    for label, candidates in ((1, positives), (0, negatives)):
        for number in candidates:
            digest = holdout_digest(number)
            if digest in wanted[label] and digest not in found[label]:
                found[label].add(digest)
                rows.append((number, label))
    coverage = {
        name: len(found[label]) / len(wanted[label]) if wanted[label] else 0.0
        for name, label in (("positives", 1), ("negatives", 0))
    }
    return rows, coverage


def sigmoid(x: float) -> float:
    if x < -60:
        return 0.0
    if x > 60:
        return 1.0
    return 1.0 / (1.0 + math.exp(-x))


def evaluate_tree(features: list[float], tree: dict) -> float:
    """Traverse one exported regression tree; return the reached leaf value.
    Mirrors SpamMLScorer.evaluateTree (feature == -2 marks a leaf)."""
    feat = tree["feature"]
    thr = tree["threshold"]
    left = tree["children_left"]
    right = tree["children_right"]
    val = tree["value"]
    node = 0
    # Bounded by tree depth; guard against a malformed cyclic tree.
    for _ in range(len(feat) + 1):
        if feat[node] == -2:      # leaf
            return float(val[node])
        if features[feat[node]] <= thr[node]:
            node = left[node]
        else:
            node = right[node]
    return float(val[node])


def score_gbt(
    features: list[float],
    trees: list[dict],
    learning_rate: float,
    initial_score: float = 0.0,
) -> float:
    """The trees' score, before the area-code gate. Matches SpamMLScorer.scoreGbt exactly."""
    raw = initial_score
    for tree in trees:
        raw += evaluate_tree(features, tree) * learning_rate
    return sigmoid(raw)


def score_lr(features: list[float], weights: dict, bias: float) -> float:
    """Logistic-regression fallback score — matches the Kotlin LR path."""
    z = bias + sum(weights.get(name, 0.0) * f for name, f in zip(FEATURE_NAMES, features))
    return sigmoid(z)


_shared_vectors: dict[tuple[float, ...], tuple[float, ...]] = {}


@lru_cache(maxsize=None)
def feature_vector(number: str) -> tuple[float, ...]:
    """[number]'s features, computed once however many models score it."""
    vector = tuple(extract_features(number))
    return _shared_vectors.setdefault(vector, vector)


class NumberScorer:
    """A model scoring numbers the way the app does (SpamMLScorer.scoreWith).

    With [area_code_gate] each number is scored a second time with its
    area-code features at 0 and the lower score stands. Most numbers share a
    feature vector with thousands of others, so each vector is scored once.
    """

    def __init__(self, model: dict, area_code_gate: bool = True):
        self.model = model
        self.area_code_gate = area_code_gate
        self._area_code = [FEATURE_NAMES.index(name) for name in AREA_CODE_FEATURES]
        self._scores: dict[tuple[float, ...], float] = {}

    def _trees(self, features: Sequence[float]) -> float:
        return score_gbt(
            features,
            self.model["trees"],
            float(self.model.get("learning_rate", 0.1)),
            float(self.model.get("initial_score", 0.0)),
        )

    def score(self, number: str) -> float:
        features = feature_vector(number)
        if features not in self._scores:
            score = self._trees(features)
            if self.area_code_gate:
                neutral = list(features)
                for index in self._area_code:
                    neutral[index] = 0.0
                score = min(score, self._trees(neutral))
            self._scores[features] = score
        return self._scores[features]

    def scores(self, numbers: Iterable[str]) -> list[float]:
        return [self.score(number) for number in numbers]


def flagged_share(scores: list[float], threshold: float) -> dict:
    flagged = sum(1 for score in scores if score >= threshold)
    low, high = share_interval(flagged, len(scores))
    return {
        "flagged": flagged,
        "n": len(scores),
        "share": round(flagged / len(scores), 6) if scores else None,
        "interval_95": [round(low, 6), round(high, 6)],
    }


def describe_share(share: dict) -> str:
    if not share["n"]:
        return "none to score"
    low, high = share["interval_95"]
    return f"{share['share']:.3%} ({share['flagged']:,} of {share['n']:,}, 95% {low:.3%} to {high:.3%})"


def check_budget(model: dict, threshold: float, database_numbers: set[str], count: int = BUDGET_CHECK_NUMBERS) -> bool:
    """Print what the app would flag of the clean numbers; True when it's inside the budget."""
    scorer = NumberScorer(model)
    legitimate = reviewed_legitimate()
    random_share = flagged_share(
        scorer.scores(random_valid_numbers("test", count, database_numbers | set(legitimate))), threshold
    )
    flagged_legitimate = [number for number in legitimate if scorer.score(number) >= threshold]
    print(f"[on the phone, area-code gate on, threshold {threshold}]")
    print(f"  random valid numbers flagged: {describe_share(random_share)}, budget {RANDOM_FLAG_BUDGET:.1%}")
    print(
        f"  reviewed legitimate numbers flagged: {len(flagged_legitimate)} of {len(legitimate)}"
        f"{' (' + ', '.join(flagged_legitimate) + ')' if flagged_legitimate else ''}, budget {LEGITIMATE_FLAG_BUDGET:.0%}\n"
    )
    return (
        random_share["share"] <= RANDOM_FLAG_BUDGET
        and len(flagged_legitimate) / len(legitimate) <= LEGITIMATE_FLAG_BUDGET
    )


def judge(scorer: NumberScorer, threshold: float, rows: SplitRows, other_database_rows: list[str]) -> dict:
    """What [scorer] flags of the test rows at [threshold]."""
    big_city = HIGH_SPAM_NPAS - TOLL_FREE_PREFIXES
    groups = {
        "random_valid": rows.random,
        "random_toll_free": [number for number in rows.random if is_toll_free(number)],
        "random_big_city": [number for number in rows.random if number[2:5] in big_city],
        "legitimate_held_out": rows.legitimate,
        "legitimate_all": list(reviewed_legitimate()),
        "corroborated_spam": rows.spam,
        "corroborated_spam_not_toll_free": [number for number in rows.spam if not is_toll_free(number)],
        "other_database_rows": other_database_rows,
    }
    return {name: flagged_share(scorer.scores(numbers), threshold) for name, numbers in groups.items()}


def compare_at_budget(model_paths: list[Path], record: Path | None, count: int = COMPARISON_NUMBERS) -> int:
    """Judge each model once on the test split.

    A model from train_budgeted_model.py carries the threshold it got on the
    validation split and says whether it needs the app's area-code gate. An
    older one is scored with the gate, as the app does: at its own threshold,
    and again with a threshold picked at the same budget.
    """
    database = load_database(DB_FILE)
    rows = database["numbers"]
    print(f"Database version {database.get('version')} ({database.get('updated')}), {len(rows):,} rows")
    test = split_rows(database, "test", count)
    judged = set(test.spam) | set(reviewed_legitimate())
    other_rows = in_split(
        (row["number"] for row in rows if is_scoreable(row["number"]) and row["number"] not in judged), "test"
    )
    print(
        f"Test split: {len(test.spam)} corroborated spam, {len(test.random):,} random valid, "
        f"{len(test.legitimate)} reviewed legitimate, {len(other_rows):,} other database rows\n"
    )

    results = []
    for path in model_paths:
        model = json.loads(path.read_text(encoding="utf-8"))
        scorer = NumberScorer(model, area_code_gate=model.get("area_code_gate", True))
        rule = model.get("threshold_rule")
        thresholds = {rule or "as_shipped": float(model["threshold"])}
        if rule is None:
            tuning = split_rows(database, "validation", count)
            tuning_legitimate = [number for number in reviewed_legitimate() if number not in test.legitimate]
            for budget_rule in THRESHOLD_RULES:
                thresholds[budget_rule] = pick_threshold(scorer.score, tuning.random, tuning_legitimate, budget_rule)
        for threshold_rule, threshold in thresholds.items():
            shares = judge(scorer, threshold, test, other_rows)
            results.append(
                {
                    "model": path.stem,
                    "version": model.get("version"),
                    "area_code_gate": scorer.area_code_gate,
                    "threshold_rule": threshold_rule,
                    "threshold": threshold,
                    "test": shares,
                }
            )
            gate = "on" if scorer.area_code_gate else "off"
            print(f"{path.stem}, area-code gate {gate}, {threshold_rule}, threshold {threshold:.6f}")
            for name, share in shares.items():
                print(f"  {name:32s} {describe_share(share)}")
            print()
    if record:
        atomic_write_json(
            record,
            {
                "database_version": database.get("version"),
                "database_updated": database.get("updated"),
                "database_rows": len(rows),
                "random_flag_budget": RANDOM_FLAG_BUDGET,
                "legitimate_flag_budget": LEGITIMATE_FLAG_BUDGET,
                "results": results,
            },
        )
        print(f"Recorded in {record}")
    return 0


def metrics(y_true: list[int], y_pred: list[int]) -> dict:
    tp = tn = fp = fn = 0
    for yt, yp in zip(y_true, y_pred):
        if yp == 1 and yt == 1:
            tp += 1
        elif yp == 0 and yt == 0:
            tn += 1
        elif yp == 1 and yt == 0:
            fp += 1
        else:
            fn += 1
    prec = tp / max(1, tp + fp)
    rec = tp / max(1, tp + fn)
    f1 = 2 * prec * rec / max(1e-9, prec + rec)
    acc = (tp + tn) / max(1, tp + tn + fp + fn)
    return {"precision": prec, "recall": rec, "f1": f1, "accuracy": acc,
            "tp": tp, "fp": fp, "tn": tn, "fn": fn}


def print_metrics(label: str, m: dict) -> None:
    print(f"{label}")
    print(f"  precision={m['precision']:.4f}  recall={m['recall']:.4f}  "
          f"F1={m['f1']:.4f}  accuracy={m['accuracy']:.4f}")
    print(f"  TP={m['tp']:,}  FP={m['fp']:,}  TN={m['tn']:,}  FN={m['fn']:,}")


def cross_validate(X_all, y_all, model: dict, learning_rate: float, folds: int) -> None:
    """Stratified k-fold on the shipped GBT config, informational only."""
    print(f"\nCross-validating GBT config ({folds}-fold stratified, informational)...")
    X_np = np.array(X_all)
    y_np = np.array(y_all)
    skf = StratifiedKFold(n_splits=folds, shuffle=True, random_state=42)
    fold_f1, fold_prec, fold_rec = [], [], []
    for fold, (tr, te) in enumerate(skf.split(X_np, y_np), 1):
        clf = GradientBoostingClassifier(
            n_estimators=int(model.get("n_estimators", 50)),
            max_depth=4, learning_rate=learning_rate,
            min_samples_leaf=10, random_state=42,
        )
        clf.fit(X_np[tr], y_np[tr])
        pred = clf.predict(X_np[te])
        m = metrics(y_np[te].tolist(), pred.tolist())
        fold_f1.append(m["f1"]); fold_prec.append(m["precision"]); fold_rec.append(m["recall"])
        print(f"  fold {fold}: prec={m['precision']:.4f} rec={m['recall']:.4f} F1={m['f1']:.4f}")

    mean_f1 = sum(fold_f1) / len(fold_f1)
    mean_prec = sum(fold_prec) / len(fold_prec)
    mean_rec = sum(fold_rec) / len(fold_rec)
    print(f"\n[cross-validated GBT @ sklearn 0.5] mean precision={mean_prec:.4f}  "
          f"recall={mean_rec:.4f}  F1={mean_f1:.4f}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Evaluate the CallShield spam model.")
    parser.add_argument("--model", default=str(OUTPUT_FILE),
                        help="Path to spam_model_weights.json")
    parser.add_argument("--folds", type=int, default=5,
                        help="Stratified k-fold count for the CV estimate")
    parser.add_argument("--min-f1", type=float, default=0.45,
                        help="Fail (exit 1) if the shipped weights' held-out F1 "
                             "at the shipped threshold is below this floor")
    parser.add_argument("--holdout", default=None,
                        help=f"Held-out manifest (default: {HOLDOUT_FILE_NAME} beside the model)")
    parser.add_argument("--skip-cv", action="store_true",
                        help="Skip the informational cross-validation (the pipeline suite does)")
    parser.add_argument("--at-budget", nargs="+", type=Path, metavar="MODEL",
                        help="Compare these models on the test split, each at the false-alarm budget")
    parser.add_argument("--record", type=Path, default=None,
                        help="With --at-budget: also write the measured numbers to this JSON file")
    args = parser.parse_args()
    if args.at_budget:
        return compare_at_budget(args.at_budget, args.record)

    model_path = Path(args.model)
    if not model_path.exists():
        print(f"ERROR: model not found: {model_path}. Run train_spam_model.py first.")
        return 1

    with open(model_path) as f:
        model = json.load(f)

    if (
        model.get("feature_schema_version") != FEATURE_SCHEMA_VERSION
        or model.get("feature_names") != FEATURE_NAMES
    ):
        print("ERROR: model feature schema does not match the trainer contract.")
        return 1

    threshold = float(model.get("threshold", 0.7))
    learning_rate = float(model.get("learning_rate", 0.1))
    initial_score = float(model.get("initial_score", 0.0))
    trees = model.get("trees", [])
    fallback_weights = model.get("fallback_weights", {})
    fallback_bias = float(model.get("fallback_bias", 0.0))

    print("=== CallShield Spam Model Evaluation ===\n")
    print(f"Model: {model_path}")
    print(f"  version={model.get('version')}  type={model.get('model_type')}  "
          f"trees={len(trees)}  threshold={threshold}  learning_rate={learning_rate}  "
          f"initial_score={initial_score:+.6f}\n")

    holdout_path = Path(args.holdout) if args.holdout else model_path.with_name(HOLDOUT_FILE_NAME)
    try:
        manifest = json.loads(holdout_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        print(f"ERROR: held-out manifest {holdout_path} can't be read ({error}). train_spam_model.py writes it.")
        return 1
    if manifest.get("model_generated") != model.get("generated"):
        print(
            f"ERROR: {holdout_path.name} belongs to the model generated {manifest.get('model_generated')}, "
            f"not this one ({model.get('generated')}). Retrain to write both together."
        )
        return 1

    within_budget = check_budget(model, threshold, {row["number"] for row in load_database(DB_FILE)["numbers"]})

    print("Building labeled dataset (spam positives + synthetic legit negatives)...")
    X, y, spam_numbers, negative_numbers = build_dataset()
    print(f"  positives={len(spam_numbers):,}  negatives={len(negative_numbers):,}\n")

    held_out, coverage = resolve_holdout(manifest, spam_numbers, negative_numbers)
    print(
        f"Held-out manifest: {len(held_out):,} rows found "
        f"(positives {coverage['positives']:.1%}, negatives {coverage['negatives']:.1%} of the split)"
    )
    if min(coverage.values()) < MIN_HOLDOUT_COVERAGE:
        print(
            f"FAIL: under {MIN_HOLDOUT_COVERAGE:.0%} of a held-out class is still in the database, "
            "too little to judge the model. Retrain on the current database."
        )
        return 1
    X_eval = [extract_features(number) for number, _ in held_out]
    y_eval = [label for _, label in held_out]
    X_all, y_all = X, y

    # ── 1. The trees alone on the held-out evaluation split (GATE) ──
    gate_f1 = 0.0
    if trees:
        eval_preds = [
            1 if score_gbt(f, trees, learning_rate, initial_score) >= threshold else 0
            for f in X_eval
        ]
        eval_m = metrics(y_eval, eval_preds)
        print_metrics(f"[trees without the area-code gate @ threshold {threshold}] (held-out evaluation split)",
                      eval_m)
        gate_f1 = eval_m["f1"]
    else:
        print("No GBT trees in model; skipping GBT on-device evaluation.")

    eval_lr_preds = [1 if score_lr(f, fallback_weights, fallback_bias) >= threshold else 0 for f in X_eval]
    print_metrics(f"[LR fallback without the gate @ threshold {threshold}] (held-out evaluation split)",
                  metrics(y_eval, eval_lr_preds))

    # ── 2. The trees alone on the full set (in-sample, informational) ──
    if trees:
        full_preds = [
            1 if score_gbt(f, trees, learning_rate, initial_score) >= threshold else 0
            for f in X_all
        ]
        print_metrics(f"\n[trees without the area-code gate @ threshold {threshold}] (full set, in-sample, informational)",
                      metrics(y_all, full_preds))
    print()

    if not within_budget:
        print("FAIL: the app would flag more clean numbers than the budget allows (see the top of this report)")
        return 1
    if gate_f1 < args.min_f1:
        print(f"FAIL: held-out F1 of the trees {gate_f1:.4f} < required {args.min_f1:.4f}")
        return 1

    print(f"OK: inside the false-alarm budget, held-out F1 of the trees {gate_f1:.4f} >= required {args.min_f1:.4f}")

    # ── 3. Cross-validated GBT metrics (generalization of config, informational) ──
    if not args.skip_cv:
        cross_validate(X_all, y_all, model, learning_rate, args.folds)

    # ── 4. Inference-hour invariance ────────────────────────────────────
    # build_dataset pins the time features to a single reference hour, but the
    # app feeds the real device hour (SpamMLScorer: Calendar HOUR_OF_DAY). If
    # the trees ever split on time_of_day_*, a caller's verdict changes with
    # the clock. Sweep all 24 hours over the shipped weights and require the
    # score to be constant.
    sin_idx = FEATURE_NAMES.index("time_of_day_sin")
    cos_idx = FEATURE_NAMES.index("time_of_day_cos")

    def hour_spread(scorer) -> tuple[float, int]:
        worst, worst_idx = 0.0, 0
        for i, features in enumerate(X_all[:200]):
            scores = []
            for hour in range(24):
                angle = 2.0 * math.pi * hour / 24.0
                probe = list(features)
                probe[sin_idx] = math.sin(angle)
                probe[cos_idx] = math.cos(angle)
                scores.append(scorer(probe))
            spread = max(scores) - min(scores)
            if spread > worst:
                worst, worst_idx = spread, i
        return worst, worst_idx

    checks = [("LR fallback", lambda f: score_lr(f, fallback_weights, fallback_bias))]
    if trees:
        checks.insert(
            0,
            ("GBT", lambda f: score_gbt(f, trees, learning_rate, initial_score)),
        )

    for label, scorer in checks:
        spread, idx = hour_spread(scorer)
        if spread > 1e-9:
            print(
                f"\nFAIL: {label} score varies by {spread:.4f} across inference hours "
                f"(worst sample index: {idx}). The model learned a time-of-day dependence "
                f"from fixed-hour training data; drop unscoreable rows and retrain."
            )
            return 1
        print(f"OK: {label} score is invariant across all 24 inference hours")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())

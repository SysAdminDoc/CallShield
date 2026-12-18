#!/usr/bin/env python3
"""
CallShield On-Device Spam Scorer — Model Trainer (v3: Gradient-Boosted Trees)

Trains a gradient-boosted tree (GBT) ensemble on the CallShield spam database
and exports the model as a JSON tree ensemble (version 3). Also trains a
logistic regression fallback and embeds its weights for backward compatibility.

The Android app loads the JSON at startup and runs pure-Kotlin GBT inference
(or falls back to logistic regression on older model files).

Features (all derived locally, no network calls):
  1.  toll_free              — 800/888/877/etc. prefix
  2.  high_spam_npa          — area code in high FTC/FCC complaint set
  3.  voip_range             — NPA-NXX in known high-spam VoIP carrier range
  4.  repeated_digits_ratio  — fraction occupied by most-common digit
  5.  sequential_asc_ratio   — ascending sequential pairs / 9
  6.  all_same_digit         — all 10 digits identical
  7.  nxx_555                — exchange is 555 (unassigned test numbers)
  8.  last4_zero             — last 4 digits are 0000
  9.  invalid_nxx            — NXX starts with 0 or 1 (NANP-invalid, often spoofed)
  10. subscriber_all_same    — last 4 digits are all the same (9999, 1111, etc.)
  11. alternating_pattern    — even/odd digit positions are each uniform but differ
  12. sequential_desc_ratio  — descending sequential pairs / 9
  13. nxx_below_200          — NXX integer < 200 (often unassigned ranges)
  14. low_digit_entropy      — fewer than 4 distinct digits in full number
  15. subscriber_sequential  — last 4 form a complete ascending/descending run
  16. time_of_day_sin        — sin(2π * hour/24) cyclical time encoding
  17. time_of_day_cos        — cos(2π * hour/24) cyclical time encoding
  18. geographic_distance    — caller's area code differs from reference by >200
  19. short_number           — number has fewer than 7 digits (short codes)
  20. plus_one_prefix        — number starts with +1 (US/Canada)

Training data:
  Positive: all numbers in spam_numbers.json (spam)
  Negative: well-known US business NPA codes + random valid-format numbers

Usage:
    python train_spam_model.py
    python train_spam_model.py --output data/spam_model_weights.json
"""

import csv
import hashlib
import json
import math
import random
import argparse
from pathlib import Path
from collections import Counter
from datetime import datetime, timezone

import numpy as np
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.metrics import precision_score, recall_score, f1_score, roc_auc_score

from pipeline_io import atomic_write_json

DATA_DIR = Path(__file__).parent.parent / "data"
DB_FILE = DATA_DIR / "spam_numbers.json"
OUTPUT_FILE = DATA_DIR / "spam_model_weights.json"
# The held-out rows beside the weights, so evaluate_model.py scores exactly the
# rows training never saw, whatever the database holds by then.
HOLDOUT_FILE_NAME = "spam_model_holdout.json"
POSITIVE_CAP = 50000
CALIBRATION_MIN_PRECISION = 0.92
THRESHOLD_DECIMALS = 6

HIGH_SPAM_VOIP_NPANXX = {
    "202555", "213226", "213555", "310555", "310400",
    "323555", "347555", "404555", "404430", "415555",
    "503555", "512555", "617555", "646555", "702555",
    "713555", "718555", "786555", "813555", "832555",
    "917555", "929555",
    "206455", "206456", "206457", "312454", "312455",
    "415523", "415524", "415525", "415526", "617286",
    "617453", "646397", "646398", "646399", "713291",
    "720420", "720421", "720660", "800289", "844258",
    "365234", "365235", "365236", "365237", "365238",
    "365239", "365240", "365241", "365242", "365243",
    "201984", "201985", "201986", "201987",
    "732412", "732413", "732414",
    "213260", "312320", "346570", "404400",
    "415320", "619320", "646320", "702320", "720320",
    "226506", "226507", "226508", "226509",
    "437370", "437371", "437372", "437373",
}

TOLL_FREE_PREFIXES = {"800", "888", "877", "866", "855", "844", "833"}

HIGH_SPAM_NPAS = {
    "800", "888", "877", "866", "855", "844", "833",
    "202", "213", "310", "323", "347", "404", "415",
    "512", "617", "646", "702", "713", "718", "786",
    "813", "832", "917", "929",
}

FEATURE_NAMES = [
    "toll_free",
    "high_spam_npa",
    "voip_range",
    "repeated_digits_ratio",
    "sequential_asc_ratio",
    "all_same_digit",
    "nxx_555",
    "last4_zero",
    "invalid_nxx",
    "subscriber_all_same",
    "alternating_pattern",
    "sequential_desc_ratio",
    "nxx_below_200",
    "low_digit_entropy",
    "subscriber_sequential",
    "time_of_day_sin",
    "time_of_day_cos",
    "geographic_distance",
    "short_number",
    "plus_one_prefix",
]

FEATURE_SCHEMA_VERSION = 1

# Reference area code for geographic distance heuristic (Chicago, central US)
REFERENCE_NPA = 312


def is_scoreable(number: str) -> bool:
    """Mirror the on-device gate in SpamMLScorer.extractFeatures.

    The app returns an empty feature vector (score -1.0 → pass) for anything
    that is not a 10-digit NANP number, including an E.164 number whose
    country code is not 1 even when it has ten digits, so such rows can never be scored at
    inference time. Training on them is actively harmful: extract_features
    returns an all-zero vector, and because every real row carries the fixed
    reference-hour time_of_day_cos = -1.0 and plus_one_prefix = 1.0, those
    zero vectors become the model's only counterexamples. The trees then
    learn "not the reference hour ⇒ spam", which fires on-device against the
    real device hour and inflates every NANP caller's score at night.
    """
    raw = number.replace("-", "").replace(" ", "").replace("(", "").replace(")", "")
    # A "+" number is E.164, and only country code 1 is North American. A
    # 10-digit international number (Singapore, New Zealand...) is not NANP.
    if raw.startswith("+") and not raw.startswith("+1"):
        return False
    digits = raw.replace("+", "")
    if digits.startswith("1") and len(digits) == 11:
        digits = digits[1:]
    return len(digits) == 10


def extract_features(number: str, hour: int = 12) -> list[float]:
    """Extract the versioned 20-feature vector from a phone number string.

    ``hour`` defaults to the fixed noon value used by training data. The
    Android contract tests pass explicit hours to exercise the same cyclical
    encoding deterministically.
    """
    raw = number.replace("-", "").replace(" ", "").replace("(", "").replace(")", "")
    if raw.startswith("+") and not raw.startswith("+1"):
        return [0.0] * len(FEATURE_NAMES)
    digits = raw.replace("+", "")
    raw_digit_len = len(digits)

    # Check raw number properties before normalizing
    plus_one_prefix = 1.0 if raw.startswith("+1") else 0.0
    short_number = 1.0 if raw_digit_len < 7 else 0.0

    if digits.startswith("1") and len(digits) == 11:
        digits = digits[1:]
    if len(digits) != 10:
        return [0.0] * len(FEATURE_NAMES)

    npa    = digits[:3]
    nxx    = digits[3:6]
    sub    = digits[6:]   # last 4
    npanxx = digits[:6]
    nxx_int = int(nxx) if nxx.isdigit() else 0

    # ── Features 1–8 (original) ──────────────────────────────────────
    f1_toll_free    = 1.0 if npa in TOLL_FREE_PREFIXES else 0.0
    f2_high_npa     = 1.0 if npa in HIGH_SPAM_NPAS else 0.0
    f3_voip         = 1.0 if npanxx in HIGH_SPAM_VOIP_NPANXX else 0.0

    counts = Counter(digits)
    f4_repeated     = counts.most_common(1)[0][1] / 10.0

    seq_asc  = sum(1 for i in range(9) if int(digits[i+1]) == int(digits[i]) + 1)
    f5_seq_asc = seq_asc / 9.0

    f6_all_same  = 1.0 if len(set(digits)) == 1 else 0.0
    f7_555       = 1.0 if nxx == "555" else 0.0
    f8_last4zero = 1.0 if sub == "0000" else 0.0

    # ── Features 9–15 (new) ──────────────────────────────────────────
    # NXX must start with 2–9 in NANP. Starting with 0 or 1 = invalid/spoofed.
    f9_invalid_nxx = 1.0 if nxx[0] in ("0", "1") else 0.0

    # Subscriber (last 4) all same digit: 9999, 0000, 1111, etc.
    f10_sub_all_same = 1.0 if len(set(sub)) == 1 else 0.0

    # Alternating: even-indexed and odd-indexed positions are each uniform
    # but different from each other (e.g. 5050505050, 1212121212)
    even_set = set(digits[i] for i in range(0, 10, 2))
    odd_set  = set(digits[i] for i in range(1, 10, 2))
    f11_alternating = 1.0 if (len(even_set) == 1 and len(odd_set) == 1
                               and even_set != odd_set) else 0.0

    seq_desc = sum(1 for i in range(9) if int(digits[i+1]) == int(digits[i]) - 1)
    f12_seq_desc = seq_desc / 9.0

    # NXX below 200 — many of these ranges are unassigned or rarely used legitimately
    f13_nxx_low = 1.0 if nxx_int < 200 else 0.0

    # Low entropy: fewer than 4 distinct digits in the full 10-digit number
    f14_low_entropy = 1.0 if len(counts) < 4 else 0.0

    # Subscriber is a fully sequential run: 1234, 2345, 9876, 8765, etc.
    sub_asc  = sum(1 for i in range(3) if int(sub[i+1]) == int(sub[i]) + 1)
    sub_desc = sum(1 for i in range(3) if int(sub[i+1]) == int(sub[i]) - 1)
    f15_sub_seq = 1.0 if (sub_asc == 3 or sub_desc == 3) else 0.0

    # ── Features 16–20 (behavioral & temporal) ─────────────────────
    # Cyclical time-of-day encoding — use fixed reference hour (noon) for training
    # since we don't have actual call timestamps. Model learns other features;
    # time features activate only at inference with real hour from device.
    rand_hour = max(0, min(23, hour))
    time_angle = 2.0 * math.pi * rand_hour / 24.0
    f16_time_sin = math.sin(time_angle)
    f17_time_cos = math.cos(time_angle)

    # Geographic distance — caller's area code differs from reference by >200
    npa_int = int(npa) if npa.isdigit() else 0
    f18_geo_dist = 1.0 if abs(npa_int - REFERENCE_NPA) > 200 else 0.0

    # Short number — fewer than 7 digits (short codes often used for spam SMS)
    f19_short = short_number

    # Plus-one prefix — number starts with +1 (US/Canada)
    f20_plus_one = plus_one_prefix

    return [
        f1_toll_free, f2_high_npa, f3_voip,
        f4_repeated, f5_seq_asc, f6_all_same,
        f7_555, f8_last4zero,
        f9_invalid_nxx, f10_sub_all_same, f11_alternating,
        f12_seq_desc, f13_nxx_low, f14_low_entropy, f15_sub_seq,
        f16_time_sin, f17_time_cos, f18_geo_dist, f19_short, f20_plus_one,
    ]


def sigmoid(x: float) -> float:
    return 1.0 / (1.0 + math.exp(-x)) if x >= 0 else (lambda e: e / (1.0 + e))(math.exp(x))


def logistic_regression_train(
    X: list[list[float]], y: list[int],
    lr: float = 0.05, epochs: int = 300, l2: float = 0.01
) -> tuple[list[float], float]:
    """Train logistic regression with L2 regularization via gradient descent."""
    n_features = len(X[0])
    weights = [0.0] * n_features
    bias = 0.0
    n = len(X)

    for epoch in range(epochs):
        grad_w = [0.0] * n_features
        grad_b = 0.0

        for xi, yi in zip(X, y):
            z   = sum(w * x for w, x in zip(weights, xi)) + bias
            err = sigmoid(z) - yi
            for j in range(n_features):
                grad_w[j] += err * xi[j]
            grad_b += err

        for j in range(n_features):
            weights[j] = weights[j] * (1 - lr * l2) - lr * grad_w[j] / n
        bias -= lr * grad_b / n

        if (epoch + 1) % 75 == 0:
            loss = 0.0
            for xi, yi in zip(X, y):
                p = max(1e-9, min(1 - 1e-9, sigmoid(sum(w * x for w, x in zip(weights, xi)) + bias)))
                loss -= yi * math.log(p) + (1 - yi) * math.log(1 - p)
            print(f"  Epoch {epoch+1}/{epochs}: loss={loss/n:.4f}")

    return weights, bias


def evaluate_logreg(X, y, weights, bias) -> dict:
    tp = tn = fp = fn = 0
    for xi, yi in zip(X, y):
        pred = 1 if sigmoid(sum(w * x for w, x in zip(weights, xi)) + bias) >= 0.5 else 0
        if pred == 1 and yi == 1: tp += 1
        elif pred == 0 and yi == 0: tn += 1
        elif pred == 1 and yi == 0: fp += 1
        else: fn += 1
    prec = tp / max(1, tp + fp)
    rec  = tp / max(1, tp + fn)
    f1   = 2 * prec * rec / max(1e-9, prec + rec)
    acc  = (tp + tn) / max(1, tp + tn + fp + fn)
    return {"precision": prec, "recall": rec, "f1": f1, "accuracy": acc,
            "tp": tp, "fp": fp, "tn": tn, "fn": fn}


def calibrate_threshold(y_true, probabilities, min_precision=CALIBRATION_MIN_PRECISION):
    """Maximize recall on held-out scores while preserving a precision guard.

    Candidate thresholds are rounded upward to the same precision exported to
    JSON. Evaluating the rounded value avoids a boundary changing when the
    Android scorer reads the serialized model.
    """
    scale = 10 ** THRESHOLD_DECIMALS
    candidates = sorted({math.ceil(float(score) * scale) / scale for score in probabilities})
    best = None

    for threshold in candidates:
        predictions = np.asarray(probabilities) >= threshold
        precision = precision_score(y_true, predictions, zero_division=0)
        if precision < min_precision:
            continue
        recall = recall_score(y_true, predictions, zero_division=0)
        f1 = f1_score(y_true, predictions, zero_division=0)
        candidate = (recall, f1, precision, -threshold)
        if best is None or candidate > best[0]:
            best = (candidate, threshold, predictions)

    if best is None:
        raise ValueError(f"no threshold satisfies minimum precision {min_precision:.3f}")

    _, threshold, predictions = best
    return threshold, predictions


def export_tree(tree) -> dict:
    """Convert a sklearn DecisionTreeRegressor's internal arrays to plain lists."""
    t = tree.tree_
    return {
        "feature": t.feature.tolist(),
        "threshold": [round(float(v), 6) for v in t.threshold],
        "children_left": t.children_left.tolist(),
        "children_right": t.children_right.tolist(),
        "value": [round(float(v[0, 0]), 8) for v in t.value],
    }


# Negative examples — common legitimate US NPA codes with random subscribers
LEGIT_NPAS = [
    "212", "203", "312", "305", "214", "206", "503", "412",
    "216", "313", "804", "901", "701", "406", "605", "304",
    "207", "802", "603", "307",
]


def load_all_valid_nanp_npas() -> list[str]:
    """Return every in-service geographic and toll-free NANP area code from data/nanp-area-codes.csv."""
    csv_path = DATA_DIR / "nanp-area-codes.csv"
    if not csv_path.is_file():
        return list(LEGIT_NPAS)
    npas: list[str] = []
    with open(csv_path, encoding="utf-8", newline="") as f:
        lines = (line for line in f if not line.startswith("#"))
        for row in csv.DictReader(lines):
            npa = (row.get("npa") or "").strip()
            status = (row.get("status") or "").strip()
            kind = (row.get("kind") or "").strip()
            if len(npa) == 3 and npa.isdigit() and status == "in_service" and (kind == "geographic" or npa in TOLL_FREE_PREFIXES):
                npas.append(npa)
    return sorted(set(npas)) or list(LEGIT_NPAS)


def build_dataset(broad_negatives: bool = False) -> tuple[list[list[float]], list[int], list[str], list[str]]:
    """Build the labeled (X, y) training set — spam positives from the database
    plus synthetic legitimate-format negatives.

    When ``broad_negatives`` is True, negative samples are drawn uniformly across
    all in-service geographic and toll-free NANP area codes (avoiding the 20-code
    ``LEGIT_NPAS`` sampling bias).

    Returns ``(X, y, spam_numbers, negative_numbers)`` with positives first,
    then negatives (unshuffled). Deterministic (``random.seed(42)``) so the
    trainer and the evaluator (``evaluate_model.py``) build the identical set.
    """
    if not DB_FILE.exists():
        raise FileNotFoundError(
            f"{DB_FILE} not found. Run import_all_sources.py first."
        )

    with open(DB_FILE) as f:
        db = json.load(f)

    all_spam_numbers = [n["number"] for n in db["numbers"] if n.get("number")]
    # Drop rows the app can never score (non-10-digit / international). Keeping
    # them injects all-zero feature vectors whose only distinguishing features
    # are the otherwise-constant time and +1 columns — see is_scoreable.
    spam_numbers = [n for n in all_spam_numbers if is_scoreable(n)]
    unscoreable = len(all_spam_numbers) - len(spam_numbers)
    if unscoreable:
        print(
            f"  Skipped {unscoreable:,} rows the on-device scorer cannot score "
            f"(not 10-digit NANP)"
        )

    random.seed(42)
    negative_pool = load_all_valid_nanp_npas() if broad_negatives else LEGIT_NPAS
    negative_numbers: list[str] = []
    spam_set = set(spam_numbers)
    target_negatives = min(len(spam_numbers), POSITIVE_CAP)

    while len(negative_numbers) < target_negatives:
        npa = random.choice(negative_pool)
        nxx = str(random.randint(200, 899))   # Valid NXX range
        sub = str(random.randint(1, 9998)).zfill(4)
        num = f"+1{npa}{nxx}{sub}"
        if num not in spam_set:
            negative_numbers.append(num)

    # Cap positive examples to balance dataset
    train_spam = spam_numbers[:POSITIVE_CAP]

    X: list[list[float]] = []
    y: list[int] = []
    for num in train_spam:
        X.append(extract_features(num))
        y.append(1)
    for num in negative_numbers:
        X.append(extract_features(num))
        y.append(0)

    return X, y, spam_numbers, negative_numbers


def holdout_digest(number: str) -> str:
    """How the held-out manifest names a number: the synthetic negatives could be
    anyone's real line, so the manifest never lists numbers themselves."""
    return hashlib.sha256(number.encode("utf-8")).hexdigest()[:16]


def holdout_manifest(model_generated: str, rows: list[tuple[int, str]]) -> dict:
    """The evaluation split as (label, number) rows, for HOLDOUT_FILE_NAME."""
    return {
        "schema_version": 1,
        "model_generated": model_generated,
        "digest": "sha256 of the E.164 number, first 16 hex digits",
        "positives": sorted(holdout_digest(number) for label, number in rows if label == 1),
        "negatives": sorted(holdout_digest(number) for label, number in rows if label == 0),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", default=str(OUTPUT_FILE))
    parser.add_argument(
        "--broad-negatives",
        action="store_true",
        help="Sample synthetic negatives across all in-service NANP area codes instead of the legacy 20-NPA list.",
    )
    args = parser.parse_args()

    print("=== CallShield Spam Model Trainer v3 (GBT + LR fallback, 20 features) ===\n")

    try:
        X, y, spam_numbers, negative_numbers = build_dataset(broad_negatives=args.broad_negatives)
    except FileNotFoundError as e:
        print(f"ERROR: {e}")
        return

    print(f"Spam examples available: {len(spam_numbers):,}")
    print(f"Negative examples: {len(negative_numbers):,}")

    # The numbers ride along so the evaluation split can be written out. The
    # shuffle's order depends only on the length, so it's the one it always was.
    numbers = spam_numbers[:POSITIVE_CAP] + negative_numbers
    combined = list(zip(X, y, numbers))
    random.shuffle(combined)
    X, y, numbers = [c[0] for c in combined], [c[1] for c in combined], [c[2] for c in combined]

    split_train = int(len(X) * 0.6)
    split_cal = int(len(X) * 0.8)
    X_train, X_cal, X_eval = X[:split_train], X[split_train:split_cal], X[split_cal:]
    y_train, y_cal, y_eval = y[:split_train], y[split_train:split_cal], y[split_cal:]

    print(f"\nTraining on {len(X_train):,}, calibrating on {len(X_cal):,}, "
          f"evaluating on {len(X_eval):,}")

    # ── Part 1: Train Gradient-Boosted Tree ensemble ──────────────────
    print("\n--- Gradient-Boosted Trees (n_estimators=50, max_depth=4, lr=0.1) ---\n")

    X_train_np = np.array(X_train)
    y_train_np = np.array(y_train)
    X_cal_np   = np.array(X_cal)
    y_cal_np   = np.array(y_cal)
    X_eval_np  = np.array(X_eval)
    y_eval_np  = np.array(y_eval)

    gbt = GradientBoostingClassifier(
        n_estimators=50,
        max_depth=4,
        learning_rate=0.1,
        min_samples_leaf=10,
        random_state=42,
    )
    gbt.fit(X_train_np, y_train_np)

    # Carry sklearn's class-prior log odds into the exported raw score. The
    # current balanced corpus keeps this near zero, but exporting it prevents
    # Kotlin inference from drifting as the positive/negative mix evolves.
    class_prior = np.asarray(gbt.init_.class_prior_, dtype=float)
    positive_prior = float(np.clip(class_prior[1], 1e-12, 1.0 - 1e-12))
    initial_score = math.log(positive_prior / (1.0 - positive_prior))

    # Calibrate the deployed decision threshold on the CALIBRATION split.
    # CallShield auto-blocks at this layer, so preserve a 0.92 precision guard
    # while selecting the threshold with the highest available recall. The
    # evaluation split is never used for any training or selection decision.
    y_train_proba = gbt.predict_proba(X_train_np)[:, 1]
    y_cal_proba = gbt.predict_proba(X_cal_np)[:, 1]
    calibrated_threshold, y_cal_pred = calibrate_threshold(y_cal_np, y_cal_proba)
    y_train_pred = y_train_proba >= calibrated_threshold

    train_prec = precision_score(y_train_np, y_train_pred)
    train_rec  = recall_score(y_train_np, y_train_pred)
    train_f1   = f1_score(y_train_np, y_train_pred)

    cal_prec = precision_score(y_cal_np, y_cal_pred)
    cal_rec  = recall_score(y_cal_np, y_cal_pred)
    cal_f1   = f1_score(y_cal_np, y_cal_pred)
    cal_auc  = roc_auc_score(y_cal_np, y_cal_proba)

    y_eval_proba = gbt.predict_proba(X_eval_np)[:, 1]
    y_eval_pred = y_eval_proba >= calibrated_threshold
    eval_prec = precision_score(y_eval_np, y_eval_pred)
    eval_rec  = recall_score(y_eval_np, y_eval_pred)
    eval_f1   = f1_score(y_eval_np, y_eval_pred)
    eval_auc  = roc_auc_score(y_eval_np, y_eval_proba)

    print(f"GBT initial raw score: {initial_score:+.6f}")
    print(f"Calibrated threshold: {calibrated_threshold:.6f} "
          f"(calibration-split precision floor {CALIBRATION_MIN_PRECISION:.2f})")
    print(f"GBT Train      — prec={train_prec:.3f}  rec={train_rec:.3f}  F1={train_f1:.3f}")
    print(f"GBT Calibrate  — prec={cal_prec:.3f}  rec={cal_rec:.3f}  F1={cal_f1:.3f}  AUC-ROC={cal_auc:.3f}")
    print(f"GBT Evaluate   — prec={eval_prec:.3f}  rec={eval_rec:.3f}  F1={eval_f1:.3f}  AUC-ROC={eval_auc:.3f}")

    # Export trees
    trees = []
    for estimators_at_stage in gbt.estimators_:
        tree_regressor = estimators_at_stage[0]  # binary classification → 1 tree per stage
        trees.append(export_tree(tree_regressor))

    # ── Part 2: Train logistic regression fallback ────────────────────
    print("\n--- Logistic Regression fallback (300 epochs, L2=0.01) ---\n")

    lr_weights, lr_bias = logistic_regression_train(X_train, y_train, lr=0.05, epochs=300, l2=0.01)

    lr_train_m = evaluate_logreg(X_train, y_train, lr_weights, lr_bias)
    lr_eval_m  = evaluate_logreg(X_eval, y_eval, lr_weights, lr_bias)

    print(f"\nLR Train — acc={lr_train_m['accuracy']:.3f}  prec={lr_train_m['precision']:.3f}  rec={lr_train_m['recall']:.3f}  F1={lr_train_m['f1']:.3f}")
    print(f"LR Eval  — acc={lr_eval_m['accuracy']:.3f}  prec={lr_eval_m['precision']:.3f}  rec={lr_eval_m['recall']:.3f}  F1={lr_eval_m['f1']:.3f}")

    # ── Neutralize constant-feature coefficients ──────────────────────
    # A feature with zero variance across the training set has an
    # unidentifiable coefficient — it is indistinguishable from the bias, so
    # whatever value the optimizer lands on is noise. That noise becomes live
    # at inference, where the app supplies the real device hour instead of the
    # fixed reference hour. Fold each constant column's contribution into the
    # bias (training predictions are unchanged) and zero the weight, so the
    # fallback cannot drift with the clock.
    for idx, name in enumerate(FEATURE_NAMES):
        column = {row[idx] for row in X_train}
        if len(column) == 1 and lr_weights[idx] != 0.0:
            constant = next(iter(column))
            lr_bias += lr_weights[idx] * constant
            lr_weights[idx] = 0.0
            print(f"  Zeroed constant-feature weight: {name} (always {constant:+.1f})")

    # ── Build output JSON ─────────────────────────────────────────────
    # Build fallback_weights dict: feature_name -> weight
    fallback_weights = {name: round(w, 6) for name, w in zip(FEATURE_NAMES, lr_weights)}

    output = {
        "version": 3,
        "feature_schema_version": FEATURE_SCHEMA_VERSION,
        # The app refuses a model older than the one it has (a replayed signed
        # copy), so every model says when it was made.
        "generated": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "model_type": "gbt",
        "description": "CallShield GBT spam scorer v3 — 50 trees, 20 features, LR fallback",
        "threshold": calibrated_threshold,
        "n_estimators": 50,
        "learning_rate": 0.1,
        "initial_score": round(initial_score, 8),
        "trees": trees,
        "feature_names": FEATURE_NAMES,
        "fallback_weights": fallback_weights,
        "fallback_bias": round(lr_bias, 6),
        "gbt_metrics": {
            "train": {"precision": round(train_prec, 4), "recall": round(train_rec, 4), "f1": round(train_f1, 4)},
            "calibrate": {"precision": round(cal_prec, 4), "recall": round(cal_rec, 4), "f1": round(cal_f1, 4), "auc_roc": round(cal_auc, 4)},
            "evaluate": {"precision": round(eval_prec, 4), "recall": round(eval_rec, 4), "f1": round(eval_f1, 4), "auc_roc": round(eval_auc, 4)},
        },
        "threshold_calibration": {
            "method": "maximize_recall_with_precision_floor",
            "minimum_precision": CALIBRATION_MIN_PRECISION,
            "dataset": "calibration_split_20pct",
        },
        "lr_metrics": {
            "train": lr_train_m,
            "evaluate": lr_eval_m,
        },
    }

    out_path = Path(args.output)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    atomic_write_json(out_path, output)
    atomic_write_json(
        out_path.with_name(HOLDOUT_FILE_NAME),
        holdout_manifest(output["generated"], list(zip(y[split_cal:], numbers[split_cal:]))),
    )

    print(f"\nModel saved to: {out_path}")
    print(f"\n  GBT trees:  {len(trees)}")
    print(f"  Features:   {len(FEATURE_NAMES)}")
    print(f"  Init score: {initial_score:+.6f}")
    print(f"  Threshold:  {calibrated_threshold:.6f}")

    print("\nLogistic regression fallback weights:")
    for name, w in zip(FEATURE_NAMES, lr_weights):
        print(f"  {name:30s}: {w:+.4f}")
    print(f"  {'bias':30s}: {lr_bias:+.4f}")


if __name__ == "__main__":
    main()

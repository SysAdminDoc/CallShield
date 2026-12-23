#!/usr/bin/env python3
"""Cross-language golden-vector and shipped-model schema checks."""

import json
import re
from pathlib import Path

from evaluate_model import AREA_CODE_FEATURES, score_gbt, score_lr
from train_spam_model import (
    FEATURE_NAMES,
    FEATURE_SCHEMA_VERSION,
    HIGH_SPAM_NPAS,
    HIGH_SPAM_VOIP_NPANXX,
    TOLL_FREE_PREFIXES,
    extract_features,
    is_scoreable,
)


ROOT = Path(__file__).resolve().parents[1]
EPSILON = 1e-12


def _extract_kotlin_string_set(source: str, field_name: str) -> set[str]:
    match = re.search(rf"\b{re.escape(field_name)}\s*=\s*setOf\((.*?)\)", source, re.S)
    assert match is not None, f"Could not locate {field_name} in SpamMLScorer.kt"
    return set(re.findall(r'"([0-9]+)"', match.group(1)))


def check_kotlin_prefix_table_parity() -> None:
    scorer_path = ROOT / "app/src/main/java/com/sysadmindoc/callshield/data/SpamMLScorer.kt"
    source = scorer_path.read_text(encoding="utf-8")
    assert _extract_kotlin_string_set(source, "tollFreePrefixes") == TOLL_FREE_PREFIXES, "tollFreePrefixes drift"
    assert _extract_kotlin_string_set(source, "highSpamNpas") == HIGH_SPAM_NPAS, "highSpamNpas drift"
    assert _extract_kotlin_string_set(source, "highSpamVoipNpanxx") == HIGH_SPAM_VOIP_NPANXX, "highSpamVoipNpanxx drift"
    # The features the app's second scoring pass holds at 0, which the evaluator repeats.
    gated = re.search(r"areaCodeFeatureIndices\s*=\s*listOf\((.*?)\)", source, re.S)
    assert gated is not None, "Could not locate areaCodeFeatureIndices in SpamMLScorer.kt"
    assert set(re.findall(r'"(\w+)"', gated.group(1))) == set(AREA_CODE_FEATURES), "areaCodeFeatureIndices drift"


def main() -> None:
    check_kotlin_prefix_table_parity()
    fixture = json.loads((Path(__file__).parent / "ml_feature_fixtures.json").read_text(encoding="utf-8"))
    assert fixture["schema_version"] == FEATURE_SCHEMA_VERSION
    assert fixture["feature_names"] == FEATURE_NAMES

    model = json.loads((ROOT / "data" / "spam_model_weights.json").read_text(encoding="utf-8"))
    assert model["feature_schema_version"] == FEATURE_SCHEMA_VERSION
    assert model["feature_names"] == FEATURE_NAMES

    for case in fixture["cases"]:
        # is_scoreable picks the training rows, so it must agree with the
        # on-device gate that the fixture's scoreable flag describes.
        assert is_scoreable(case["input"]) == case["scoreable"], f"{case['name']} scoreability"
        actual = extract_features(case["input"], case["hour"])
        expected = case["expected"]
        assert len(actual) == len(FEATURE_NAMES), case["name"]
        for index, (actual_value, expected_value) in enumerate(zip(actual, expected)):
            assert abs(actual_value - expected_value) <= EPSILON, (
                f"{case['name']} feature {FEATURE_NAMES[index]}: "
                f"expected {expected_value}, got {actual_value}"
            )

        if case["scoreable"]:
            gbt = score_gbt(actual, model["trees"], model["learning_rate"], model["initial_score"])
            lr = score_lr(actual, model["fallback_weights"], model["fallback_bias"])
            assert abs(gbt - case["gbt_score"]) <= EPSILON, f"{case['name']} GBT score drift"
            assert abs(lr - case["lr_score"]) <= EPSILON, f"{case['name']} LR score drift"

    # Protection test flags the spam canary and passes the clean one on the
    # phone. A phone whose trees fail to load scores with the logistic fallback,
    # and the model ships over the air, so a retrain that breaks either canary
    # under either model would fail that check on released phones.
    threshold = model["threshold"]
    for label, canary in fixture["protection_test_canaries"].items():
        features = extract_features(canary["input"], canary["hour"])
        scores = {
            "GBT": score_gbt(features, model["trees"], model["learning_rate"], model["initial_score"]),
            "LR": score_lr(features, model["fallback_weights"], model["fallback_bias"]),
        }
        for name, score in scores.items():
            flagged = score >= threshold
            assert flagged == (label == "spam"), (
                f"Protection test's {label} canary {canary['input']} scores {score:.3f} under {name} "
                f"against the {threshold} threshold"
            )

    print(f"ML feature contract passed: {len(fixture['cases'])} cases, {len(FEATURE_NAMES)} features, canaries hold")


if __name__ == "__main__":
    main()

import contextlib
import io
import unittest
from unittest import mock

import numpy as np

from evaluate_model import NumberScorer, check_budget, resolve_holdout
from ml_dataset import (
    SPLITS,
    CleanScores,
    corroborated_spam,
    in_split,
    pick_threshold,
    random_valid_numbers,
    reviewed_legitimate,
    split_of,
    threshold_at_budget,
)
import train_budgeted_model
from train_spam_model import (
    DB_FILE,
    FEATURE_NAMES,
    TOLL_FREE_PREFIXES,
    calibrate_threshold,
    holdout_digest,
    holdout_manifest,
    load_all_valid_nanp_npas,
)


def complaint(source_id, role="caller_id", spoof_signal="unverified_caller_id"):
    return {"source_id": source_id, "complaint_role": role, "spoof_signal": spoof_signal}


def stump(feature, points):
    """A one-split model that adds [points] to the raw score when [feature] is 1."""
    return {
        "learning_rate": 1.0,
        "initial_score": -2.0,
        "trees": [
            {
                "feature": [FEATURE_NAMES.index(feature), -2, -2],
                "threshold": [0.5, -2.0, -2.0],
                "children_left": [1, -1, -1],
                "children_right": [2, -1, -1],
                "value": [0.0, 0.0, points],
            }
        ],
    }


class ModelCalibrationTest(unittest.TestCase):
    def test_maximizes_recall_with_precision_floor(self):
        labels = np.array([1, 1, 0, 0])
        probabilities = np.array([0.90, 0.70, 0.80, 0.10])

        threshold, predictions = calibrate_threshold(
            labels,
            probabilities,
            min_precision=0.66,
        )

        self.assertEqual(0.70, threshold)
        self.assertEqual([True, True, True, False], predictions.tolist())

    def test_rejects_unreachable_precision_floor(self):
        labels = np.array([1, 0])
        probabilities = np.array([0.50, 0.90])

        with self.assertRaises(ValueError):
            calibrate_threshold(labels, probabilities, min_precision=1.01)


class HoldoutManifestTest(unittest.TestCase):
    def test_the_evaluator_scores_exactly_the_rows_training_held_out(self):
        # Rebuilding the split from today's database mixed in rows the model was
        # trained on. Only the manifest's rows count, each under its own label.
        manifest = holdout_manifest(
            "2026-09-21T23:37:55+00:00",
            [(1, "+12125550101"), (1, "+12125550102"), (0, "+13125550103")],
        )
        self.assertNotIn("+12125550101", str(manifest), "the manifest must not list numbers")

        rows, coverage = resolve_holdout(
            manifest,
            positives=["+12125550101", "+12125550199", "+12125550102"],
            negatives=["+13125550103", "+13125550198", "+12125550101"],
        )

        self.assertEqual(
            sorted([("+12125550101", 1), ("+12125550102", 1), ("+13125550103", 0)]),
            sorted(rows),
        )
        self.assertEqual({"positives": 1.0, "negatives": 1.0}, coverage)

    def test_coverage_shows_rows_that_left_the_database(self):
        manifest = holdout_manifest("t", [(1, "+12125550101"), (1, "+12125550102"), (0, "+13125550103")])

        rows, coverage = resolve_holdout(manifest, positives=["+12125550102"], negatives=["+13125550103"])

        self.assertEqual([("+12125550102", 1), ("+13125550103", 0)], rows)
        self.assertEqual(0.5, coverage["positives"])
        self.assertIn(holdout_digest("+12125550101"), manifest["positives"])


class TrainingRowsTest(unittest.TestCase):
    def test_only_a_row_both_agencies_hold_complaints_on_counts_as_spam(self):
        both = [complaint("ftc_complaints"), complaint("fcc_complaints")]
        spoofed = [complaint(source, spoof_signal="explicit_spoof_claim") for source in ("ftc_complaints", "fcc_complaints")]
        rows = [
            {"number": "+13152328257", "sources": ["legacy_import"], "evidence": both},
            # The database's own snapshot isn't a second source.
            {"number": "+13152328258", "sources": ["legacy_import"],
             "evidence": [complaint("fcc_complaints"), {"source_id": "github_database"}]},
            # An app user's report never teaches the model.
            {"number": "+13152328259", "sources": ["community", "legacy_import"], "evidence": both},
            {"number": "+13152328260", "sources": ["legacy_import"],
             "evidence": both + [{"source_id": "community_reports"}]},
            # Every complaint says the number was spoofed.
            {"number": "+13152328261", "sources": ["legacy_import"], "evidence": spoofed},
            # Apple's support line, which spoofed calls show.
            {"number": "+18002752273", "sources": ["legacy_import"], "evidence": both},
            # Not a number the app can score.
            {"number": "+498943780834", "sources": ["legacy_import"], "evidence": both},
            {"number": "+13152328262", "sources": ["legacy_import"]},
        ]

        self.assertEqual(["+13152328257"], corroborated_spam(rows))

    def test_a_number_stays_in_one_split(self):
        numbers = [f"+1315232{line:04d}" for line in range(4000)]
        parts = {split: in_split(numbers, split) for split in SPLITS}

        self.assertEqual(sorted(numbers), sorted(number for part in parts.values() for number in part))
        self.assertEqual(sorted(parts["test"]), sorted(in_split(reversed(numbers), "test")))
        for split, share in (("train", 0.5), ("validation", 0.2), ("test", 0.3)):
            self.assertAlmostEqual(share, len(parts[split]) / len(numbers), delta=0.03)

    def test_random_clean_numbers_come_from_every_area_code(self):
        taken = random_valid_numbers("test", 50, set())[0]
        numbers = random_valid_numbers("test", 6000, {taken})

        self.assertEqual(6000, len(set(numbers)))
        self.assertNotIn(taken, numbers)
        self.assertEqual({"test"}, {split_of(number) for number in numbers})
        area_codes = {number[2:5] for number in numbers}
        self.assertEqual(set(load_all_valid_nanp_npas()), area_codes)
        self.assertGreater(len(area_codes), 400)
        self.assertLessEqual(TOLL_FREE_PREFIXES | {"315", "907"}, area_codes)
        exchanges = {int(number[5:8]) for number in numbers}
        self.assertFalse({211, 311, 411, 511, 611, 711, 811, 911} & exchanges)
        self.assertGreaterEqual(min(exchanges), 200)
        self.assertGreater(max(exchanges), 899)


class BudgetTest(unittest.TestCase):
    def test_the_threshold_is_the_lowest_one_inside_every_budget(self):
        # 4 in 1,000 at 0.9 fit a 0.5% budget, the ten at 0.8 don't.
        scores = [0.9] * 4 + [0.8] * 10 + [0.1] * 986
        share = CleanScores(scores, 0.005, interval=False)
        self.assertEqual(0.9, threshold_at_budget([share]))

        # The same 4 can't prove it: the top of their interval is over 1%.
        self.assertGreater(threshold_at_budget([CleanScores(scores, 0.005, interval=True)]), 0.9)

        # One reviewed number of ten at 0.95 is over 1%.
        reviewed = CleanScores([0.95] + [0.1] * 9, 0.01, interval=False)
        self.assertGreater(threshold_at_budget([share, reviewed]), 0.95)

    def test_the_guard_stops_a_model_that_spends_the_budget_on_toll_free_numbers(self):
        # One toll-free number in twenty is 0.1% of all of these, so the budget
        # alone lets a model flag them for nothing but the area code.
        clean = [f"+1{npa}23{line}" for npa in ("315", "716") for line in range(20000, 69000)]
        toll_free = [f"+180023{line}" for line in range(20000, 22000)]
        flagged = set(toll_free[::20])

        def score(number):
            return 0.9 if number in flagged else 0.1

        self.assertEqual(0.9, pick_threshold(score, clean + toll_free, [], "budget"))
        self.assertGreater(pick_threshold(score, clean + toll_free, [], "budget_and_toll_free_guard"), 0.9)

    def test_the_area_code_cannot_raise_a_score_past_the_gate(self):
        toll_free, invalid_exchange = "+18337214963", "+12021110000"
        by_area_code = stump("toll_free", 6.0)

        self.assertGreater(NumberScorer(by_area_code, area_code_gate=False).score(toll_free), 0.9)
        self.assertLess(NumberScorer(by_area_code).score(toll_free), 0.2)
        self.assertGreater(NumberScorer(stump("invalid_nxx", 6.0)).score(invalid_exchange), 0.9)

    def test_the_evaluator_fails_a_model_that_flags_clean_numbers(self):
        self.assertTrue(check_budget(stump("invalid_nxx", 6.0), 0.7, set(), count=2000))
        # Protection test's own clean sample is a 555 number, one of 64 reviewed.
        self.assertIn("+12125551234", reviewed_legitimate())
        self.assertFalse(check_budget(stump("nxx_555", 6.0), 0.7, set(), count=2000))

    def test_candidates_are_never_written_into_data(self):
        data = DB_FILE.parent
        for folder in (data, data / "candidates", data.parent / "scripts" / ".." / data.name):
            with (
                self.subTest(folder=str(folder)),
                mock.patch("sys.argv", ["train_budgeted_model.py", "--output-dir", str(folder)]),
                mock.patch.object(train_budgeted_model, "load_database", side_effect=AssertionError("training started")),
                contextlib.redirect_stderr(io.StringIO()) as errors,
            ):
                with self.assertRaises(SystemExit) as refused:
                    train_budgeted_model.main()
                self.assertEqual(2, refused.exception.code)
                self.assertIn("--output-dir", errors.getvalue())


if __name__ == "__main__":
    unittest.main()

"""Isolated tests for backend.scheduler; never touches the production DB."""

from __future__ import annotations

import json
import math
import os
import sqlite3
import sys
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

# Match server.py/store.py's existing backend-directory import convention.
BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from backend import scheduler


UTC = timezone.utc
T0 = datetime(2026, 12, 4, 8, 0, 0, tzinfo=UTC)


def seconds_between(start: datetime, iso_value: str) -> float:
    end = datetime.fromisoformat(iso_value.replace("Z", "+00:00"))
    return (end - start).total_seconds()


class PureSchedulingTests(unittest.TestCase):
    def test_rating_aliases_and_invalid_values(self) -> None:
        expected = {
            "Again": 1,
            "again": 1,
            "遗忘": 1,
            "忘记": 1,
            "Hard": 2,
            "困难": 2,
            "Good": 3,
            "良好": 3,
            "Easy": 4,
            "简单": 4,
            "1": 1,
            "4": 4,
        }
        for value, grade in expected.items():
            with self.subTest(value=value):
                self.assertEqual(scheduler.normalize_rating(value), grade)
        self.assertEqual(scheduler.normalize_rating(scheduler.Rating.GOOD), 3)
        for value in (None, True, False, 0, 5, -1, 1.5, "", "未知", [], {}):
            with self.subTest(invalid=value):
                with self.assertRaises(ValueError):
                    scheduler.normalize_rating(value)  # type: ignore[arg-type]

    def test_default_19_parameters_and_forgetting_curve(self) -> None:
        self.assertEqual(scheduler.FSRS_VERSION, "FSRS-5")
        self.assertEqual(len(scheduler.DEFAULT_PARAMETERS), 19)
        self.assertEqual(
            scheduler.DEFAULT_PARAMETERS,
            (
                0.40255,
                1.18385,
                3.173,
                15.69105,
                7.1949,
                0.5345,
                1.4604,
                0.0046,
                1.54575,
                0.1192,
                1.01925,
                1.9395,
                0.11,
                0.29605,
                2.2698,
                0.2315,
                2.9898,
                0.51655,
                0.6621,
            ),
        )
        # By definition R(S,S)=0.9 and I(0.9,S)=S before integer rounding.
        self.assertAlmostEqual(scheduler.retrievability(3.0, 3.0), 0.9, places=12)
        self.assertEqual(scheduler.next_interval_days(10.0), 10)
        for grade in range(1, 5):
            self.assertEqual(
                scheduler.initial_stability(grade),
                scheduler.DEFAULT_PARAMETERS[grade - 1],
            )
        self.assertEqual(scheduler.initial_difficulty(1), 7.1949)  # clamped to w4
        self.assertAlmostEqual(
            scheduler.initial_difficulty(3),
            7.1949 - math.exp(0.5345 * 2) + 1,
            places=12,
        )
        self.assertTrue(scheduler.FSRS_FORMULA_SOURCE.startswith("https://"))
        self.assertIn("4.1.0", scheduler.FSRS_PARAMETER_SOURCE)

    def test_first_review_for_all_four_ratings(self) -> None:
        expected_seconds = {"Again": 60.0, "Hard": 330.0, "Good": 600.0}
        for rating in ("Again", "Hard", "Good", "Easy"):
            with self.subTest(rating=rating):
                result = scheduler.schedule_fsrs(
                    scheduler.new_card("card-first"), rating, T0
                )
                self.assertEqual(result["algorithm"], "fsrs")
                self.assertEqual(result["fsrs_version"], "FSRS-5")
                self.assertEqual(result["rating_name"], rating)
                self.assertEqual(result["reps"], 1)
                self.assertEqual(result["lapses"], int(rating == "Again"))
                self.assertEqual(
                    result["stability"],
                    scheduler.DEFAULT_PARAMETERS[result["rating"] - 1],
                )
                self.assertIsNotNone(result["difficulty"])
                self.assertIsNotNone(result["due_at"])
                self.assertFalse(result["fuzz"])
                if rating == "Easy":
                    self.assertEqual(result["state"], "review")
                    self.assertIsNone(result["step"])
                    expected_days = round(
                        81
                        * scheduler.DEFAULT_PARAMETERS[3]
                        / 19
                        * (0.9**-2 - 1)
                    )
                    self.assertEqual(result["interval_days"], expected_days)
                    self.assertEqual(
                        seconds_between(T0, result["due_at"]),
                        expected_days * 86400,
                    )
                else:
                    self.assertEqual(result["state"], "learning")
                    self.assertEqual(result["step"], 1 if rating == "Good" else 0)
                    self.assertEqual(
                        seconds_between(T0, result["due_at"]), expected_seconds[rating]
                    )

    def test_new_learning_review_and_relearning_progression(self) -> None:
        first = scheduler.schedule_fsrs(scheduler.new_card("sequence"), "Good", T0)
        self.assertEqual((first["state"], first["step"]), ("learning", 1))

        second_time = datetime.fromisoformat(first["due_at"].replace("Z", "+00:00"))
        second = scheduler.schedule_fsrs(first, "Good", second_time)
        self.assertEqual(second["state"], "review")
        self.assertIsNone(second["step"])
        self.assertGreaterEqual(second["interval_days"], 1)

        third_time = datetime.fromisoformat(second["due_at"].replace("Z", "+00:00"))
        third = scheduler.schedule_fsrs(second, "忘记", third_time)
        self.assertEqual(third["state"], "relearning")
        self.assertEqual(third["step"], 0)
        self.assertEqual(seconds_between(third_time, third["due_at"]), 600)
        self.assertLess(third["stability"], second["stability"])
        self.assertEqual(third["lapses"], 1)
        self.assertEqual(third["streak"], 0)

        fourth_time = datetime.fromisoformat(third["due_at"].replace("Z", "+00:00"))
        fourth = scheduler.schedule_fsrs(third, "Good", fourth_time)
        self.assertEqual(fourth["state"], "review")
        self.assertIsNone(fourth["step"])
        self.assertEqual(fourth["reps"], 4)
        self.assertEqual(fourth["lapses"], 1)
        self.assertEqual(fourth["streak"], 1)

    def test_long_term_stability_and_difficulty_match_fsrs5_formula(self) -> None:
        w = scheduler.DEFAULT_PARAMETERS
        base = scheduler.Card(
            card_id="formula",
            state="review",
            stability=3.0,
            difficulty=5.0,
            due_at=T0 + timedelta(days=3),
            last_review_at=T0,
            reps=4,
        )
        for rating in ("Again", "Hard", "Good", "Easy"):
            with self.subTest(rating=rating):
                grade = scheduler.normalize_rating(rating)
                result = scheduler.schedule_fsrs(base, grade, T0 + timedelta(days=3))
                recall = (1 + 19 * 3 / (81 * 3)) ** -0.5
                self.assertAlmostEqual(result["retrievability"], recall, places=12)
                self.assertAlmostEqual(recall, 0.9, places=12)

                delta_d = -w[6] * (grade - 3)
                damped = 5.0 + delta_d * (10.0 - 5.0) / 9.0
                d0_easy = w[4] - math.exp(w[5] * 3) + 1.0
                expected_d = min(10.0, max(1.0, w[7] * d0_easy + (1 - w[7]) * damped))
                self.assertAlmostEqual(result["difficulty"], expected_d, places=12)

                if grade == 1:
                    long_term = (
                        w[11]
                        * 5.0**-w[12]
                        * ((3.0 + 1) ** w[13] - 1)
                        * math.exp(w[14] * (1 - recall))
                    )
                    expected_s = min(long_term, 3.0 * math.exp(-w[17] * w[18]))
                    self.assertEqual(result["state"], "relearning")
                    self.assertEqual(result["interval_seconds"], 600)
                else:
                    hard = w[15] if grade == 2 else 1.0
                    easy = w[16] if grade == 4 else 1.0
                    expected_s = 3.0 * (
                        1
                        + math.exp(w[8])
                        * (11 - 5.0)
                        * 3.0**-w[9]
                        * (math.exp(w[10] * (1 - recall)) - 1)
                        * hard
                        * easy
                    )
                    self.assertEqual(result["state"], "review")
                    expected_days = round(81 * expected_s / 19 * (0.9**-2 - 1))
                    self.assertEqual(result["interval_days"], max(1, expected_days))
                self.assertAlmostEqual(result["stability"], expected_s, places=12)

    def test_same_day_update_and_repeatability(self) -> None:
        w = scheduler.DEFAULT_PARAMETERS
        base = scheduler.Card(
            card_id="same-day",
            state="review",
            stability=3.0,
            difficulty=5.0,
            due_at=T0 + timedelta(days=3),
            last_review_at=T0,
        )
        now = T0 + timedelta(hours=1)
        first = scheduler.schedule_fsrs(base, "Good", now)
        second = scheduler.schedule_fsrs(base, 3, now.isoformat())
        self.assertEqual(first, second)
        self.assertEqual(first["elapsed_days"], 0)
        self.assertEqual(first["retrievability"], 1.0)
        self.assertAlmostEqual(
            first["stability"], 3.0 * math.exp(w[17] * (3 - 3 + w[18])), places=12
        )
        comparison = scheduler.compare_schedules(base, "Good", now)
        self.assertEqual(comparison["fsrs"], first)
        self.assertEqual(
            comparison["due_delta_seconds"],
            seconds_between(
                datetime.fromisoformat(comparison["legacy"]["due_at"].replace("Z", "+00:00")),
                comparison["fsrs"]["due_at"],
            ),
        )

    def test_legacy_fallback_and_again_reset(self) -> None:
        card = scheduler.new_card("legacy")
        expected = {"Again": 600, "Hard": 43200, "Good": 86400, "Easy": 345600}
        for rating, interval in expected.items():
            with self.subTest(rating=rating):
                result = scheduler.schedule_legacy(card, rating, T0)
                self.assertEqual(result["algorithm"], "legacy")
                self.assertEqual(result["legacy_version"], "legacy-v1")
                self.assertEqual(seconds_between(T0, result["due_at"]), interval)
                self.assertIsNone(result["stability"])
                self.assertIsNone(result["difficulty"])
        good = scheduler.schedule_legacy(card, "Good", T0)
        next_good = scheduler.schedule_legacy(good, "Good", T0 + timedelta(days=1))
        self.assertEqual(next_good["interval_days"], 2.5)
        forgotten = scheduler.schedule_legacy(
            next_good, "遗忘", T0 + timedelta(days=3, seconds=12)
        )
        self.assertEqual(forgotten["state"], "relearning")
        self.assertEqual(forgotten["interval_seconds"], 600)
        self.assertEqual(forgotten["streak"], 0)
        self.assertEqual(forgotten["lapses"], 1)

    def test_invalid_inputs_and_time_order(self) -> None:
        card = scheduler.new_card("invalid")
        with self.assertRaises(ValueError):
            scheduler.schedule_fsrs(card, "Good", T0, parameters=(1.0,) * 18)
        for retention in (0, 1, -0.1, 1.1, float("nan"), True):
            with self.subTest(retention=retention):
                with self.assertRaises(ValueError):
                    scheduler.schedule_fsrs(card, "Good", T0, desired_retention=retention)
        with self.assertRaises(ValueError):
            scheduler.schedule_fsrs(card, "Good", T0, learning_steps=(0,))
        with self.assertRaises(ValueError):
            scheduler.schedule_fsrs(card, "Good", T0, maximum_interval=0)
        with self.assertRaises(ValueError):
            scheduler.schedule_fsrs(card, "Good", "not-a-date")
        with self.assertRaises(ValueError):
            scheduler.schedule_fsrs(
                scheduler.Card(card_id="broken", state="review"), "Good", T0
            )
        learned = scheduler.schedule_fsrs(card, "Good", T0)
        with self.assertRaises(ValueError):
            scheduler.schedule_fsrs(learned, "Good", T0 - timedelta(seconds=1))
        with self.assertRaises(ValueError):
            scheduler.schedule_legacy(learned, "Good", T0 - timedelta(seconds=1))
        with self.assertRaises(ValueError):
            scheduler.new_card(" ")


class SQLiteShadowTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tempdir = tempfile.TemporaryDirectory(prefix="studyflow-scheduler-test-")
        self.db_path = Path(self.tempdir.name) / "isolated.sqlite3"
        self.conn = sqlite3.connect(self.db_path)
        self.conn.row_factory = sqlite3.Row
        self.conn.execute("PRAGMA foreign_keys = ON")
        scheduler.ensure_schema(self.conn)

    def tearDown(self) -> None:
        self.conn.close()
        self.tempdir.cleanup()

    def counts(self) -> tuple[int, int, int]:
        return (
            self.conn.execute("SELECT COUNT(*) FROM scheduler_review_event").fetchone()[0],
            self.conn.execute("SELECT COUNT(*) FROM scheduler_shadow_log").fetchone()[0],
            self.conn.execute("SELECT COUNT(*) FROM scheduler_card").fetchone()[0],
        )

    def test_schema_is_idempotent(self) -> None:
        scheduler.ensure_schema(self.conn)
        names = {
            row[0]
            for row in self.conn.execute(
                "SELECT name FROM sqlite_master WHERE type='table' AND name LIKE 'scheduler_%'"
            )
        }
        self.assertEqual(
            names,
            {
                "scheduler_card",
                "scheduler_review_event",
                "scheduler_shadow_log",
                "scheduler_config",
                "scheduler_config_history",
            },
        )
        self.assertEqual(scheduler.get_active_engine(conn=self.conn), "legacy")

    def test_shadow_stores_both_results_and_again_is_fast(self) -> None:
        result = scheduler.record_review(
            "shadow-card",
            "忘记",
            reviewed_at=T0,
            event_id="evt-forgot",
            conn=self.conn,
        )
        self.assertEqual(result["active_engine"], "legacy")
        self.assertEqual(result["selected"]["algorithm"], "legacy")
        self.assertEqual(result["legacy"]["algorithm"], "legacy")
        self.assertEqual(result["fsrs"]["algorithm"], "fsrs")
        self.assertEqual(result["legacy"]["rating"], 1)
        self.assertEqual(result["fsrs"]["rating_name"], "Again")
        self.assertEqual(result["legacy"]["due_at"], result["selected"]["due_at"])
        self.assertEqual(result["fsrs"]["interval_seconds"], 60)
        self.assertEqual(result["legacy"]["interval_seconds"], 600)
        self.assertEqual(result["due_delta_seconds"], -540)
        self.assertEqual(self.counts(), (1, 1, 2))

        raw = self.conn.execute(
            "SELECT legacy_result, fsrs_result FROM scheduler_shadow_log WHERE event_id='evt-forgot'"
        ).fetchone()
        self.assertEqual(json.loads(raw["legacy_result"])["algorithm"], "legacy")
        self.assertEqual(json.loads(raw["fsrs_result"])["algorithm"], "fsrs")
        self.assertNotEqual(raw["legacy_result"], raw["fsrs_result"])
        self.assertEqual(len(scheduler.list_shadow_logs(conn=self.conn)), 1)
        self.assertEqual(scheduler.list_review_history(conn=self.conn)[0]["seq"], 1)
        self.assertEqual(
            scheduler.get_card_state("shadow-card", conn=self.conn)["algorithm"],
            "legacy",
        )
        # Legacy remains production until explicitly switched.
        self.assertEqual(
            scheduler.list_due_cards(now=T0 + timedelta(seconds=599), conn=self.conn),
            [],
        )
        due = scheduler.list_due_cards(now=T0 + timedelta(minutes=10), conn=self.conn)
        self.assertEqual([item["card_id"] for item in due], ["shadow-card"])
        fsrs_due = scheduler.list_due_cards(
            now=T0 + timedelta(seconds=60), engine="fsrs", conn=self.conn
        )
        self.assertEqual([item["card_id"] for item in fsrs_due], ["shadow-card"])

    def test_switch_and_rollback_do_not_rewrite_any_history(self) -> None:
        original = scheduler.record_review(
            "rollback-card", "Good", reviewed_at=T0, event_id="evt-original", conn=self.conn
        )
        self.assertEqual(original["selected"]["algorithm"], "legacy")
        events_before = self.conn.execute(
            "SELECT * FROM scheduler_review_event ORDER BY rowid"
        ).fetchall()
        shadows_before = self.conn.execute(
            "SELECT * FROM scheduler_shadow_log ORDER BY rowid"
        ).fetchall()
        legacy_before = scheduler.get_card_state(
            "rollback-card", engine="legacy", conn=self.conn
        )
        fsrs_before = scheduler.get_card_state("rollback-card", engine="fsrs", conn=self.conn)

        switched = scheduler.set_active_engine(
            "fsrs", changed_at=T0 + timedelta(minutes=11), reason="shadow rollout", conn=self.conn
        )
        self.assertTrue(switched["changed"])
        self.assertEqual(switched["previous_engine"], "legacy")
        self.assertEqual(scheduler.get_active_engine(conn=self.conn), "fsrs")
        selected = scheduler.get_card_state("rollback-card", conn=self.conn)
        self.assertEqual(selected["algorithm"], "fsrs")
        self.assertEqual(selected["due_at"], fsrs_before["due_at"])
        self.assertEqual(
            [item["card_id"] for item in scheduler.list_due_cards(now=T0 + timedelta(minutes=10), conn=self.conn)],
            ["rollback-card"],
        )
        self.assertEqual(
            scheduler.list_due_cards(
                now=T0 + timedelta(minutes=10), engine="legacy", conn=self.conn
            ),
            [],
        )

        rolled_back = scheduler.set_active_engine(
            "legacy", changed_at=T0 + timedelta(minutes=12), reason="rollback", conn=self.conn
        )
        self.assertTrue(rolled_back["changed"])
        self.assertEqual(rolled_back["previous_engine"], "fsrs")
        self.assertEqual(scheduler.get_active_engine(conn=self.conn), "legacy")
        self.assertEqual(
            scheduler.get_card_state("rollback-card", conn=self.conn)["due_at"],
            legacy_before["due_at"],
        )
        self.assertEqual(
            scheduler.list_due_cards(now=T0 + timedelta(minutes=10), conn=self.conn), []
        )

        events_after = self.conn.execute(
            "SELECT * FROM scheduler_review_event ORDER BY rowid"
        ).fetchall()
        shadows_after = self.conn.execute(
            "SELECT * FROM scheduler_shadow_log ORDER BY rowid"
        ).fetchall()
        self.assertEqual([tuple(row) for row in events_after], [tuple(row) for row in events_before])
        self.assertEqual([tuple(row) for row in shadows_after], [tuple(row) for row in shadows_before])
        self.assertEqual(
            scheduler.get_card_state("rollback-card", engine="fsrs", conn=self.conn),
            fsrs_before,
        )
        history = scheduler.list_config_history(conn=self.conn)
        self.assertEqual(len(history), 2)
        self.assertEqual(history[0]["active_engine"], "legacy")
        self.assertEqual(history[0]["reason"], "rollback")
        self.assertEqual(history[1]["active_engine"], "fsrs")
        unchanged = scheduler.set_active_engine(
            "legacy", changed_at=T0 + timedelta(minutes=13), conn=self.conn
        )
        self.assertFalse(unchanged["changed"])
        self.assertEqual(len(scheduler.list_config_history(conn=self.conn)), 2)

    def test_duplicate_idempotency_and_sequence_guards(self) -> None:
        first = scheduler.record_review(
            "ordered", "Good", reviewed_at=T0, event_id="evt-1", conn=self.conn
        )
        before_counts = self.counts()
        before_states = self.conn.execute(
            "SELECT * FROM scheduler_card ORDER BY card_id, engine"
        ).fetchall()
        duplicate = scheduler.record_review(
            "ordered", 3, reviewed_at=T0.isoformat(), event_id="evt-1", conn=self.conn
        )
        self.assertTrue(duplicate["duplicate"])
        self.assertFalse(first["duplicate"])
        self.assertEqual(duplicate["selected"], first["selected"])
        self.assertEqual(duplicate["created_at"], first["created_at"])
        self.assertEqual(self.counts(), before_counts)
        self.assertEqual(
            [tuple(row) for row in self.conn.execute(
                "SELECT * FROM scheduler_card ORDER BY card_id, engine"
            ).fetchall()],
            [tuple(row) for row in before_states],
        )

        with self.assertRaisesRegex(ValueError, "different review"):
            scheduler.record_review(
                "ordered", "Easy", reviewed_at=T0, event_id="evt-1", conn=self.conn
            )
        with self.assertRaisesRegex(ValueError, "out-of-order"):
            scheduler.record_review(
                "ordered",
                "Good",
                reviewed_at=T0 - timedelta(microseconds=1),
                event_id="evt-0",
                conn=self.conn,
            )
        self.assertEqual(self.counts(), before_counts)

        # Equal timestamps are ordered by the per-card sequence; later events
        # must not be silently sorted ahead of an existing event.
        second = scheduler.record_review(
            "ordered", "Good", reviewed_at=T0, event_id="evt-2", conn=self.conn
        )
        self.assertEqual(second["seq"], 2)
        self.assertEqual(second["fsrs"]["state"], "review")
        self.assertEqual(second["fsrs"]["reps"], 2)
        third = scheduler.record_review(
            "ordered",
            "Again",
            reviewed_at=T0 + timedelta(days=1),
            event_id="evt-3",
            conn=self.conn,
        )
        self.assertEqual(third["seq"], 3)
        self.assertEqual(third["fsrs"]["reps"], 3)
        self.assertEqual(self.counts(), (3, 3, 2))

    def test_store_connection_path_and_due_order(self) -> None:
        isolated = Path(self.tempdir.name) / "store-owned" / "store.sqlite3"
        with mock.patch.dict(os.environ, {"STUDYFLOW_DB": str(isolated)}):
            registered = scheduler.register_card("b-card", due_at=T0)
            self.assertEqual(registered["state"], "new")
            scheduler.register_card("a-card", due_at=T0)
            due = scheduler.list_due_cards(now=T0)
            self.assertEqual([item["card_id"] for item in due], ["a-card", "b-card"])
            result = scheduler.record_review(
                "a-card", "遗忘", reviewed_at=T0, event_id="store-event"
            )
            self.assertEqual(result["fsrs"]["rating_name"], "Again")
            self.assertEqual(scheduler.list_review_history("a-card")[0]["event_id"], "store-event")
        self.assertTrue(isolated.exists())


if __name__ == "__main__":
    unittest.main()

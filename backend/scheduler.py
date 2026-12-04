"""StudyFlow B6 scheduling core (standard library only).

This module decides *when* a card is reviewed.  It never imports or changes the
five-factor mastery scoring in ``scoring.py``.

Model/version provenance
------------------------
* FSRS-5 formulas: https://github.com/open-spaced-repetition/awesome-fsrs/wiki/The-Algorithm#fsrs-5
  (retrieved 2026-12-04; forgetting curve, D0, mean-reverted difficulty,
  short-term stability, and post-forgetting/post-recall stability).
* The 19 default weights and the step policy are cross-checked against py-fsrs
  4.1.0: https://pypi.org/project/fsrs/4.1.0/ .  This is FSRS-5, not FSRS-6/7.
* ``legacy`` is a deliberately small, deterministic project fallback.  It is
  not FSRS and is not represented as a full SM-2 implementation.

The public scheduling functions are pure.  Persistence helpers create their own
``scheduler_*`` tables, so the lead can integrate without changing schema.sql.
Every review advances two independent timelines and stores both results.  The
production engine is selected only at read/response time; rollback never
rewrites review or shadow history.
"""

from __future__ import annotations

import json
import math
import sqlite3
import threading
import uuid
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from enum import IntEnum
from typing import Any, Iterator, Mapping, Sequence

try:  # Works both as ``backend.scheduler`` and with backend/ on sys.path.
    from . import store
except ImportError:  # pragma: no cover - integration import style
    import store  # type: ignore


FSRS_VERSION = "FSRS-5"
FSRS_FORMULA_SOURCE = (
    "https://github.com/open-spaced-repetition/awesome-fsrs/wiki/"
    "The-Algorithm#fsrs-5"
)
FSRS_PARAMETER_SOURCE = "py-fsrs 4.1.0 Scheduler defaults"

# w[0]..w[18], in the order defined by the public FSRS-5 formula.
DEFAULT_PARAMETERS: tuple[float, ...] = (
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
)
FSRS5_DEFAULT_PARAMETERS = DEFAULT_PARAMETERS
DEFAULT_DESIRED_RETENTION = 0.9
DEFAULT_LEARNING_STEPS: tuple[float, ...] = (60.0, 600.0)
DEFAULT_RELEARNING_STEPS: tuple[float, ...] = (600.0,)
DEFAULT_MAXIMUM_INTERVAL = 36500
STABILITY_MIN = 0.001
SECONDS_PER_DAY = 86400.0
ENGINES = ("legacy", "fsrs")
DEFAULT_ACTIVE_ENGINE = "legacy"  # Safe initial shadow rollout; opt in to FSRS.
CARD_STATES = ("new", "learning", "review", "relearning")
_WRITE_LOCK = threading.RLock()


class Rating(IntEnum):
    """The four FSRS grades; numeric values are part of the public formula."""

    AGAIN = 1
    HARD = 2
    GOOD = 3
    EASY = 4


_RATING_ALIASES = {
    "again": Rating.AGAIN,
    "遗忘": Rating.AGAIN,
    "忘记": Rating.AGAIN,
    "重来": Rating.AGAIN,
    "hard": Rating.HARD,
    "困难": Rating.HARD,
    "good": Rating.GOOD,
    "良好": Rating.GOOD,
    "easy": Rating.EASY,
    "简单": Rating.EASY,
}
_RATING_NAMES = {
    Rating.AGAIN: "Again",
    Rating.HARD: "Hard",
    Rating.GOOD: "Good",
    Rating.EASY: "Easy",
}


@dataclass(frozen=True)
class Card:
    """Serializable scheduler state for one card on one engine timeline."""

    card_id: str
    state: str = "new"
    step: int | None = None
    stability: float | None = None
    difficulty: float | None = None
    due_at: datetime | None = None
    last_review_at: datetime | None = None
    reps: int = 0
    lapses: int = 0
    streak: int = 0
    interval_seconds: float = 0.0

    def to_dict(self) -> dict[str, Any]:
        return {
            "card_id": self.card_id,
            "state": self.state,
            "step": self.step,
            "stability": self.stability,
            "difficulty": self.difficulty,
            "due_at": _format_time(self.due_at) if self.due_at else None,
            "last_review_at": (
                _format_time(self.last_review_at) if self.last_review_at else None
            ),
            "reps": self.reps,
            "lapses": self.lapses,
            "streak": self.streak,
            "interval_seconds": self.interval_seconds,
            "interval_days": self.interval_seconds / SECONDS_PER_DAY,
        }


# ----------------------------- validation/time -----------------------------


def normalize_rating(value: Rating | int | str) -> int:
    """Return 1..4; both “遗忘” and “忘记” are unconditionally Again."""

    if isinstance(value, bool):
        raise ValueError("rating must be Again/Hard/Good/Easy or 1..4")
    if isinstance(value, (Rating, int)):
        rating = int(value)
        if rating in _RATING_NAMES:
            return rating
        raise ValueError(f"invalid rating: {value!r}")
    if isinstance(value, str):
        text = value.strip()
        alias = _RATING_ALIASES.get(text.lower())
        if alias is not None:
            return int(alias)
        if text in {"1", "2", "3", "4"}:
            return int(text)
    raise ValueError(f"invalid rating: {value!r}")


def rating_name(value: Rating | int | str) -> str:
    return _RATING_NAMES[Rating(normalize_rating(value))]


def _as_utc(value: datetime | str | None = None) -> datetime:
    if value is None:
        return datetime.now(timezone.utc)
    if isinstance(value, str):
        text = value.strip()
        if text.endswith(("Z", "z")):
            text = text[:-1] + "+00:00"
        try:
            value = datetime.fromisoformat(text)
        except ValueError as exc:
            raise ValueError(f"invalid ISO datetime: {value!r}") from exc
    if not isinstance(value, datetime):
        raise ValueError("datetime must be a datetime or ISO-8601 string")
    # Naive values are interpreted as UTC, never as the host's local timezone.
    if value.tzinfo is None:
        return value.replace(tzinfo=timezone.utc)
    return value.astimezone(timezone.utc)


def _format_time(value: datetime) -> str:
    return _as_utc(value).isoformat(timespec="microseconds").replace("+00:00", "Z")


def _card_id(value: Any) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ValueError("card_id must be a non-empty string")
    return value.strip()


def _engine(value: Any) -> str:
    if not isinstance(value, str) or value.strip().lower() not in ENGINES:
        raise ValueError("engine must be 'legacy' or 'fsrs'")
    return value.strip().lower()


def _limit(value: Any) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= 1000:
        raise ValueError("limit must be an integer between 1 and 1000")
    return value


def new_card(card_id: str = "preview", due_at: datetime | str | None = None) -> Card:
    return Card(card_id=_card_id(card_id), due_at=_as_utc(due_at) if due_at else None)


def _coerce_card(card: Card | Mapping[str, Any] | None) -> Card:
    if card is None:
        return new_card()
    if isinstance(card, Card):
        result = card
    elif isinstance(card, Mapping):
        due = card.get("due_at")
        last = card.get("last_review_at")
        stability = card.get("stability")
        difficulty = card.get("difficulty")
        interval = card.get("interval_seconds")
        if interval is None:
            interval = float(card.get("interval_days", 0.0)) * SECONDS_PER_DAY
        result = Card(
            card_id=_card_id(card.get("card_id", "preview")),
            state=str(card.get("state", "new")),
            step=card.get("step"),
            stability=float(stability) if stability is not None else None,
            difficulty=float(difficulty) if difficulty is not None else None,
            due_at=_as_utc(due) if due else None,
            last_review_at=_as_utc(last) if last else None,
            reps=int(card.get("reps", 0)),
            lapses=int(card.get("lapses", 0)),
            streak=int(card.get("streak", 0)),
            interval_seconds=float(interval),
        )
    else:
        raise ValueError("card must be a Card, mapping, or None")

    _card_id(result.card_id)
    if result.state not in CARD_STATES:
        raise ValueError(f"invalid card state: {result.state!r}")
    if result.state == "new":
        if result.last_review_at is not None or result.stability is not None:
            raise ValueError("new card cannot have review memory")
    elif result.state in {"learning", "relearning"}:
        if isinstance(result.step, bool) or not isinstance(result.step, int) or result.step < 0:
            raise ValueError("learning/relearning step must be a non-negative integer")
    if min(result.reps, result.lapses, result.streak) < 0:
        raise ValueError("review counters cannot be negative")
    if not math.isfinite(result.interval_seconds) or result.interval_seconds < 0:
        raise ValueError("interval_seconds must be finite and non-negative")
    for name, number in (("stability", result.stability), ("difficulty", result.difficulty)):
        if number is not None and not math.isfinite(number):
            raise ValueError(f"{name} must be finite")
    return result


def _parameters(parameters: Sequence[float]) -> tuple[float, ...]:
    if isinstance(parameters, (str, bytes)):
        raise ValueError("FSRS requires exactly 19 numeric parameters")
    try:
        values = tuple(float(item) for item in parameters)
    except (TypeError, ValueError) as exc:
        raise ValueError("FSRS parameters must be numeric") from exc
    if len(values) != 19 or not all(math.isfinite(item) for item in values):
        raise ValueError("FSRS-5 requires exactly 19 finite parameters")
    if min(values[0:4]) < STABILITY_MIN:
        raise ValueError("initial stability parameters must be >= 0.001")
    return values


def _steps(steps: Sequence[float], name: str) -> tuple[float, ...]:
    try:
        values = tuple(float(item) for item in steps)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"{name} must contain seconds") from exc
    if any(not math.isfinite(item) or item <= 0 for item in values):
        raise ValueError(f"{name} must contain positive finite seconds")
    return values


def _validate_fsrs_options(
    parameters: Sequence[float],
    desired_retention: float,
    learning_steps: Sequence[float],
    relearning_steps: Sequence[float],
    maximum_interval: int,
) -> tuple[tuple[float, ...], float, tuple[float, ...], tuple[float, ...], int]:
    w = _parameters(parameters)
    if isinstance(desired_retention, bool):
        raise ValueError("desired_retention must be between 0 and 1")
    retention = float(desired_retention)
    if not 0 < retention < 1 or not math.isfinite(retention):
        raise ValueError("desired_retention must be between 0 and 1")
    if (
        isinstance(maximum_interval, bool)
        or not isinstance(maximum_interval, int)
        or maximum_interval < 1
    ):
        raise ValueError("maximum_interval must be a positive integer")
    return (
        w,
        retention,
        _steps(learning_steps, "learning_steps"),
        _steps(relearning_steps, "relearning_steps"),
        maximum_interval,
    )


# -------------------------------- FSRS-5 -----------------------------------


def retrievability(elapsed_days: int | float, stability: float) -> float:
    """FSRS-5 R(t,S) = (1 + 19*t/(81*S))^-1/2."""

    if elapsed_days < 0 or stability <= 0 or not math.isfinite(stability):
        raise ValueError("elapsed_days must be >= 0 and stability must be positive")
    return (1.0 + (19.0 * elapsed_days) / (81.0 * stability)) ** -0.5


def next_interval_days(
    stability: float,
    desired_retention: float = DEFAULT_DESIRED_RETENTION,
    maximum_interval: int = DEFAULT_MAXIMUM_INTERVAL,
) -> int:
    """FSRS-5 I(r,S), rounded to whole days and bounded to [1, maximum]."""

    if stability <= 0 or not math.isfinite(stability):
        raise ValueError("stability must be positive and finite")
    if not 0 < desired_retention < 1:
        raise ValueError("desired_retention must be between 0 and 1")
    raw = (81.0 * stability / 19.0) * (desired_retention**-2.0 - 1.0)
    return min(max(round(raw), 1), maximum_interval)


def initial_stability(rating: Rating | int | str, parameters: Sequence[float] = DEFAULT_PARAMETERS) -> float:
    w = _parameters(parameters)
    return max(STABILITY_MIN, w[normalize_rating(rating) - 1])


def initial_difficulty(rating: Rating | int | str, parameters: Sequence[float] = DEFAULT_PARAMETERS) -> float:
    """D0(G) = w4 - exp(w5*(G-1)) + 1, clamped to [1, 10]."""

    w = _parameters(parameters)
    grade = normalize_rating(rating)
    return min(10.0, max(1.0, w[4] - math.exp(w[5] * (grade - 1)) + 1.0))


def _next_difficulty(difficulty: float, grade: int, w: Sequence[float]) -> float:
    delta_d = -w[6] * (grade - 3)
    damped = difficulty + delta_d * (10.0 - difficulty) / 9.0
    d0_easy_unclamped = w[4] - math.exp(w[5] * 3) + 1.0
    return min(10.0, max(1.0, w[7] * d0_easy_unclamped + (1.0 - w[7]) * damped))


def _next_stability(
    card: Card,
    grade: int,
    elapsed_days: int,
    w: Sequence[float],
) -> tuple[float, float]:
    assert card.stability is not None and card.difficulty is not None
    stability = card.stability
    difficulty = card.difficulty
    if stability < STABILITY_MIN or not 1.0 <= difficulty <= 10.0:
        raise ValueError("stored FSRS memory state is out of bounds")
    recall = retrievability(elapsed_days, stability)

    if elapsed_days == 0:
        # FSRS-5 short-term update S' = S*exp(w17*(G-3+w18)).
        updated = stability * math.exp(w[17] * (grade - 3 + w[18]))
    elif grade == int(Rating.AGAIN):
        long_term = (
            w[11]
            * difficulty**-w[12]
            * ((stability + 1.0) ** w[13] - 1.0)
            * math.exp(w[14] * (1.0 - recall))
        )
        post_forgetting_cap = stability * math.exp(-w[17] * w[18])
        updated = min(long_term, post_forgetting_cap)
    else:
        hard_penalty = w[15] if grade == int(Rating.HARD) else 1.0
        easy_bonus = w[16] if grade == int(Rating.EASY) else 1.0
        updated = stability * (
            1.0
            + math.exp(w[8])
            * (11.0 - difficulty)
            * stability**-w[9]
            * (math.exp(w[10] * (1.0 - recall)) - 1.0)
            * hard_penalty
            * easy_bonus
        )
    return max(STABILITY_MIN, updated), recall


def _step_interval(
    state: str,
    step: int,
    grade: int,
    steps: Sequence[float],
) -> tuple[str, int | None, float | None]:
    """Return (state, step, seconds); None seconds means graduate to review."""

    if not steps or (step >= len(steps) and grade != int(Rating.AGAIN)):
        return "review", None, None
    if grade == int(Rating.AGAIN):
        return state, 0, steps[0]
    if grade == int(Rating.HARD):
        if step == 0 and len(steps) == 1:
            seconds = steps[0] * 1.5
        elif step == 0 and len(steps) >= 2:
            seconds = (steps[0] + steps[1]) / 2.0
        else:
            seconds = steps[step]
        return state, step, seconds
    if grade == int(Rating.GOOD):
        if step + 1 == len(steps):
            return "review", None, None
        return state, step + 1, steps[step + 1]
    if grade == int(Rating.EASY):
        return "review", None, None
    raise AssertionError("normalize_rating validated the grade")


def schedule_fsrs(
    card: Card | Mapping[str, Any] | None,
    rating: Rating | int | str,
    reviewed_at: datetime | str | None = None,
    *,
    parameters: Sequence[float] = DEFAULT_PARAMETERS,
    desired_retention: float = DEFAULT_DESIRED_RETENTION,
    learning_steps: Sequence[float] = DEFAULT_LEARNING_STEPS,
    relearning_steps: Sequence[float] = DEFAULT_RELEARNING_STEPS,
    maximum_interval: int = DEFAULT_MAXIMUM_INTERVAL,
) -> dict[str, Any]:
    """Advance one card with FSRS-5; no I/O, randomness, or global mutation."""

    current = _coerce_card(card)
    grade = normalize_rating(rating)
    now = _as_utc(reviewed_at)
    w, retention, learn, relearn, maximum = _validate_fsrs_options(
        parameters, desired_retention, learning_steps, relearning_steps, maximum_interval
    )

    if current.state == "new":
        if current.difficulty is not None:
            raise ValueError("new card cannot have difficulty")
        stability = initial_stability(grade, w)
        difficulty = initial_difficulty(grade, w)
        elapsed_days = 0
        recall = None
        state, step = "learning", 0
    else:
        if current.stability is None or current.difficulty is None or current.last_review_at is None:
            raise ValueError("reviewed FSRS card requires stability/difficulty/last_review_at")
        elapsed_seconds = (now - current.last_review_at).total_seconds()
        if elapsed_seconds < 0:
            raise ValueError("reviewed_at cannot precede last_review_at")
        elapsed_days = int(elapsed_seconds // SECONDS_PER_DAY)
        stability, recall = _next_stability(current, grade, elapsed_days, w)
        difficulty = _next_difficulty(current.difficulty, grade, w)
        state = current.state
        step = current.step

    if state == "learning":
        assert step is not None
        state, step, seconds = _step_interval(state, step, grade, learn)
    elif state == "review":
        step = None
        if grade == int(Rating.AGAIN) and relearn:
            state, step = "relearning", 0
            seconds = relearn[0]
        else:
            seconds = None
    elif state == "relearning":
        assert step is not None
        state, step, seconds = _step_interval(state, step, grade, relearn)
    else:  # pragma: no cover - all non-new states handled above
        raise ValueError(f"unsupported FSRS state: {state}")

    if seconds is None:
        interval_days = next_interval_days(stability, retention, maximum)
        seconds = interval_days * SECONDS_PER_DAY
    updated = Card(
        card_id=current.card_id,
        state=state,
        step=step,
        stability=stability,
        difficulty=difficulty,
        due_at=now + timedelta(seconds=seconds),
        last_review_at=now,
        reps=current.reps + 1,
        lapses=current.lapses + int(grade == int(Rating.AGAIN)),
        streak=0 if grade == int(Rating.AGAIN) else current.streak + 1,
        interval_seconds=float(seconds),
    )
    result = updated.to_dict()
    result.update(
        {
            "algorithm": "fsrs",
            "fsrs_version": FSRS_VERSION,
            "rating": grade,
            "rating_name": rating_name(grade),
            "elapsed_days": elapsed_days,
            "retrievability": recall,
            "desired_retention": retention,
            "parameters": list(w),
            "parameter_source": FSRS_PARAMETER_SOURCE,
            "formula_source": FSRS_FORMULA_SOURCE,
            "fuzz": False,
        }
    )
    return result


# --------------------------- deterministic legacy --------------------------


def schedule_legacy(
    card: Card | Mapping[str, Any] | None,
    rating: Rating | int | str,
    reviewed_at: datetime | str | None = None,
    *,
    maximum_interval: int = DEFAULT_MAXIMUM_INTERVAL,
) -> dict[str, Any]:
    """Advance the transparent ``legacy-v1`` hand-written fallback.

    Again always resets the streak and is due in 10 minutes.  Otherwise the
    interval is Hard=max(0.5 day, 1.2x), Good=1 day initially then 2.5x, and
    Easy=4 days initially then 3x.  This intentionally simple comparator is
    **not** FSRS and makes no claim to be a complete SM-2 algorithm.
    """

    current = _coerce_card(card)
    grade = normalize_rating(rating)
    now = _as_utc(reviewed_at)
    if current.last_review_at and now < current.last_review_at:
        raise ValueError("reviewed_at cannot precede last_review_at")
    if isinstance(maximum_interval, bool) or not isinstance(maximum_interval, int) or maximum_interval < 1:
        raise ValueError("maximum_interval must be a positive integer")

    previous_days = current.interval_seconds / SECONDS_PER_DAY
    if grade == int(Rating.AGAIN):
        state = "relearning"
        step = 0
        seconds = 600.0
    else:
        state = "review"
        step = None
        if grade == int(Rating.HARD):
            days = max(0.5, previous_days * 1.2)
        elif grade == int(Rating.GOOD):
            days = 1.0 if previous_days <= 0 else previous_days * 2.5
        else:
            days = 4.0 if previous_days <= 0 else previous_days * 3.0
        days = min(max(days, 1.0 / SECONDS_PER_DAY), float(maximum_interval))
        seconds = days * SECONDS_PER_DAY

    updated = Card(
        card_id=current.card_id,
        state=state,
        step=step,
        stability=None,
        difficulty=None,
        due_at=now + timedelta(seconds=seconds),
        last_review_at=now,
        reps=current.reps + 1,
        lapses=current.lapses + int(grade == int(Rating.AGAIN)),
        streak=0 if grade == int(Rating.AGAIN) else current.streak + 1,
        interval_seconds=float(seconds),
    )
    result = updated.to_dict()
    result.update(
        {
            "algorithm": "legacy",
            "legacy_version": "legacy-v1",
            "rating": grade,
            "rating_name": rating_name(grade),
            "elapsed_days": (
                int((now - current.last_review_at).total_seconds() // SECONDS_PER_DAY)
                if current.last_review_at
                else 0
            ),
        }
    )
    return result


def compare_schedules(
    card: Card | Mapping[str, Any] | None,
    rating: Rating | int | str,
    reviewed_at: datetime | str | None = None,
) -> dict[str, Any]:
    """Pure one-step preview with identical input and timestamp for both engines."""

    current = _coerce_card(card)
    now = _as_utc(reviewed_at)
    legacy = schedule_legacy(current, rating, now)
    fsrs = schedule_fsrs(current, rating, now)
    return {
        "card_id": current.card_id,
        "rating": normalize_rating(rating),
        "rating_name": rating_name(rating),
        "reviewed_at": _format_time(now),
        "legacy": legacy,
        "fsrs": fsrs,
        "due_delta_seconds": (
            _as_utc(fsrs["due_at"]) - _as_utc(legacy["due_at"])
        ).total_seconds(),
    }


# -------------------------- opt-in SQLite persistence -----------------------


_SCHEMA = """
CREATE TABLE IF NOT EXISTS scheduler_card (
    card_id TEXT NOT NULL,
    engine TEXT NOT NULL CHECK (engine IN ('legacy', 'fsrs')),
    state TEXT NOT NULL CHECK (state IN ('new', 'learning', 'review', 'relearning')),
    step INTEGER,
    stability REAL,
    difficulty REAL,
    due_at TEXT,
    last_review_at TEXT,
    reps INTEGER NOT NULL DEFAULT 0,
    lapses INTEGER NOT NULL DEFAULT 0,
    streak INTEGER NOT NULL DEFAULT 0,
    interval_seconds REAL NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (card_id, engine)
);
CREATE INDEX IF NOT EXISTS idx_scheduler_card_due
    ON scheduler_card(engine, due_at, card_id);

CREATE TABLE IF NOT EXISTS scheduler_review_event (
    event_id TEXT PRIMARY KEY,
    card_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    rating INTEGER NOT NULL CHECK (rating BETWEEN 1 AND 4),
    rating_name TEXT NOT NULL,
    reviewed_at TEXT NOT NULL,
    created_at TEXT NOT NULL,
    UNIQUE (card_id, seq)
);
CREATE INDEX IF NOT EXISTS idx_scheduler_review_card
    ON scheduler_review_event(card_id, seq);

CREATE TABLE IF NOT EXISTS scheduler_shadow_log (
    event_id TEXT PRIMARY KEY REFERENCES scheduler_review_event(event_id),
    card_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    active_engine TEXT NOT NULL CHECK (active_engine IN ('legacy', 'fsrs')),
    legacy_result TEXT NOT NULL,
    fsrs_result TEXT NOT NULL,
    selected_result TEXT NOT NULL,
    due_delta_seconds REAL NOT NULL,
    created_at TEXT NOT NULL,
    UNIQUE (card_id, seq)
);
CREATE INDEX IF NOT EXISTS idx_scheduler_shadow_card
    ON scheduler_shadow_log(card_id, seq);

CREATE TABLE IF NOT EXISTS scheduler_config (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    active_engine TEXT NOT NULL CHECK (active_engine IN ('legacy', 'fsrs')),
    revision INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);
INSERT OR IGNORE INTO scheduler_config(id, active_engine, revision, updated_at)
    VALUES (1, 'legacy', 0, '1970-01-01T00:00:00.000000Z');

CREATE TABLE IF NOT EXISTS scheduler_config_history (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    previous_engine TEXT CHECK (previous_engine IN ('legacy', 'fsrs')),
    active_engine TEXT NOT NULL CHECK (active_engine IN ('legacy', 'fsrs')),
    reason TEXT NOT NULL DEFAULT '',
    changed_at TEXT NOT NULL
);
"""


def ensure_schema(conn: sqlite3.Connection) -> None:
    """Create only scheduler-owned tables; safe to call repeatedly."""

    if not isinstance(conn, sqlite3.Connection):
        raise ValueError("conn must be sqlite3.Connection")
    conn.executescript(_SCHEMA)


@contextmanager
def _db(conn: sqlite3.Connection | None) -> Iterator[sqlite3.Connection]:
    owned = conn is None
    database = store._connect() if owned else conn
    assert database is not None
    try:
        ensure_schema(database)
        yield database
    finally:
        if owned:
            database.close()


def _row_to_card(row: sqlite3.Row) -> Card:
    return Card(
        card_id=row["card_id"],
        state=row["state"],
        step=row["step"],
        stability=row["stability"],
        difficulty=row["difficulty"],
        due_at=_as_utc(row["due_at"]) if row["due_at"] else None,
        last_review_at=_as_utc(row["last_review_at"]) if row["last_review_at"] else None,
        reps=row["reps"],
        lapses=row["lapses"],
        streak=row["streak"],
        interval_seconds=row["interval_seconds"],
    )


def _load_card(database: sqlite3.Connection, card_id: str, engine: str) -> Card:
    row = database.execute(
        "SELECT * FROM scheduler_card WHERE card_id=? AND engine=?", (card_id, engine)
    ).fetchone()
    return _row_to_card(row) if row else new_card(card_id)


def _save_card(database: sqlite3.Connection, result: Mapping[str, Any], now: str) -> None:
    database.execute(
        """
        INSERT INTO scheduler_card(
            card_id, engine, state, step, stability, difficulty, due_at,
            last_review_at, reps, lapses, streak, interval_seconds, updated_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT(card_id, engine) DO UPDATE SET
            state=excluded.state, step=excluded.step,
            stability=excluded.stability, difficulty=excluded.difficulty,
            due_at=excluded.due_at, last_review_at=excluded.last_review_at,
            reps=excluded.reps, lapses=excluded.lapses, streak=excluded.streak,
            interval_seconds=excluded.interval_seconds, updated_at=excluded.updated_at
        """,
        (
            result["card_id"],
            result["algorithm"],
            result["state"],
            result["step"],
            result["stability"],
            result["difficulty"],
            result["due_at"],
            result["last_review_at"],
            result["reps"],
            result["lapses"],
            result["streak"],
            result["interval_seconds"],
            now,
        ),
    )


def register_card(
    card_id: str,
    *,
    due_at: datetime | str | None = None,
    conn: sqlite3.Connection | None = None,
) -> dict[str, Any]:
    """Insert both new timelines without overwriting existing progress."""

    identifier = _card_id(card_id)
    due = _format_time(_as_utc(due_at))
    with _WRITE_LOCK, _db(conn) as database:
        for engine in ENGINES:
            database.execute(
                """
                INSERT OR IGNORE INTO scheduler_card(
                    card_id, engine, state, due_at, updated_at
                ) VALUES (?, ?, 'new', ?, ?)
                """,
                (identifier, engine, due, due),
            )
        database.commit()
    return get_card_state(identifier, conn=conn)


def get_active_engine(*, conn: sqlite3.Connection | None = None) -> str:
    with _db(conn) as database:
        row = database.execute(
            "SELECT active_engine FROM scheduler_config WHERE id=1"
        ).fetchone()
    return str(row["active_engine"])


def get_config(*, conn: sqlite3.Connection | None = None) -> dict[str, Any]:
    with _db(conn) as database:
        row = database.execute("SELECT * FROM scheduler_config WHERE id=1").fetchone()
    return dict(row)


def set_active_engine(
    engine: str,
    *,
    changed_at: datetime | str | None = None,
    reason: str = "",
    conn: sqlite3.Connection | None = None,
) -> dict[str, Any]:
    """Select production scheduling; append audit history, never rewrite reviews."""

    selected = _engine(engine)
    if not isinstance(reason, str):
        raise ValueError("reason must be a string")
    changed = _format_time(_as_utc(changed_at))
    with _WRITE_LOCK, _db(conn) as database:
        database.execute("BEGIN IMMEDIATE")
        try:
            row = database.execute(
                "SELECT active_engine, revision FROM scheduler_config WHERE id=1"
            ).fetchone()
            previous = row["active_engine"]
            revision = row["revision"]
            if previous != selected:
                revision += 1
                database.execute(
                    "UPDATE scheduler_config SET active_engine=?, revision=?, updated_at=? WHERE id=1",
                    (selected, revision, changed),
                )
                database.execute(
                    """
                    INSERT INTO scheduler_config_history(
                        previous_engine, active_engine, reason, changed_at
                    ) VALUES (?, ?, ?, ?)
                    """,
                    (previous, selected, reason, changed),
                )
            database.commit()
        except Exception:
            database.rollback()
            raise
    return {
        "previous_engine": previous,
        "active_engine": selected,
        "revision": revision,
        "changed_at": changed,
        "changed": previous != selected,
    }


def _json(value: Mapping[str, Any]) -> str:
    return json.dumps(
        value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False
    )


def _shadow_response(row: sqlite3.Row, duplicate: bool = False) -> dict[str, Any]:
    legacy = json.loads(row["legacy_result"])
    fsrs = json.loads(row["fsrs_result"])
    return {
        "event_id": row["event_id"],
        "card_id": row["card_id"],
        "seq": row["seq"],
        "active_engine": row["active_engine"],
        "legacy": legacy,
        "fsrs": fsrs,
        "selected": json.loads(row["selected_result"]),
        "due_delta_seconds": row["due_delta_seconds"],
        "created_at": row["created_at"],
        "duplicate": duplicate,
    }


def record_review(
    card_id: str,
    rating: Rating | int | str,
    *,
    reviewed_at: datetime | str | None = None,
    event_id: str | None = None,
    conn: sqlite3.Connection | None = None,
) -> dict[str, Any]:
    """Atomically append one event, advance both engines, and save both outputs.

    ``event_id`` is an idempotency key.  Replaying an identical event returns
    the original shadow record with ``duplicate=True`` and changes nothing.
    Reusing it for another payload, or moving a card's timestamp backwards,
    raises ValueError instead of corrupting either timeline.
    """

    identifier = _card_id(card_id)
    grade = normalize_rating(rating)
    reviewed = _format_time(_as_utc(reviewed_at))
    if event_id is None:
        event_id = uuid.uuid4().hex
    if not isinstance(event_id, str) or not event_id.strip():
        raise ValueError("event_id must be a non-empty string")
    event_id = event_id.strip()
    created = _format_time(_as_utc())

    with _WRITE_LOCK, _db(conn) as database:
        database.execute("BEGIN IMMEDIATE")
        try:
            existing = database.execute(
                "SELECT * FROM scheduler_review_event WHERE event_id=?", (event_id,)
            ).fetchone()
            if existing:
                if (
                    existing["card_id"] != identifier
                    or existing["rating"] != grade
                    or existing["reviewed_at"] != reviewed
                ):
                    raise ValueError("event_id was already used for a different review")
                shadow = database.execute(
                    "SELECT * FROM scheduler_shadow_log WHERE event_id=?", (event_id,)
                ).fetchone()
                if shadow is None:
                    raise ValueError("existing review is missing its shadow record")
                database.commit()
                return _shadow_response(shadow, duplicate=True)

            last = database.execute(
                """
                SELECT seq, reviewed_at FROM scheduler_review_event
                WHERE card_id=? ORDER BY seq DESC LIMIT 1
                """,
                (identifier,),
            ).fetchone()
            if last and reviewed < last["reviewed_at"]:
                raise ValueError("out-of-order review: reviewed_at precedes the previous event")
            seq = (last["seq"] if last else 0) + 1

            legacy_input = _load_card(database, identifier, "legacy")
            fsrs_input = _load_card(database, identifier, "fsrs")
            legacy = schedule_legacy(legacy_input, grade, reviewed)
            fsrs = schedule_fsrs(fsrs_input, grade, reviewed)
            active = database.execute(
                "SELECT active_engine FROM scheduler_config WHERE id=1"
            ).fetchone()["active_engine"]
            selected = legacy if active == "legacy" else fsrs
            delta = (_as_utc(fsrs["due_at"]) - _as_utc(legacy["due_at"])).total_seconds()

            database.execute(
                """
                INSERT INTO scheduler_review_event(
                    event_id, card_id, seq, rating, rating_name, reviewed_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (event_id, identifier, seq, grade, rating_name(grade), reviewed, created),
            )
            database.execute(
                """
                INSERT INTO scheduler_shadow_log(
                    event_id, card_id, seq, active_engine, legacy_result,
                    fsrs_result, selected_result, due_delta_seconds, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    event_id,
                    identifier,
                    seq,
                    active,
                    _json(legacy),
                    _json(fsrs),
                    _json(selected),
                    delta,
                    created,
                ),
            )
            _save_card(database, legacy, created)
            _save_card(database, fsrs, created)
            database.commit()
        except Exception:
            database.rollback()
            raise

        shadow = database.execute(
            "SELECT * FROM scheduler_shadow_log WHERE event_id=?", (event_id,)
        ).fetchone()
    return _shadow_response(shadow)


def get_card_state(
    card_id: str,
    *,
    engine: str | None = None,
    conn: sqlite3.Connection | None = None,
) -> dict[str, Any]:
    identifier = _card_id(card_id)
    with _db(conn) as database:
        selected = _engine(engine) if engine is not None else database.execute(
            "SELECT active_engine FROM scheduler_config WHERE id=1"
        ).fetchone()["active_engine"]
        card = _load_card(database, identifier, selected)
    result = card.to_dict()
    result["algorithm"] = selected
    return result


def list_due_cards(
    *,
    now: datetime | str | None = None,
    engine: str | None = None,
    limit: int = 100,
    conn: sqlite3.Connection | None = None,
) -> list[dict[str, Any]]:
    """List the selected engine's due cards without changing any state."""

    moment = _format_time(_as_utc(now))
    count = _limit(limit)
    with _db(conn) as database:
        selected = _engine(engine) if engine is not None else database.execute(
            "SELECT active_engine FROM scheduler_config WHERE id=1"
        ).fetchone()["active_engine"]
        rows = database.execute(
            """
            SELECT * FROM scheduler_card
            WHERE engine=? AND due_at IS NOT NULL AND due_at<=?
            ORDER BY due_at ASC, card_id ASC LIMIT ?
            """,
            (selected, moment, count),
        ).fetchall()
    result = []
    for row in rows:
        item = _row_to_card(row).to_dict()
        item["algorithm"] = selected
        result.append(item)
    return result


def list_shadow_logs(
    card_id: str | None = None,
    *,
    limit: int = 100,
    conn: sqlite3.Connection | None = None,
) -> list[dict[str, Any]]:
    count = _limit(limit)
    where = "WHERE card_id=?" if card_id is not None else ""
    params: tuple[Any, ...] = (
        (_card_id(card_id), count) if card_id is not None else (count,)
    )
    with _db(conn) as database:
        rows = database.execute(
            f"SELECT * FROM scheduler_shadow_log {where} ORDER BY rowid DESC LIMIT ?",
            params,
        ).fetchall()
    return [_shadow_response(row) for row in rows]


def list_review_history(
    card_id: str | None = None,
    *,
    limit: int = 100,
    conn: sqlite3.Connection | None = None,
) -> list[dict[str, Any]]:
    count = _limit(limit)
    where = "WHERE card_id=?" if card_id is not None else ""
    params: tuple[Any, ...] = (
        (_card_id(card_id), count) if card_id is not None else (count,)
    )
    with _db(conn) as database:
        rows = database.execute(
            f"SELECT * FROM scheduler_review_event {where} ORDER BY rowid DESC LIMIT ?",
            params,
        ).fetchall()
    return [dict(row) for row in rows]


def list_config_history(
    *,
    limit: int = 100,
    conn: sqlite3.Connection | None = None,
) -> list[dict[str, Any]]:
    count = _limit(limit)
    with _db(conn) as database:
        rows = database.execute(
            "SELECT * FROM scheduler_config_history ORDER BY id DESC LIMIT ?", (count,)
        ).fetchall()
    return [dict(row) for row in rows]


__all__ = [
    "Card",
    "Rating",
    "DEFAULT_PARAMETERS",
    "FSRS5_DEFAULT_PARAMETERS",
    "DEFAULT_DESIRED_RETENTION",
    "DEFAULT_LEARNING_STEPS",
    "DEFAULT_RELEARNING_STEPS",
    "DEFAULT_MAXIMUM_INTERVAL",
    "FSRS_VERSION",
    "FSRS_FORMULA_SOURCE",
    "FSRS_PARAMETER_SOURCE",
    "normalize_rating",
    "rating_name",
    "new_card",
    "retrievability",
    "next_interval_days",
    "initial_stability",
    "initial_difficulty",
    "schedule_fsrs",
    "schedule_legacy",
    "compare_schedules",
    "ensure_schema",
    "register_card",
    "record_review",
    "get_card_state",
    "list_due_cards",
    "list_shadow_logs",
    "list_review_history",
    "get_active_engine",
    "get_config",
    "set_active_engine",
    "list_config_history",
]

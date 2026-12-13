"""Clean-room FSRS-inspired spaced-repetition scheduler for CareerPilot mistake review.

Based on the three-component DSR memory model (Difficulty, Stability, Retrievability)
and power-law forgetting curve documented in open-spaced-repetition FSRS literature.
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Literal


def _ensure_utc(dt: datetime) -> datetime:
    return dt if dt.tzinfo is not None else dt.replace(tzinfo=UTC)


@dataclass(frozen=True)
class FSRSState:
    stability: float = 0.4
    difficulty: float = 5.5
    reps: int = 0
    lapses: int = 0
    last_reviewed_at: datetime | None = None
    next_review_at: datetime | None = None


def retrievability(elapsed_days: float, stability: float) -> float:
    """Compute recall probability using FSRS power-law forgetting curve."""
    safe_elapsed = max(0.0, float(elapsed_days))
    safe_stability = max(0.1, float(stability))
    r = (1.0 + (19.0 / 81.0) * (safe_elapsed / safe_stability)) ** -0.5
    return min(1.0, max(0.0, r))


def compute_current_retrievability(
    stability: float,
    reference_time: datetime | None,
    now: datetime,
) -> float:
    """Compute recall probability at `now` relative to `reference_time`."""
    if reference_time is None:
        return 1.0
    elapsed_seconds = max(0.0, (_ensure_utc(now) - _ensure_utc(reference_time)).total_seconds())
    return retrievability(elapsed_seconds / 86400.0, stability)


def schedule_review(
    state: FSRSState,
    rating: Literal["again", "good"],
    now: datetime,
) -> FSRSState:
    """Transition FSRS memory state after an incorrect ('again') or correct ('good') review."""
    now_utc = _ensure_utc(now)
    if rating == "again":
        new_lapses = state.lapses + 1
        new_difficulty = min(10.0, max(1.0, round(state.difficulty + 0.85, 3)))
        if state.reps > 0:
            new_stability = max(0.25, round(min(state.stability * 0.45, 0.5), 3))
        else:
            new_stability = 0.4
        return FSRSState(
            stability=new_stability,
            difficulty=new_difficulty,
            reps=0,
            lapses=new_lapses,
            last_reviewed_at=now_utc,
            next_review_at=now_utc,
        )

    elapsed_days = 0.0
    if state.last_reviewed_at is not None:
        elapsed_seconds = max(0.0, (now_utc - _ensure_utc(state.last_reviewed_at)).total_seconds())
        elapsed_days = elapsed_seconds / 86400.0

    r = retrievability(elapsed_days, state.stability)
    new_reps = state.reps + 1
    new_difficulty = min(
        10.0,
        max(1.0, round(state.difficulty - 0.35 + 0.15 * (5.0 - state.difficulty), 3)),
    )
    growth = (
        1.0
        + 1.8
        * (11.0 - new_difficulty)
        * (max(0.25, state.stability) ** -0.15)
        * (math.exp(0.9 * (1.0 - r)) - 1.0 + 0.35)
    )
    new_stability = min(365.0, max(1.0, round(state.stability * growth, 3)))
    interval_days = max(1.0, min(180.0, round(new_stability, 2)))
    return FSRSState(
        stability=new_stability,
        difficulty=new_difficulty,
        reps=new_reps,
        lapses=state.lapses,
        last_reviewed_at=now_utc,
        next_review_at=now_utc + timedelta(days=interval_days),
    )


def is_due_for_review(
    resolved: bool,
    next_review_at: datetime | None,
    now: datetime,
) -> bool:
    """Return True if an entry is unresolved or its scheduled FSRS review timestamp has arrived."""
    if not resolved:
        return True
    if next_review_at is None:
        return False
    return _ensure_utc(next_review_at) <= _ensure_utc(now)


def review_urgency_bonus(
    *,
    resolved: bool,
    stability: float,
    lapses: int,
    last_reviewed_at: datetime | None,
    next_review_at: datetime | None,
    now: datetime,
) -> float:
    """Priority score boost for quiz assembly based on FSRS retrievability and due state."""
    r = compute_current_retrievability(stability, last_reviewed_at, now)
    if not resolved:
        return 100.0 + (1.0 - r) * 40.0 + min(max(0, lapses), 5) * 8.0
    if is_due_for_review(resolved, next_review_at, now):
        return 60.0 + (1.0 - r) * 30.0
    return 0.0

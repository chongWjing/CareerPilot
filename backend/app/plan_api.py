"""Learner mastery profile, mistakes, learning report, and 7-day training plan endpoints."""

from collections import defaultdict
from datetime import UTC, datetime
from decimal import Decimal
from hashlib import sha256
import json
from typing import Annotated, Literal
from uuid import UUID, uuid4

from fastapi import APIRouter, Body, Header, HTTPException
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import case, func, select
from sqlalchemy.orm import Session

from app.fsrs_scheduler import (
    FSRSState,
    compute_current_retrievability,
    is_due_for_review,
    schedule_review,
)
from app.learner_api import CurrentSession, DatabaseSession
from app.models import (
    DiagnosticAttempt,
    Document,
    LearningProfile,
    MasteryChange,
    MistakeEntry,
    Question,
    RoleSkill,
    Skill,
    SkillMastery,
    TrainingPlan,
    TrainingTask,
)

router = APIRouter(prefix="/api/v1", tags=["Training Plan & Progress"])

_TASK_TYPE_ORDER = {"study": 0, "quiz": 1, "practical_case": 2}
_STATUS_ORDER = {"completed": 0, "skipped": 1, "pending": 2}


class MistakeUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    resolved: bool = True


class RecalculatePlanRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role_id: str | None = None
    source_plan_id: UUID | None = None
    daily_minutes: Annotated[int | None, Field(strict=True, ge=5, le=480)] = None
    reason: str | None = None


class StartNextRoundRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role_id: str | None = None
    source_plan_id: UUID | None = None
    daily_minutes: Annotated[int | None, Field(strict=True, ge=5, le=480)] = None
    reason: str | None = None


def _due_mistake_priority_boosts(session: Session, user_id: UUID, role_id: str) -> dict[str, float]:
    now = datetime.now(UTC)
    mistakes = list(
        session.scalars(
            select(MistakeEntry).where(
                MistakeEntry.user_id == user_id,
                MistakeEntry.role_id == role_id,
                MistakeEntry.resolved.is_(False),
            )
        )
    )
    due_counts: dict[str, int] = defaultdict(int)
    for m in mistakes:
        if is_due_for_review(m.resolved, m.next_review_at, now):
            due_counts[m.skill_id] += 1
    return {
        skill_id: min(1.8, 1.15 + 0.15 * count)
        for skill_id, count in due_counts.items()
    }


class TaskStatusUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    status: Literal["pending", "completed", "skipped"]


def confidence_for_samples(sample_count: int) -> str:
    if sample_count >= 6:
        return "high"
    if sample_count >= 3:
        return "medium"
    return "low"


def _to_decimal_score(value: float) -> Decimal:
    clamped = max(0.0, min(1.0, float(value)))
    return Decimal(f"{clamped:.3f}")


def serialize_task(task: TrainingTask, skill_name: str) -> dict:
    return {
        "id": str(task.id),
        "day": task.day,
        "skill_id": task.skill_id,
        "skill_name": skill_name,
        "task_type": task.task_type,
        "title": task.title,
        "activity": task.activity,
        "minutes": task.minutes,
        "difficulty": task.difficulty,
        "source_path": task.source_path,
        "status": task.status,
    }


def serialize_plan(session: Session, plan: TrainingPlan) -> dict:
    rows = session.execute(
        select(TrainingTask, Skill.name)
        .join(Skill, Skill.id == TrainingTask.skill_id)
        .where(TrainingTask.plan_id == plan.id)
    ).all()
    rows_sorted = sorted(
        rows,
        key=lambda pair: (
            pair[0].day,
            _STATUS_ORDER.get(pair[0].status, 9),
            _TASK_TYPE_ORDER.get(pair[0].task_type, 9),
            str(pair[0].id),
        ),
    )
    return {
        "id": str(plan.id),
        "role_id": plan.role_id,
        "version": plan.version,
        "daily_minutes": plan.daily_minutes,
        "replan_reason": plan.replan_reason,
        "tasks": [serialize_task(task, skill_name) for task, skill_name in rows_sorted],
    }


def _resolve_skill_sources(session: Session, role_id: str, skills: list[Skill]) -> dict[str, str | None]:
    source_by_skill: dict[str, str | None] = {}
    q_rows = session.execute(
        select(Question.skill_id, Question.source_path)
        .where(Question.role_id == role_id, Question.source_path.is_not(None))
        .order_by(Question.id)
    ).all()
    for s_id, s_path in q_rows:
        if s_id not in source_by_skill and s_path:
            source_by_skill[s_id] = s_path

    docs = list(
        session.scalars(
            select(Document)
            .where(Document.role_id == role_id, Document.active.is_(True))
            .order_by(Document.id)
        )
    )
    for skill in skills:
        if skill.id in source_by_skill:
            continue
        slug_tail = skill.id.split("-")[-1]
        matched = next(
            (
                doc.source_path
                for doc in docs
                if slug_tail in doc.source_path.lower() or skill.name in doc.title
            ),
            docs[0].source_path if docs else None,
        )
        source_by_skill[skill.id] = matched
    return source_by_skill


def _build_task_spec(
    skill: Skill,
    score: float,
    task_type: str,
    difficulty: str,
) -> tuple[str, str]:
    if task_type == "study":
        title = f"{skill.name}：核心概念与方法精读"
        if score < 0.6:
            activity = (
                f"阅读《{skill.name}》对应知识文档，梳理概念边界与常见误区，"
                "整理 3 条可验证的判断准则。"
            )
        else:
            activity = (
                f"复盘《{skill.name}》进阶章节与边界条件，"
                "提炼可直接套用到复杂业务场景的设计清单。"
            )
    elif task_type == "quiz":
        title = f"{skill.name}：专项巩固测验"
        if difficulty == "challenge":
            activity = f"完成「{skill.name}」高阶对抗与边界题组测验，验证决策稳定性并清空残留错题。"
        else:
            activity = f"完成「{skill.name}」专项测验并复盘错因标签，将薄弱知识点补齐到目标线以上。"
    else:
        if difficulty == "challenge":
            title = f"{skill.name}：高阶岗位实战挑战"
            activity = (
                f"围绕「{skill.name}」完成高阶实战案例演练：输出结构化方案、"
                "风险护栏与量化验收标准，并对照评分规范自检。"
            )
        else:
            title = f"{skill.name}：岗位实战案例演练"
            activity = (
                f"结合参考资料完成「{skill.name}」实战案例分析，"
                "逐条覆盖评分规范中的关键维度并提交评估。"
            )
    return title[:200], activity


def _choose_skill_sequence(
    ordered_skills: list[tuple[RoleSkill, Skill, float, float]],
    slot_count: int,
) -> list[tuple[RoleSkill, Skill, float, float]]:
    if not ordered_skills or slot_count <= 0:
        return []
    total_priority = sum(item[3] for item in ordered_skills)
    if total_priority <= 0:
        return [ordered_skills[i % len(ordered_skills)] for i in range(slot_count)]

    # Reserve at most one consolidation/challenge slot at the end of the week for each mastered skill
    # when there are enough pending days to still cover every weak skill first.
    weak_skills = [item for item in ordered_skills if item[3] > 0]
    mastered_skills = [item for item in ordered_skills if item[3] <= 0]
    reserved_mastered: list[tuple[RoleSkill, Skill, float, float]] = []
    if mastered_skills and slot_count >= len(ordered_skills):
        reserved_mastered = mastered_skills[: max(0, slot_count - len(weak_skills))]

    weak_slots = slot_count - len(reserved_mastered)
    counts = [0] * len(ordered_skills)
    sequence: list[tuple[RoleSkill, Skill, float, float]] = []
    for _ in range(weak_slots):
        best_idx = max(
            range(len(ordered_skills)),
            key=lambda idx: (
                ordered_skills[idx][3] / (counts[idx] + 1),
                ordered_skills[idx][3],
                -ordered_skills[idx][2],
                -idx,
            ),
        )
        counts[best_idx] += 1
        sequence.append(ordered_skills[best_idx])

    sequence.extend(reserved_mastered)
    return sequence


def recalculate_plan(
    session: Session,
    user_id: UUID,
    role_id: str,
    daily_minutes: int,
    reason: str,
    priority_boosts: dict[str, float] | None = None,
    *,
    preserve_previous_tasks: bool = True,
    replan_idempotency_key: str | None = None,
    replan_request_digest: str | None = None,
) -> TrainingPlan:
    """Deactivate active plan, optionally preserve completed/skipped tasks, and build new 7-day plan."""
    now = datetime.now(UTC)
    existing_plans = list(
        session.scalars(
            select(TrainingPlan)
            .where(TrainingPlan.user_id == user_id, TrainingPlan.role_id == role_id)
            .order_by(TrainingPlan.version.desc())
            .with_for_update()
        )
    )
    prev_version = existing_plans[0].version if existing_plans else 0
    prev_active = next((p for p in existing_plans if p.active), None)

    preserved_tasks: list[TrainingTask] = []
    if preserve_previous_tasks and prev_active is not None:
        preserved_tasks = list(
            session.scalars(
                select(TrainingTask)
                .where(
                    TrainingTask.plan_id == prev_active.id,
                    TrainingTask.status.in_(("completed", "skipped")),
                )
                .order_by(TrainingTask.day, TrainingTask.id)
            )
        )
    for old_plan in existing_plans:
        if old_plan.active:
            old_plan.active = False

    role_skill_rows = session.execute(
        select(RoleSkill, Skill)
        .join(Skill, Skill.id == RoleSkill.skill_id)
        .where(RoleSkill.role_id == role_id)
        .order_by(RoleSkill.position, Skill.id)
    ).all()
    if not role_skill_rows:
        raise HTTPException(409, "该岗位暂未配置能力项")

    mastery_rows = list(
        session.scalars(
            select(SkillMastery).where(
                SkillMastery.user_id == user_id,
                SkillMastery.role_id == role_id,
            )
        )
    )
    mastery_by_skill = {row.skill_id: float(row.score) for row in mastery_rows}
    source_by_skill = _resolve_skill_sources(session, role_id, [skill for _, skill in role_skill_rows])

    scored_skills: list[tuple[RoleSkill, Skill, float, float]] = []
    for role_skill, skill in role_skill_rows:
        score = mastery_by_skill.get(skill.id, 0.0)
        boost = max(0.5, float(priority_boosts.get(skill.id, 1.0))) if priority_boosts else 1.0
        gap = max(0.0, float(role_skill.target_mastery) - score)
        priority = float(role_skill.weight) * (gap * boost + max(0.0, boost - 1.0) * 0.35)
        scored_skills.append((role_skill, skill, score, priority))
    scored_skills.sort(key=lambda item: (-item[3], item[2], item[0].position, item[1].id))

    new_plan = TrainingPlan(
        id=uuid4(),
        user_id=user_id,
        role_id=role_id,
        version=prev_version + 1,
        daily_minutes=daily_minutes,
        active=True,
        replan_reason=reason,
        replan_idempotency_key=replan_idempotency_key,
        replan_request_digest=replan_request_digest,
        created_at=now,
    )
    session.add(new_plan)
    session.flush()

    used_minutes_by_day: dict[int, int] = defaultdict(int)
    scheduled_types: set[str] = set()
    new_tasks: list[TrainingTask] = []

    for old_task in preserved_tasks:
        used_minutes_by_day[old_task.day] += old_task.minutes
        scheduled_types.add(old_task.task_type)
        new_tasks.append(
            TrainingTask(
                id=uuid4(),
                plan_id=new_plan.id,
                day=old_task.day,
                skill_id=old_task.skill_id,
                task_type=old_task.task_type,
                title=old_task.title,
                activity=old_task.activity,
                minutes=old_task.minutes,
                difficulty=old_task.difficulty,
                source_path=old_task.source_path,
                status=old_task.status,
                completed_at=old_task.completed_at,
            )
        )

    pending_days: list[tuple[int, int]] = []
    for day in range(1, 8):
        rem = daily_minutes - used_minutes_by_day[day]
        if rem >= 5:
            pending_days.append((day, rem))

    skill_sequence = _choose_skill_sequence(scored_skills, len(pending_days))
    for idx, ((day, rem), (_role_skill, skill, score, _priority)) in enumerate(
        zip(pending_days, skill_sequence)
    ):
        split_two = rem >= 25
        if split_two:
            m1 = max(10, round(rem * 0.6))
            m2 = max(10, rem - m1)
            # Keep exact sum matching remaining daily budget.
            if m1 + m2 != rem:
                m1 = rem - m2

            if score < 0.6:
                diff = "basic" if score < 0.4 else "medium"
                pair = [("study", diff), ("quiz", diff)]
                # Ensure week contains at least one practical_case across 7 days.
                if idx == len(pending_days) - 1 and "practical_case" not in scheduled_types:
                    pair = [("study", diff), ("practical_case", "medium")]
            elif score < 0.8:
                if idx % 2 == 0:
                    pair = [("study", "medium"), ("practical_case", "medium")]
                else:
                    pair = [("quiz", "medium"), ("practical_case", "medium")]
            else:
                pair = [("practical_case", "challenge"), ("quiz", "challenge")]

            for (task_type, diff), mins in zip(pair, (m1, m2)):
                title, activity = _build_task_spec(skill, score, task_type, diff)
                scheduled_types.add(task_type)
                new_tasks.append(
                    TrainingTask(
                        id=uuid4(),
                        plan_id=new_plan.id,
                        day=day,
                        skill_id=skill.id,
                        task_type=task_type,
                        title=title,
                        activity=activity,
                        minutes=mins,
                        difficulty=diff,
                        source_path=source_by_skill.get(skill.id),
                        status="pending",
                        completed_at=None,
                    )
                )
        else:
            if score >= 0.8:
                task_type, diff = "practical_case", "challenge"
            elif score >= 0.6:
                cycle = ("practical_case", "quiz", "study")
                task_type = cycle[idx % len(cycle)]
                diff = "medium"
            else:
                diff = "basic" if score < 0.4 else "medium"
                if idx == len(pending_days) - 1 and "practical_case" not in scheduled_types:
                    task_type = "practical_case"
                else:
                    task_type = "study" if idx % 2 == 0 else "quiz"
            title, activity = _build_task_spec(skill, score, task_type, diff)
            scheduled_types.add(task_type)
            new_tasks.append(
                TrainingTask(
                    id=uuid4(),
                    plan_id=new_plan.id,
                    day=day,
                    skill_id=skill.id,
                    task_type=task_type,
                    title=title,
                    activity=activity,
                    minutes=rem,
                    difficulty=diff,
                    source_path=source_by_skill.get(skill.id),
                    status="pending",
                    completed_at=None,
                )
            )

    session.add_all(new_tasks)
    session.flush()
    return new_plan


def sync_mastery_and_plan(
    session: Session,
    *,
    user_id: UUID,
    role_id: str,
    skill_scores: dict[str, tuple[float, int]],
    source_type: str,
    source_id: UUID,
    daily_minutes: int,
    reason: str,
    replan_reason: str | None = None,
) -> TrainingPlan:
    """Initialize/update SkillMastery rows, log MasteryChange, and recalculate 7-day plan."""
    now = datetime.now(UTC)
    for skill_id, (new_score, samples_added) in sorted(skill_scores.items(), key=lambda pair: pair[0]):
        if samples_added <= 0:
            continue
        existing = session.scalar(
            select(SkillMastery)
            .where(
                SkillMastery.user_id == user_id,
                SkillMastery.role_id == role_id,
                SkillMastery.skill_id == skill_id,
            )
            .with_for_update()
        )
        if existing is None:
            before_score = Decimal("0.000")
            after_score = _to_decimal_score(new_score)
            sample_count = samples_added
            session.add(
                SkillMastery(
                    id=uuid4(),
                    user_id=user_id,
                    role_id=role_id,
                    skill_id=skill_id,
                    score=after_score,
                    sample_count=sample_count,
                    confidence=confidence_for_samples(sample_count),
                    updated_at=now,
                )
            )
        else:
            before_score = existing.score
            blended = 0.7 * float(before_score) + 0.3 * float(new_score)
            after_score = _to_decimal_score(blended)
            existing.score = after_score
            existing.sample_count += samples_added
            existing.confidence = confidence_for_samples(existing.sample_count)
            existing.updated_at = now

        session.add(
            MasteryChange(
                id=uuid4(),
                user_id=user_id,
                role_id=role_id,
                skill_id=skill_id,
                source_type=source_type,
                source_id=source_id,
                before_score=before_score,
                after_score=after_score,
                reason=reason,
                created_at=now,
            )
        )

    session.flush()
    return recalculate_plan(
        session=session,
        user_id=user_id,
        role_id=role_id,
        daily_minutes=daily_minutes,
        reason=replan_reason or reason,
    )


def _query_mastery_items(session: Session, user_id: UUID, role_id: str) -> list[dict]:
    rows = session.execute(
        select(SkillMastery, Skill.name, RoleSkill)
        .join(Skill, Skill.id == SkillMastery.skill_id)
        .outerjoin(
            RoleSkill,
            (RoleSkill.role_id == SkillMastery.role_id) & (RoleSkill.skill_id == SkillMastery.skill_id),
        )
        .where(SkillMastery.user_id == user_id, SkillMastery.role_id == role_id)
        .order_by(RoleSkill.position.asc().nulls_last(), Skill.id.asc())
    ).all()
    return [
        {
            "skill_id": mastery.skill_id,
            "skill_name": skill_name,
            "score": float(mastery.score),
            "target_mastery": float(role_skill.target_mastery) if role_skill else 0.8,
            "weight": float(role_skill.weight) if role_skill else 1.0,
            "sample_count": mastery.sample_count,
            "confidence": mastery.confidence,
            "updated_at": mastery.updated_at.isoformat(),
        }
        for mastery, skill_name, role_skill in rows
    ]


@router.get("/me/mastery")
def get_my_mastery(
    session: DatabaseSession,
    login: CurrentSession,
    role_id: str | None = None,
) -> dict:
    profile = session.get(LearningProfile, login.user_id)
    target_role = (role_id or "").strip() or (profile.role_id if profile else "")
    if not target_role:
        return {"role_id": "", "items": []}
    return {"role_id": target_role, "items": _query_mastery_items(session, login.user_id, target_role)}


@router.get("/me/report")
def get_my_report(session: DatabaseSession, login: CurrentSession) -> dict:
    profile = session.get(LearningProfile, login.user_id)
    if profile is None:
        return {
            "role_id": "",
            "mastery": [],
            "changes": [],
            "plan_history": [],
            "completed_tasks": 0,
            "total_tasks": 0,
        }

    role_id = profile.role_id
    mastery_items = _query_mastery_items(session, login.user_id, role_id)

    change_rows = session.execute(
        select(MasteryChange, Skill.name)
        .join(Skill, Skill.id == MasteryChange.skill_id)
        .where(MasteryChange.user_id == login.user_id, MasteryChange.role_id == role_id)
        .order_by(MasteryChange.created_at.desc(), MasteryChange.id.desc())
        .limit(100)
    ).all()
    changes = [
        {
            "id": str(change.id),
            "skill_id": change.skill_id,
            "skill_name": skill_name,
            "source_type": change.source_type,
            "before_score": float(change.before_score),
            "after_score": float(change.after_score),
            "reason": change.reason,
            "created_at": change.created_at.isoformat(),
        }
        for change, skill_name in change_rows
    ]

    plans = list(
        session.scalars(
            select(TrainingPlan)
            .where(TrainingPlan.user_id == login.user_id, TrainingPlan.role_id == role_id)
            .order_by(TrainingPlan.version.desc(), TrainingPlan.created_at.desc())
        )
    )
    plan_history = [
        {
            "id": str(plan.id),
            "version": plan.version,
            "daily_minutes": plan.daily_minutes,
            "active": plan.active,
            "replan_reason": plan.replan_reason,
            "created_at": plan.created_at.isoformat(),
        }
        for plan in plans
    ]

    active_plan = next((plan for plan in plans if plan.active), None)
    completed_tasks = 0
    total_tasks = 0
    if active_plan is not None:
        counts_row = session.execute(
            select(
                func.count(TrainingTask.id),
                func.count(case((TrainingTask.status == "completed", 1))),
            ).where(TrainingTask.plan_id == active_plan.id)
        ).one()
        total_tasks = int(counts_row[0] or 0)
        completed_tasks = int(counts_row[1] or 0)

    return {
        "role_id": role_id,
        "mastery": mastery_items,
        "changes": changes,
        "plan_history": plan_history,
        "completed_tasks": completed_tasks,
        "total_tasks": total_tasks,
    }


@router.get("/me/mistakes")
def get_my_mistakes(
    session: DatabaseSession,
    login: CurrentSession,
    skill_id: str | None = None,
    resolved: str | None = None,
    due_only: bool = False,
) -> dict:
    query = (
        select(MistakeEntry, Skill.name)
        .join(Skill, Skill.id == MistakeEntry.skill_id)
        .where(MistakeEntry.user_id == login.user_id)
    )
    profile = session.get(LearningProfile, login.user_id)
    if profile is not None:
        query = query.where(MistakeEntry.role_id == profile.role_id)

    clean_skill = (skill_id or "").strip()
    if clean_skill:
        query = query.where(MistakeEntry.skill_id == clean_skill)

    clean_resolved = (resolved or "").strip().lower()
    if clean_resolved in ("true", "1", "yes"):
        query = query.where(MistakeEntry.resolved.is_(True))
    elif clean_resolved in ("false", "0", "no"):
        query = query.where(MistakeEntry.resolved.is_(False))
    elif clean_resolved:
        raise HTTPException(422, "resolved 参数无效")

    now = datetime.now(UTC)
    rows = session.execute(
        query.order_by(MistakeEntry.created_at.desc(), MistakeEntry.id.desc())
    ).all()

    enriched: list[tuple[tuple, dict]] = []
    for mistake, skill_name in rows:
        ref_time = mistake.last_reviewed_at or mistake.created_at
        r = compute_current_retrievability(mistake.stability, ref_time, now)
        due = is_due_for_review(mistake.resolved, mistake.next_review_at, now)
        if due_only and not due:
            continue
        item = {
            "id": str(mistake.id),
            "skill_id": mistake.skill_id,
            "skill_name": skill_name,
            "question_id": mistake.question_id,
            "prompt": mistake.prompt,
            "selected_answer": mistake.selected_answer,
            "correct_answer": mistake.correct_answer,
            "explanation": mistake.explanation,
            "error_tags": mistake.error_tags or [],
            "resolved": mistake.resolved,
            "stability_days": round(float(mistake.stability), 2),
            "difficulty": round(float(mistake.difficulty), 2),
            "retrievability": round(float(r), 3),
            "reps": int(mistake.reps),
            "lapses": int(mistake.lapses),
            "last_reviewed_at": mistake.last_reviewed_at.isoformat() if mistake.last_reviewed_at else None,
            "next_review_at": mistake.next_review_at.isoformat() if mistake.next_review_at else None,
            "due_for_review": due,
            "created_at": mistake.created_at.isoformat(),
        }
        sort_key = (
            not due,
            mistake.resolved,
            round(float(r), 4),
            -int(mistake.lapses),
            -mistake.created_at.timestamp(),
        )
        enriched.append((sort_key, item))

    enriched.sort(key=lambda pair: pair[0])
    return {"items": [item for _, item in enriched]}


@router.patch("/me/mistakes/{mistake_id}")
def update_mistake(
    mistake_id: UUID,
    session: DatabaseSession,
    login: CurrentSession,
    payload: Annotated[MistakeUpdate | None, Body()] = None,
) -> dict:
    mistake = session.scalar(
        select(MistakeEntry)
        .where(MistakeEntry.id == mistake_id, MistakeEntry.user_id == login.user_id)
        .with_for_update()
    )
    if mistake is None:
        raise HTTPException(404, "错题记录不存在")
    now = datetime.now(UTC)
    next_resolved = payload.resolved if payload is not None else True
    next_state = schedule_review(
        FSRSState(
            stability=mistake.stability,
            difficulty=mistake.difficulty,
            reps=mistake.reps,
            lapses=mistake.lapses,
            last_reviewed_at=mistake.last_reviewed_at or mistake.created_at,
            next_review_at=mistake.next_review_at,
        ),
        "good" if next_resolved else "again",
        now,
    )
    mistake.resolved = next_resolved
    mistake.stability = next_state.stability
    mistake.difficulty = next_state.difficulty
    mistake.reps = next_state.reps
    mistake.lapses = next_state.lapses
    mistake.last_reviewed_at = next_state.last_reviewed_at
    mistake.next_review_at = next_state.next_review_at
    r = compute_current_retrievability(mistake.stability, mistake.last_reviewed_at, now)
    due = is_due_for_review(mistake.resolved, mistake.next_review_at, now)
    session.commit()
    return {
        "id": str(mistake.id),
        "resolved": mistake.resolved,
        "stability_days": round(float(mistake.stability), 2),
        "difficulty": round(float(mistake.difficulty), 2),
        "retrievability": round(float(r), 3),
        "reps": int(mistake.reps),
        "lapses": int(mistake.lapses),
        "next_review_at": mistake.next_review_at.isoformat() if mistake.next_review_at else None,
        "due_for_review": due,
    }


@router.get("/plans/current")
def current_plan(session: DatabaseSession, login: CurrentSession) -> dict:
    profile = session.get(LearningProfile, login.user_id)
    if profile is None:
        return {"plan": None}

    active_plan = session.scalar(
        select(TrainingPlan)
        .where(
            TrainingPlan.user_id == login.user_id,
            TrainingPlan.role_id == profile.role_id,
            TrainingPlan.active.is_(True),
        )
        .order_by(TrainingPlan.version.desc(), TrainingPlan.created_at.desc())
        .limit(1)
    )
    if active_plan is not None:
        return {"plan": serialize_plan(session, active_plan)}

    # Legacy fallback when only a pre-v1 DiagnosticAttempt exists without TrainingPlan rows.
    latest = session.scalar(
        select(DiagnosticAttempt)
        .where(
            DiagnosticAttempt.user_id == login.user_id,
            DiagnosticAttempt.role_id == profile.role_id,
            DiagnosticAttempt.submitted_at.is_not(None),
        )
        .order_by(DiagnosticAttempt.submitted_at.desc(), DiagnosticAttempt.id.desc())
        .limit(1)
    )
    return {"plan": latest.result.get("plan") if latest and latest.result else None}


@router.post("/plans/recalculate")
def trigger_recalculate_plan(
    session: DatabaseSession,
    login: CurrentSession,
    payload: Annotated[RecalculatePlanRequest | None, Body()] = None,
) -> dict:
    profile = session.get(LearningProfile, login.user_id, with_for_update=True)
    if profile is None:
        raise HTTPException(409, "请先保存学习画像")

    requested_role_id = (
        payload.role_id.strip()
        if payload is not None and payload.role_id and payload.role_id.strip()
        else None
    )
    requested_source_plan_id = (
        str(payload.source_plan_id)
        if payload is not None and payload.source_plan_id is not None
        else None
    )
    active_plan = session.scalar(
        select(TrainingPlan)
        .where(
            TrainingPlan.user_id == login.user_id,
            TrainingPlan.role_id == profile.role_id,
            TrainingPlan.active.is_(True),
        )
        .order_by(TrainingPlan.version.desc(), TrainingPlan.created_at.desc())
        .limit(1)
        .with_for_update()
    )
    if requested_role_id is None:
        raise HTTPException(
            422,
            {
                "code": "plan_context_required",
                "message": (
                    "调整现有计划需提供当前目标岗位与源计划标识，请刷新后重试"
                    if active_plan is not None
                    else "首次生成计划需提供当前目标岗位标识，请刷新后重试"
                ),
            },
        )
    if requested_role_id != profile.role_id:
        raise HTTPException(
            409,
            {
                "code": "role_changed",
                "message": "当前目标岗位已变更，请刷新后再调整计划",
            },
        )
    if active_plan is not None:
        if requested_source_plan_id is None:
            raise HTTPException(
                422,
                {
                    "code": "plan_context_required",
                    "message": "调整现有计划需提供当前目标岗位与源计划标识，请刷新后重试",
                },
            )
        if str(active_plan.id) != requested_source_plan_id:
            raise HTTPException(
                409,
                {
                    "code": "plan_version_changed",
                    "message": "当前训练计划已更新，请刷新后再调整计划",
                },
            )
    elif requested_source_plan_id is not None:
        raise HTTPException(
            409,
            {
                "code": "plan_version_changed",
                "message": "当前训练计划已更新，请刷新后再调整计划",
            },
        )

    daily_minutes = profile.daily_minutes
    if payload is not None and payload.daily_minutes is not None:
        daily_minutes = payload.daily_minutes
        profile.daily_minutes = daily_minutes

    reason = (
        payload.reason.strip()
        if payload is not None and payload.reason and payload.reason.strip()
        else "根据最新掌握度与学习预算重新排期"
    )
    plan = recalculate_plan(
        session=session,
        user_id=login.user_id,
        role_id=profile.role_id,
        daily_minutes=daily_minutes,
        reason=reason,
    )
    response = {"plan": serialize_plan(session, plan)}
    session.commit()
    return response


@router.post("/plans/next-round")
def start_next_round_plan(
    session: DatabaseSession,
    login: CurrentSession,
    idempotency_key: Annotated[UUID, Header(alias="Idempotency-Key")],
    payload: Annotated[StartNextRoundRequest | None, Body()] = None,
) -> dict:
    profile = session.get(LearningProfile, login.user_id, with_for_update=True)
    if profile is None:
        raise HTTPException(409, "请先保存学习画像")

    requested_role_id = (
        payload.role_id.strip()
        if payload is not None and payload.role_id and payload.role_id.strip()
        else None
    )
    requested_source_plan_id = (
        str(payload.source_plan_id)
        if payload is not None and payload.source_plan_id is not None
        else None
    )
    requested_daily_minutes = (
        int(payload.daily_minutes)
        if payload is not None and payload.daily_minutes is not None
        else None
    )
    requested_reason = (
        payload.reason.strip()
        if payload is not None and payload.reason and payload.reason.strip()
        else None
    )
    idem_key_str = str(idempotency_key)
    digest_payload = json.dumps(
        {
            "op": "next_round",
            "role_id": requested_role_id,
            "source_plan_id": requested_source_plan_id,
            "daily_minutes": requested_daily_minutes,
            "reason": requested_reason,
        },
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    )
    request_digest = sha256(digest_payload.encode("utf-8")).hexdigest()

    existing = session.scalar(
        select(TrainingPlan).where(
            TrainingPlan.user_id == login.user_id,
            TrainingPlan.replan_idempotency_key == idem_key_str,
        )
    )
    if existing is not None:
        if existing.replan_request_digest == request_digest:
            return {"plan": serialize_plan(session, existing)}
        raise HTTPException(
            409,
            {"code": "idempotency_conflict", "message": "幂等键已被其他计划操作使用"},
        )

    if requested_role_id is None or requested_source_plan_id is None:
        raise HTTPException(
            422,
            {
                "code": "plan_context_required",
                "message": "开启新一轮计划需提供当前目标岗位与源计划标识",
            },
        )

    if requested_role_id != profile.role_id:
        raise HTTPException(
            409,
            {
                "code": "role_changed",
                "message": "当前目标岗位已变更，请刷新后再开始下一轮",
            },
        )

    active_plan = session.scalar(
        select(TrainingPlan)
        .where(
            TrainingPlan.user_id == login.user_id,
            TrainingPlan.role_id == profile.role_id,
            TrainingPlan.active.is_(True),
        )
        .order_by(TrainingPlan.version.desc(), TrainingPlan.created_at.desc())
        .limit(1)
        .with_for_update()
    )
    if active_plan is None:
        raise HTTPException(
            409,
            {"code": "no_active_plan", "message": "当前岗位尚未生成训练计划，请先完成能力诊断"},
        )

    if str(active_plan.id) != requested_source_plan_id:
        raise HTTPException(
            409,
            {
                "code": "plan_version_changed",
                "message": "当前训练计划已更新，请刷新后再开始下一轮",
            },
        )

    pending_count = int(
        session.scalar(
            select(func.count(TrainingTask.id)).where(
                TrainingTask.plan_id == active_plan.id,
                TrainingTask.status == "pending",
            )
        )
        or 0
    )
    if pending_count > 0:
        raise HTTPException(
            409,
            {
                "code": "current_round_has_pending_tasks",
                "message": "当前计划仍有未完成待办，请先处理完本轮任务或使用调整计划",
            },
        )

    daily_minutes = (
        requested_daily_minutes
        if requested_daily_minutes is not None
        else profile.daily_minutes
    )
    reason = (
        requested_reason
        if requested_reason is not None
        else "开启新一轮七天训练（按最新掌握度与到期错题编排）"
    )
    profile.daily_minutes = daily_minutes
    due_boosts = _due_mistake_priority_boosts(session, login.user_id, profile.role_id)
    new_plan = recalculate_plan(
        session=session,
        user_id=login.user_id,
        role_id=profile.role_id,
        daily_minutes=daily_minutes,
        reason=reason,
        priority_boosts=due_boosts or None,
        preserve_previous_tasks=False,
        replan_idempotency_key=idem_key_str,
        replan_request_digest=request_digest,
    )
    response = {"plan": serialize_plan(session, new_plan)}
    session.commit()
    return response


@router.patch("/tasks/{task_id}")
def update_task_status(
    task_id: UUID,
    payload: TaskStatusUpdate,
    session: DatabaseSession,
    login: CurrentSession,
) -> dict:
    # Serialize task writes with the profile lock held by plan recalculations.
    session.get(LearningProfile, login.user_id, with_for_update=True)
    row = session.execute(
        select(TrainingTask, Skill.name, TrainingPlan.active)
        .join(TrainingPlan, TrainingPlan.id == TrainingTask.plan_id)
        .join(Skill, Skill.id == TrainingTask.skill_id)
        .where(TrainingTask.id == task_id, TrainingPlan.user_id == login.user_id)
        .with_for_update(of=TrainingTask)
    ).one_or_none()
    if row is None:
        raise HTTPException(404, "训练任务不存在")

    task, skill_name, plan_active = row
    if not plan_active:
        raise HTTPException(409, "训练计划已更新，请在当前计划中操作")
    task.status = payload.status
    task.completed_at = datetime.now(UTC) if payload.status == "completed" else None
    result = serialize_task(task, skill_name)
    session.commit()
    return result

"""Unified learner attempt endpoints for diagnostic, phase quiz, and practical cases."""

import json
from datetime import UTC, datetime
from pathlib import Path
from typing import Annotated, Literal
from uuid import UUID, uuid4

from fastapi import APIRouter, Header, HTTPException, Query
from pydantic import BaseModel, ConfigDict
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.diagnostic_feedback import summarize_error_focus
from app.learner_api import CurrentSession, DatabaseSession
from app.models import DiagnosticAttempt, LearningProfile, Question, RoleSkill, Skill
from app.plan_api import serialize_plan, sync_mastery_and_plan
from app.quiz_api import (
    create_quiz_or_case_attempt,
    extract_option_error_tags,
    public_rubric,
    record_mcq_mistakes,
    submit_quiz_or_case_attempt,
)

router = APIRouter(prefix="/api/v1", tags=["Assessment"])
IdempotencyKey = Annotated[UUID, Header()]
DATA_DIR = Path(__file__).resolve().parents[1] / "data"
BANKS = {
    "ai-product-manager": "diagnostic_ai_product_manager.json",
    "llm-evaluation-engineer": "diagnostic_llm_evaluation_engineer.json",
    "ai-application-engineer": "diagnostic_ai_application_engineer.json",
}


class CreateAttempt(BaseModel):
    model_config = ConfigDict(extra="forbid")

    kind: Literal["diagnostic", "quiz", "practical_case"]
    skill_id: str | None = None
    task_id: UUID | None = None
    question_id: str | None = None


class SubmitAttempt(BaseModel):
    model_config = ConfigDict(extra="forbid")

    answers: dict[str, str]


def attempt_view(attempt: DiagnosticAttempt) -> dict:
    questions = []
    for item in attempt.questions:
        q_type = item.get("question_type") or (
            "practical_case" if attempt.kind == "practical_case" else "mcq"
        )
        base = {
            "id": item["id"],
            "skill_id": item.get("skill_id"),
            "skill_name": item.get("skill_name"),
            "question_type": q_type,
            "difficulty": item.get("difficulty", "medium"),
            "prompt": item["prompt"],
        }
        if q_type == "practical_case":
            base["options"] = []
            base["rubric"] = public_rubric(item.get("rubric"))
            base["source_path"] = item.get("source_path")
        else:
            base["options"] = item.get("options", [])
        questions.append(base)

    return {
        "id": str(attempt.id),
        "role_id": attempt.role_id,
        "kind": attempt.kind,
        "task_id": str(attempt.task_id) if attempt.task_id else None,
        "status": "completed" if attempt.submitted_at else "in_progress",
        "questions": questions,
        "result": attempt.result,
    }


def owned_attempt(session: Session, user_id: UUID, attempt_id: UUID, *, lock: bool = False) -> DiagnosticAttempt:
    query = select(DiagnosticAttempt).where(
        DiagnosticAttempt.id == attempt_id,
        DiagnosticAttempt.user_id == user_id,
    )
    if lock:
        query = query.with_for_update()
    attempt = session.scalar(query)
    if attempt is None:
        raise HTTPException(404, "测验或诊断记录不存在")
    return attempt


def _load_diagnostic_questions(session: Session, role_id: str) -> list[dict]:
    bank = BANKS.get(role_id)
    bank_path = (DATA_DIR / bank) if bank else None
    if bank_path and bank_path.exists():
        questions = json.loads(bank_path.read_text(encoding="utf-8"))
        skill_ids = {item["skill_id"] for item in questions}
        names = dict(session.execute(select(Skill.id, Skill.name).where(Skill.id.in_(skill_ids))).all())
        if not questions or skill_ids != names.keys():
            raise HTTPException(503, "诊断题库暂不可用")
        for item in questions:
            item["skill_name"] = names[item["skill_id"]]
            item.setdefault("question_type", "mcq")
            item.setdefault("difficulty", "medium")
        return questions

    rows = session.execute(
        select(Question, Skill.name, RoleSkill.position)
        .join(Skill, Skill.id == Question.skill_id)
        .outerjoin(
            RoleSkill,
            (RoleSkill.role_id == Question.role_id) & (RoleSkill.skill_id == Question.skill_id),
        )
        .where(
            Question.role_id == role_id,
            Question.question_type == "mcq",
            Question.review_status == "approved",
        )
        .order_by(RoleSkill.position.asc().nulls_last(), Question.id.asc())
    ).all()
    if not rows:
        raise HTTPException(409, "该岗位暂未开放诊断")

    per_skill: dict[str, int] = {}
    selected: list[dict] = []
    for question, skill_name, _ in rows:
        if per_skill.get(question.skill_id, 0) >= 2:
            continue
        per_skill[question.skill_id] = per_skill.get(question.skill_id, 0) + 1
        selected.append({
            "id": question.id,
            "skill_id": question.skill_id,
            "skill_name": skill_name,
            "question_type": "mcq",
            "difficulty": question.difficulty,
            "prompt": question.prompt,
            "options": question.options or [],
            "correct_option_id": question.correct_option_id,
            "explanation": question.explanation or "",
            "source_path": question.source_path,
            "error_tags": question.error_tags or {},
        })
        if len(selected) >= 8:
            break
    return selected


def grade(attempt: DiagnosticAttempt, answers: dict[str, str], minutes: int) -> dict:
    skills: dict[str, dict] = {}
    feedback: list[dict] = []
    for question in attempt.questions:
        skill_id = question["skill_id"]
        skill = skills.setdefault(skill_id, {
            "skill_id": skill_id,
            "skill_name": question["skill_name"],
            "source_path": question.get("source_path"),
            "correct": 0,
            "total": 0,
        })
        selected = answers[question["id"]]
        correct = selected == question["correct_option_id"]
        skill["total"] += 1
        skill["correct"] += int(correct)
        feedback.append({
            "question_id": question["id"],
            "skill_id": skill_id,
            "skill_name": question["skill_name"],
            "selected_option_id": selected,
            "correct_option_id": question["correct_option_id"],
            "correct": correct,
            "explanation": question.get("explanation") or "",
            "source_path": question.get("source_path"),
            "error_tags": [] if correct else extract_option_error_tags(question, selected),
        })

    ordered = sorted(skills.values(), key=lambda item: item["correct"] / item["total"])
    tasks = []
    for offset in range(7):
        skill = ordered[offset % len(ordered)]
        if offset >= len(ordered):
            activity = "重做本能力的练习，记录错因并用一个新案例验证理解。"
        elif skill["correct"] == skill["total"]:
            activity = "用材料中的方法完成一个案例练习，写下决策依据。"
        else:
            activity = "阅读对应资料，复盘诊断错题并写下改进做法。"
        tasks.append({
            "day": offset + 1,
            "skill_id": skill["skill_id"],
            "skill_name": skill["skill_name"],
            "minutes": minutes,
            "activity": activity,
            "source_path": skill["source_path"],
        })
    return {
        "correct": sum(item["correct"] for item in ordered),
        "total": len(attempt.questions),
        "skills": ordered,
        "feedback": feedback,
        "error_focus": summarize_error_focus(item["error_tags"] for item in feedback),
        "plan": {"id": str(attempt.id), "role_id": attempt.role_id, "daily_minutes": minutes, "tasks": tasks},
    }


@router.post("/attempts", status_code=201)
def create_attempt(
    payload: CreateAttempt,
    session: DatabaseSession,
    login: CurrentSession,
    idempotency_key: IdempotencyKey,
) -> dict:
    profile = session.get(LearningProfile, login.user_id, with_for_update=True)
    if profile is None:
        raise HTTPException(409, "请先保存学习画像")

    previous = session.scalar(
        select(DiagnosticAttempt).where(
            DiagnosticAttempt.user_id == login.user_id,
            DiagnosticAttempt.start_key == idempotency_key,
        )
    )
    if previous is not None:
        if previous.kind != payload.kind or previous.task_id != payload.task_id:
            raise HTTPException(409, "幂等键已被其他测验请求使用")
        return attempt_view(previous)

    if payload.kind == "diagnostic":
        questions = _load_diagnostic_questions(session, profile.role_id)
        attempt = DiagnosticAttempt(
            id=uuid4(),
            user_id=login.user_id,
            role_id=profile.role_id,
            kind="diagnostic",
            task_id=payload.task_id,
            start_key=idempotency_key,
            questions=questions,
        )
        session.add(attempt)
    else:
        attempt = create_quiz_or_case_attempt(
            session,
            user_id=login.user_id,
            profile=profile,
            idempotency_key=idempotency_key,
            kind=payload.kind,
            skill_id=payload.skill_id,
            task_id=payload.task_id,
            question_id=payload.question_id,
        )

    response = attempt_view(attempt)
    session.commit()
    return response


@router.get("/me/case-submissions")
def my_case_submissions(
    session: DatabaseSession,
    login: CurrentSession,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
    limit: Annotated[int, Query(ge=1, le=50)] = 20,
) -> dict:
    profile = session.get(LearningProfile, login.user_id)
    if profile is None:
        return {"items": []}
    attempts = session.scalars(
        select(DiagnosticAttempt)
        .where(
            DiagnosticAttempt.user_id == login.user_id,
            DiagnosticAttempt.role_id == profile.role_id,
            DiagnosticAttempt.kind == "practical_case",
            DiagnosticAttempt.submitted_at.is_not(None),
        )
        .order_by(DiagnosticAttempt.submitted_at.desc(), DiagnosticAttempt.id.desc())
        .offset(offset)
        .limit(limit)
    )
    return {"items": [
        {
            "id": str(attempt.id),
            "submitted_at": attempt.submitted_at.isoformat(),
            "skill_name": (attempt.result or {}).get("skill_name"),
            "grading_mode": (attempt.result or {}).get("grading_mode"),
            "total_score": (attempt.result or {}).get("total_score"),
            "max_score": (attempt.result or {}).get("max_score"),
        }
        for attempt in attempts
    ]}


@router.get("/attempts/{attempt_id}")
def get_attempt(attempt_id: UUID, session: DatabaseSession, login: CurrentSession) -> dict:
    return attempt_view(owned_attempt(session, login.user_id, attempt_id))


@router.post("/attempts/{attempt_id}/submit")
def submit_attempt(
    attempt_id: UUID,
    payload: SubmitAttempt,
    session: DatabaseSession,
    login: CurrentSession,
    idempotency_key: IdempotencyKey,
) -> dict:
    user_id = login.user_id
    precomputed_grade: dict | None = None
    pre_attempt = owned_attempt(session, user_id, attempt_id, lock=False)
    if pre_attempt.submitted_at is None and pre_attempt.kind == "practical_case" and pre_attempt.questions:
        pre_profile = session.get(LearningProfile, user_id)
        if pre_profile is not None and pre_profile.role_id == pre_attempt.role_id:
            question = pre_attempt.questions[0]
            submission_text = str(payload.answers.get(question["id"]) or "").strip()
            if set(payload.answers.keys()) == {question["id"]} and submission_text:
                # Run external LLM grading before acquiring FOR UPDATE row locks.
                from app.quiz_api import _try_llm_practical_case_grade

                session.rollback()
                precomputed_grade = _try_llm_practical_case_grade(question, submission_text)

    attempt = owned_attempt(session, user_id, attempt_id, lock=True)
    if attempt.submitted_at:
        if attempt.submit_key != idempotency_key or attempt.answers != payload.answers:
            raise HTTPException(409, "该测验已经提交")
        return attempt_view(attempt)

    profile = session.get(LearningProfile, user_id, with_for_update=True)
    if profile is None or profile.role_id != attempt.role_id:
        raise HTTPException(409, "目标岗位已变化，请重新开始诊断")

    if attempt.kind == "diagnostic":
        if not attempt.questions:
            raise HTTPException(409, "诊断题目缺失")
        options = {item["id"]: {option["id"] for option in item["options"]} for item in attempt.questions}
        if payload.answers.keys() != options.keys() or any(
            answer not in options[question_id] for question_id, answer in payload.answers.items()
        ):
            raise HTTPException(422, "请为每道题选择一个有效答案")

        now = datetime.now(UTC)
        result = grade(attempt, payload.answers, profile.daily_minutes)
        attempt.submit_key = idempotency_key
        attempt.answers = payload.answers
        attempt.submitted_at = now

        record_mcq_mistakes(
            session,
            user_id=attempt.user_id,
            role_id=attempt.role_id,
            attempt_id=attempt.id,
            questions=attempt.questions,
            feedback_items=result["feedback"],
            now=now,
        )
        skill_scores = {
            item["skill_id"]: (item["correct"] / item["total"], item["total"])
            for item in result["skills"]
        }
        plan = sync_mastery_and_plan(
            session,
            user_id=attempt.user_id,
            role_id=attempt.role_id,
            skill_scores=skill_scores,
            source_type="diagnostic",
            source_id=attempt.id,
            daily_minutes=profile.daily_minutes,
            reason=f"完成基线诊断（正确 {result['correct']}/{result['total']}）",
            replan_reason="基线诊断完成，生成7天个性化训练计划",
        )
        result["plan"] = serialize_plan(session, plan)
        attempt.result = result
    else:
        submit_quiz_or_case_attempt(
            session,
            attempt=attempt,
            profile=profile,
            idempotency_key=idempotency_key,
            answers=payload.answers,
            precomputed_grade=precomputed_grade,
        )

    response = attempt_view(attempt)
    session.commit()
    return response

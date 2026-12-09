"""Learner diagnostic and seven-day plan endpoints."""

import json
from datetime import UTC, datetime
from pathlib import Path
from typing import Annotated, Literal
from uuid import UUID, uuid4

from fastapi import APIRouter, Header, HTTPException
from pydantic import BaseModel, ConfigDict
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.diagnostic_feedback import effective_error_tags, summarize_error_focus
from app.learner_api import CurrentSession, DatabaseSession
from app.models import DiagnosticAttempt, LearningProfile, Skill

router = APIRouter(prefix="/api/v1")
IdempotencyKey = Annotated[UUID, Header()]
BANKS = {"ai-product-manager": "diagnostic_ai_product_manager.json"}


class CreateAttempt(BaseModel):
    model_config = ConfigDict(extra="forbid")

    kind: Literal["diagnostic"]


class SubmitAttempt(BaseModel):
    model_config = ConfigDict(extra="forbid")

    answers: dict[str, str]


def attempt_view(attempt: DiagnosticAttempt) -> dict:
    return {
        "id": attempt.id,
        "role_id": attempt.role_id,
        "status": "completed" if attempt.submitted_at else "in_progress",
        "questions": [
            {"id": item["id"], "prompt": item["prompt"], "options": item["options"]}
            for item in attempt.questions
        ],
        "result": attempt.result,
    }


def owned_attempt(session: Session, user_id: UUID, attempt_id: UUID, *, lock: bool = False) -> DiagnosticAttempt:
    query = select(DiagnosticAttempt).where(DiagnosticAttempt.id == attempt_id, DiagnosticAttempt.user_id == user_id)
    if lock:
        query = query.with_for_update()
    attempt = session.scalar(query)
    if attempt is None:
        raise HTTPException(404, "诊断记录不存在")
    return attempt


def grade(attempt: DiagnosticAttempt, answers: dict[str, str], minutes: int) -> dict:
    skills = {}
    feedback = []
    for question in attempt.questions:
        skill_id = question["skill_id"]
        skill = skills.setdefault(skill_id, {
            "skill_id": skill_id,
            "skill_name": question["skill_name"],
            "source_path": question["source_path"],
            "correct": 0,
            "total": 0,
        })
        selected = answers[question["id"]]
        correct = selected == question["correct_option_id"]
        skill["total"] += 1
        skill["correct"] += int(correct)
        tag = question["error_tags"].get(selected)
        feedback.append({
            "question_id": question["id"],
            "selected_option_id": selected,
            "correct_option_id": question["correct_option_id"],
            "correct": correct,
            "explanation": question["explanation"],
            "source_path": question["source_path"],
            "error_tags": [] if correct else effective_error_tags([tag] if tag else None),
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
    _payload: CreateAttempt,
    session: DatabaseSession,
    login: CurrentSession,
    idempotency_key: IdempotencyKey,
) -> dict:
    profile = session.get(LearningProfile, login.user_id, with_for_update=True)
    if profile is None:
        raise HTTPException(409, "请先保存学习画像")
    previous = session.scalar(select(DiagnosticAttempt).where(
        DiagnosticAttempt.user_id == login.user_id, DiagnosticAttempt.start_key == idempotency_key,
    ))
    if previous:
        return attempt_view(previous)
    bank = BANKS.get(profile.role_id)
    if bank is None:
        raise HTTPException(409, "该岗位暂未开放诊断")
    questions = json.loads((Path(__file__).resolve().parents[1] / "data" / bank).read_text(encoding="utf-8"))
    skill_ids = {item["skill_id"] for item in questions}
    names = dict(session.execute(select(Skill.id, Skill.name).where(Skill.id.in_(skill_ids))).all())
    if not questions or skill_ids != names.keys():
        raise HTTPException(503, "诊断题库暂不可用")
    for item in questions:
        item["skill_name"] = names[item["skill_id"]]
    attempt = DiagnosticAttempt(
        id=uuid4(), user_id=login.user_id, role_id=profile.role_id,
        start_key=idempotency_key, questions=questions,
    )
    session.add(attempt)
    response = attempt_view(attempt)
    session.commit()
    return response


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
    attempt = owned_attempt(session, login.user_id, attempt_id, lock=True)
    if attempt.submitted_at:
        if attempt.submit_key != idempotency_key or attempt.answers != payload.answers:
            raise HTTPException(409, "该诊断已经提交")
        return attempt_view(attempt)
    profile = session.get(LearningProfile, login.user_id, with_for_update=True)
    if profile is None or profile.role_id != attempt.role_id:
        raise HTTPException(409, "目标岗位已变化，请重新开始诊断")
    options = {item["id"]: {option["id"] for option in item["options"]} for item in attempt.questions}
    if payload.answers.keys() != options.keys() or any(
        answer not in options[question_id] for question_id, answer in payload.answers.items()
    ):
        raise HTTPException(422, "请为每道题选择一个有效答案")
    attempt.submit_key = idempotency_key
    attempt.answers = payload.answers
    attempt.result = grade(attempt, payload.answers, profile.daily_minutes)
    attempt.submitted_at = datetime.now(UTC)
    response = attempt_view(attempt)
    session.commit()
    return response


@router.get("/plans/current")
def current_plan(session: DatabaseSession, login: CurrentSession) -> dict:
    profile = session.get(LearningProfile, login.user_id)
    if profile is None:
        return {"plan": None}
    latest = session.scalar(select(DiagnosticAttempt).where(
        DiagnosticAttempt.user_id == login.user_id,
        DiagnosticAttempt.role_id == profile.role_id,
        DiagnosticAttempt.submitted_at.is_not(None),
    ).order_by(DiagnosticAttempt.submitted_at.desc(), DiagnosticAttempt.id.desc()).limit(1))
    return {"plan": latest.result["plan"] if latest and latest.result else None}

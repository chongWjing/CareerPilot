"""Admin authentication, role summary, question review, evaluations, and sub-routers."""

import json
from datetime import UTC, datetime
from pathlib import Path
from typing import Annotated, Any, Literal
from uuid import uuid4

from argon2.exceptions import VerifyMismatchError
from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response
from pydantic import BaseModel, ConfigDict, StringConstraints
from sqlalchemy import case, func, select

from app.admin_auth import (
    ADMIN_COOKIE_NAME,
    AdminCredentials,
    AdminSession,
    AdminUser,
    DatabaseSession,
    require_admin,
    require_admin_session,
)
from app.admin_documents import router as admin_documents_router
from app.admin_reviews import PENDING_CASE_REVIEW_MODES, router as admin_reviews_router
from app.learner_api import (
    issue_session,
    limit_attempts,
    passwords,
    unknown_user_hash,
)
from app.models import (
    Chunk,
    DiagnosticAttempt,
    Document,
    Question,
    Role,
    RoleSkill,
    Skill,
    User,
)
from app.question_seed import ensure_bootstrap_admin

router = APIRouter(prefix="/api/v1/admin", tags=["Admin"])
EVALUATION_RESULTS_DIRS = (
    Path("/evaluation/results"),
    Path(__file__).resolve().parents[2] / "evaluation" / "results",
)

__all__ = [
    "ADMIN_COOKIE_NAME",
    "AdminCredentials",
    "AdminSession",
    "AdminUser",
    "CreateQuestionRequest",
    "EVALUATION_RESULTS_DIRS",
    "PatchQuestionRequest",
    "require_admin",
    "require_admin_session",
    "router",
]


class CreateQuestionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: Annotated[str | None, StringConstraints(strip_whitespace=True, min_length=1, max_length=96)] = None
    role_id: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=64)]
    skill_id: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=96)]
    question_type: Literal["mcq", "practical_case"]
    difficulty: Literal["basic", "medium", "challenge"] = "medium"
    prompt: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1)]
    options: list[dict[str, Any]] | None = None
    correct_option_id: str | None = None
    rubric: list[dict[str, Any]] | None = None
    explanation: str = ""
    source_path: str | None = None
    error_tags: dict[str, Any] | list[str] | None = None
    review_status: Literal["draft", "approved", "rejected"] = "draft"


class PatchQuestionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    review_status: Literal["draft", "approved", "rejected"] | None = None
    difficulty: Literal["basic", "medium", "challenge"] | None = None
    prompt: Annotated[str | None, StringConstraints(strip_whitespace=True, min_length=1)] = None
    options: list[dict[str, Any]] | None = None
    correct_option_id: str | None = None
    rubric: list[dict[str, Any]] | None = None
    explanation: str | None = None
    source_path: str | None = None
    error_tags: dict[str, Any] | list[str] | None = None


@router.post("/auth/login", dependencies=[Depends(limit_attempts)])
def admin_login(
    payload: AdminCredentials,
    request: Request,
    session: DatabaseSession,
    response: Response,
) -> dict:
    has_admin = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
    if has_admin is None:
        ensure_bootstrap_admin(session)
        session.commit()

    user = session.scalar(select(User).where(User.email == payload.email.casefold()))
    password = payload.password.get_secret_value()
    try:
        passwords.verify(user.password_hash if user else unknown_user_hash, password)
    except VerifyMismatchError:
        raise HTTPException(401, "邮箱或密码不正确") from None
    if user is None:
        raise HTTPException(401, "邮箱或密码不正确")
    if user.account_role != "admin":
        raise HTTPException(403, "需要管理员权限")
    if passwords.check_needs_rehash(user.password_hash):
        user.password_hash = passwords.hash(password)

    token = issue_session(session, user, response)
    response.set_cookie(
        key=ADMIN_COOKIE_NAME,
        value=token.access_token,
        httponly=True,
        samesite="lax",
        secure=request.url.scheme == "https",
        max_age=7 * 24 * 3600,
        path="/",
    )
    return {
        "access_token": token.access_token,
        "token_type": token.token_type,
        "expires_at": token.expires_at.isoformat(),
        "email": user.email,
        "account_role": user.account_role,
    }


@router.post("/auth/logout", status_code=204)
def admin_logout(session: DatabaseSession, login: AdminSession, response: Response) -> None:
    login.revoked_at = datetime.now(UTC)
    session.commit()
    response.delete_cookie(ADMIN_COOKIE_NAME, path="/")


@router.get("/me")
@router.get("/auth/me")
def admin_me(admin: AdminUser) -> dict:
    return {
        "id": str(admin.id),
        "email": admin.email,
        "account_role": admin.account_role,
    }


@router.get("/roles")
def admin_list_roles(session: DatabaseSession, _admin: AdminUser) -> dict:
    roles = list(session.scalars(select(Role).where(Role.owner_user_id.is_(None)).order_by(Role.id)))
    skill_counts = dict(
        session.execute(
            select(RoleSkill.role_id, func.count(RoleSkill.skill_id)).group_by(RoleSkill.role_id)
        ).all()
    )
    doc_stats = session.execute(
        select(
            Document.role_id,
            func.count(Document.id),
            func.count(case((Document.active.is_(True), 1))),
        ).group_by(Document.role_id)
    ).all()
    doc_counts = {role_id: total for role_id, total, _ in doc_stats}
    active_doc_counts = {role_id: active for role_id, _, active in doc_stats}
    chunk_counts = dict(
        session.execute(
            select(Document.role_id, func.count(Chunk.id))
            .join(Chunk, Chunk.document_id == Document.id)
            .group_by(Document.role_id)
        ).all()
    )
    question_stats = session.execute(
        select(
            Question.role_id,
            func.count(Question.id),
            func.count(case((Question.review_status == "approved", 1))),
            func.count(case((Question.review_status == "draft", 1))),
        ).group_by(Question.role_id)
    ).all()
    question_counts = {role_id: total for role_id, total, _, _ in question_stats}
    approved_question_counts = {role_id: approved for role_id, _, approved, _ in question_stats}
    draft_question_counts = {role_id: draft for role_id, _, _, draft in question_stats}
    pending_case_review_counts = dict(
        session.execute(
            select(DiagnosticAttempt.role_id, func.count(DiagnosticAttempt.id))
            .join(Role, Role.id == DiagnosticAttempt.role_id)
            .where(
                Role.owner_user_id.is_(None),
                DiagnosticAttempt.kind == "practical_case",
                DiagnosticAttempt.submitted_at.is_not(None),
                DiagnosticAttempt.result["grading_mode"].as_string().in_(PENDING_CASE_REVIEW_MODES),
            )
            .group_by(DiagnosticAttempt.role_id)
        ).all()
    )

    return {
        "items": [
            {
                "id": role.id,
                "name": role.name,
                "skill_count": int(skill_counts.get(role.id, 0)),
                "document_count": int(doc_counts.get(role.id, 0)),
                "active_document_count": int(active_doc_counts.get(role.id, 0)),
                "chunk_count": int(chunk_counts.get(role.id, 0)),
                "question_count": int(question_counts.get(role.id, 0)),
                "approved_question_count": int(approved_question_counts.get(role.id, 0)),
                "draft_question_count": int(draft_question_counts.get(role.id, 0)),
                "pending_question_count": int(draft_question_counts.get(role.id, 0)),
                "pending_case_review_count": int(pending_case_review_counts.get(role.id, 0)),
            }
            for role in roles
        ]
    }


def _serialize_question(question: Question, skill_name: str) -> dict:
    return {
        "id": question.id,
        "role_id": question.role_id,
        "skill_id": question.skill_id,
        "skill_name": skill_name,
        "question_type": question.question_type,
        "difficulty": question.difficulty,
        "prompt": question.prompt,
        "options": question.options,
        "correct_option_id": question.correct_option_id,
        "rubric": question.rubric,
        "explanation": question.explanation,
        "source_path": question.source_path,
        "error_tags": question.error_tags,
        "review_status": question.review_status,
        "created_at": question.created_at.isoformat(),
    }


@router.get("/questions")
def admin_list_questions(
    session: DatabaseSession,
    _admin: AdminUser,
    role_id: str | None = None,
    question_type: str | None = None,
    review_status: str | None = None,
    limit: Annotated[int | None, Query(ge=1, le=500)] = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    query = (
        select(Question, Skill.name)
        .join(Skill, Skill.id == Question.skill_id)
        .join(Role, Role.id == Question.role_id)
        .where(Role.owner_user_id.is_(None))
    )
    if (clean_role := (role_id or "").strip()):
        query = query.where(Question.role_id == clean_role)
    if (clean_type := (question_type or "").strip()):
        query = query.where(Question.question_type == clean_type)
    if (clean_status := (review_status or "").strip()):
        query = query.where(Question.review_status == clean_status)

    ordered = query.order_by(Question.created_at.desc(), Question.id.asc())
    if offset:
        ordered = ordered.offset(offset)
    if limit is not None:
        ordered = ordered.limit(limit)
    rows = session.execute(ordered).all()
    return {"items": [_serialize_question(q, skill_name) for q, skill_name in rows]}


@router.post("/questions", status_code=201)
def admin_create_question(
    payload: CreateQuestionRequest,
    session: DatabaseSession,
    _admin: AdminUser,
) -> dict:
    if session.get(Role, payload.role_id) is None:
        raise HTTPException(404, "岗位不存在")
    skill = session.get(Skill, payload.skill_id)
    if skill is None:
        raise HTTPException(404, "能力项不存在")

    if payload.question_type == "mcq":
        option_ids = {str(opt.get("id")) for opt in (payload.options or []) if isinstance(opt, dict)}
        if not option_ids or not payload.correct_option_id or payload.correct_option_id not in option_ids:
            raise HTTPException(422, "选择题必须提供有效选项与正确答案")
    elif not payload.rubric:
        raise HTTPException(422, "实战案例题必须提供评分规范 rubric")

    question_id = payload.id or f"{payload.role_id}-{uuid4().hex[:12]}"
    if session.get(Question, question_id) is not None:
        raise HTTPException(409, "题目 ID 已存在")

    question = Question(
        id=question_id,
        role_id=payload.role_id,
        skill_id=payload.skill_id,
        question_type=payload.question_type,
        difficulty=payload.difficulty,
        prompt=payload.prompt,
        options=payload.options,
        correct_option_id=payload.correct_option_id,
        rubric=payload.rubric,
        explanation=payload.explanation,
        source_path=payload.source_path,
        error_tags=payload.error_tags,
        review_status=payload.review_status,
        created_at=datetime.now(UTC),
    )
    session.add(question)
    session.flush()
    result = _serialize_question(question, skill.name)
    session.commit()
    return result


@router.patch("/questions/{question_id}")
def admin_patch_question(
    question_id: str,
    payload: PatchQuestionRequest,
    session: DatabaseSession,
    _admin: AdminUser,
) -> dict:
    row = session.execute(
        select(Question, Skill.name)
        .join(Skill, Skill.id == Question.skill_id)
        .where(Question.id == question_id)
        .with_for_update(of=Question)
    ).one_or_none()
    if row is None:
        raise HTTPException(404, "题目不存在")

    question, skill_name = row
    updates = payload.model_dump(exclude_unset=True)
    for field, value in updates.items():
        setattr(question, field, value)

    if question.question_type == "mcq":
        option_ids = {str(opt.get("id")) for opt in (question.options or []) if isinstance(opt, dict)}
        if not option_ids or not question.correct_option_id or question.correct_option_id not in option_ids:
            raise HTTPException(422, "选择题必须保留有效选项与正确答案")

    session.flush()
    result = _serialize_question(question, skill_name)
    session.commit()
    return result


@router.get("/evaluations")
def admin_list_evaluations(_admin: AdminUser) -> dict:
    experiments: list[dict] = []
    for results_dir in EVALUATION_RESULTS_DIRS:
        if not results_dir.is_dir():
            continue
        json_files = sorted(results_dir.glob("*.json"))
        for path in json_files:
            try:
                parsed = json.loads(path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                continue
            if isinstance(parsed, dict):
                experiments.append({**parsed, "filename": path.name})
            else:
                experiments.append({"filename": path.name, "results": parsed})
        if experiments:
            return {"status": "ok", "experiments": experiments}

    return {"status": "not_run", "experiments": []}


router.include_router(admin_documents_router)
router.include_router(admin_reviews_router)

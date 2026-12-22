"""Admin agent-run audit and practical-case manual review routes."""

from datetime import UTC, datetime
from typing import Annotated, Literal
from uuid import UUID

from fastapi import APIRouter, HTTPException, Query
from pydantic import BaseModel, ConfigDict, Field, StringConstraints
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.admin_auth import AdminUser, DatabaseSession
from app.models import (
    AgentEvent,
    AgentRun,
    DiagnosticAttempt,
    LearningProfile,
    LearningResource,
    ResourceCitation,
    Role,
    TrainingPlan,
    TrainingTask,
    User,
)
from app.plan_api import serialize_plan, sync_mastery_and_plan

router = APIRouter()
PENDING_CASE_REVIEW_MODES = ("rule_pending_review", "llm", "llm_rubric", "llm_pending_review")


class ReviewRunRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    action: Literal["approve", "reject"]
    note: str = ""


class CaseReviewScore(BaseModel):
    model_config = ConfigDict(extra="forbid")

    score: Annotated[int, Field(strict=True, ge=0)]
    feedback: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=1000)]


class CaseReviewRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    scores: Annotated[list[CaseReviewScore], Field(min_length=1)]
    note: Annotated[str, StringConstraints(strip_whitespace=True, max_length=2000)] = ""


def _serialize_run_summary(
    run: AgentRun,
    user_email: str | None = None,
    task_title: str | None = None,
    resource: LearningResource | None = None,
) -> dict:
    return {
        "id": str(run.id),
        "user_id": str(run.user_id),
        "user_email": user_email,
        "role_id": run.role_id,
        "task_id": str(run.task_id),
        "task_title": task_title,
        "retry_of_run_id": str(run.retry_of_run_id) if run.retry_of_run_id else None,
        "status": run.status,
        "stage": run.stage,
        "rework_count": run.rework_count,
        "result_summary": run.result_summary,
        "error_message": run.error_message,
        "resource_id": str(resource.id) if resource else None,
        "published": resource.published if resource else None,
        "manual_review_note": resource.manual_review_note if resource else None,
        "created_at": run.created_at.isoformat(),
        "updated_at": run.updated_at.isoformat(),
    }


def _load_run_detail(session: Session, run: AgentRun) -> dict:
    user = session.get(User, run.user_id)
    task = session.get(TrainingTask, run.task_id)
    resource = session.scalar(select(LearningResource).where(LearningResource.run_id == run.id))
    events = list(
        session.scalars(
            select(AgentEvent).where(AgentEvent.run_id == run.id).order_by(AgentEvent.seq.asc())
        )
    )
    citations: list[ResourceCitation] = []
    if resource is not None:
        citations = list(
            session.scalars(
                select(ResourceCitation)
                .where(ResourceCitation.resource_id == resource.id)
                .order_by(ResourceCitation.citation_index.asc())
            )
        )

    return {
        "run": _serialize_run_summary(
            run,
            user_email=user.email if user else None,
            task_title=task.title if task else None,
            resource=resource,
        ),
        "events": [
            {
                "seq": ev.seq,
                "kind": ev.kind,
                "stage": ev.stage,
                "data": ev.data,
                "created_at": ev.created_at.isoformat(),
            }
            for ev in events
        ],
        "resource": (
            {
                "id": str(resource.id),
                "title": resource.title,
                "skill_id": resource.skill_id,
                "published": resource.published,
                "manual_review_note": resource.manual_review_note,
                "review_report": resource.review_report,
                "lecture_markdown": resource.lecture_markdown,
                "case_guide_markdown": resource.case_guide_markdown,
                "exercise_json": resource.exercise_json,
                "created_at": resource.created_at.isoformat(),
            }
            if resource is not None
            else None
        ),
        "citations": [
            {
                "id": str(c.id),
                "citation_index": c.citation_index,
                "chunk_id": c.chunk_id,
                "source_path": c.source_path,
                "title": c.title,
                "heading": c.heading,
                "start_line": c.start_line,
                "snippet": c.snippet,
            }
            for c in citations
        ],
    }


@router.get("/runs")
def admin_list_runs(
    session: DatabaseSession,
    _admin: AdminUser,
    role_id: str | None = None,
    status: str | None = None,
    limit: Annotated[int | None, Query(ge=1, le=500)] = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    query = (
        select(AgentRun, User.email, TrainingTask.title, LearningResource)
        .join(Role, Role.id == AgentRun.role_id)
        .outerjoin(User, User.id == AgentRun.user_id)
        .outerjoin(TrainingTask, TrainingTask.id == AgentRun.task_id)
        .outerjoin(LearningResource, LearningResource.run_id == AgentRun.id)
        .where(Role.owner_user_id.is_(None))
    )
    if (clean_role := (role_id or "").strip()):
        query = query.where(AgentRun.role_id == clean_role)
    if (clean_status := (status or "").strip()):
        query = query.where(AgentRun.status == clean_status)

    ordered = query.order_by(AgentRun.created_at.desc(), AgentRun.id.desc())
    if offset:
        ordered = ordered.offset(offset)
    if limit is not None:
        ordered = ordered.limit(limit)
    rows = session.execute(ordered).all()
    return {
        "items": [
            _serialize_run_summary(run, email, task_title, resource)
            for run, email, task_title, resource in rows
        ]
    }


@router.get("/runs/{run_id}")
def admin_get_run_detail(run_id: UUID, session: DatabaseSession, _admin: AdminUser) -> dict:
    run = session.get(AgentRun, run_id)
    if run is None:
        raise HTTPException(404, "训练运行记录不存在")
    return _load_run_detail(session, run)


@router.post("/runs/{run_id}/review")
def admin_review_run(
    run_id: UUID,
    payload: ReviewRunRequest,
    session: DatabaseSession,
    admin: AdminUser,
) -> dict:
    run = session.scalar(
        select(AgentRun).where(AgentRun.id == run_id).with_for_update()
    )
    if run is None:
        raise HTTPException(404, "训练运行记录不存在")

    now = datetime.now(UTC)
    note = payload.note.strip()
    if run.status in ("queued", "running"):
        raise HTTPException(
            409,
            {"code": "run_in_progress", "message": "训练运行尚未结束，暂不可人工复核"},
        )
    resource = session.scalar(
        select(LearningResource).where(LearningResource.run_id == run.id).with_for_update()
    )
    summary = dict(run.result_summary or {})
    if payload.action == "approve":
        if resource is None:
            raise HTTPException(
                409,
                {
                    "code": "run_resource_missing",
                    "message": "该运行尚未生成可发布的学习资源，无法审核通过",
                },
            )
        run.status = "published"
        run.stage = "manual_approved"
        run.error_message = None
        resource.published = True
        resource.manual_review_note = note or None
        summary["published"] = True
        summary["resource_id"] = str(resource.id)
    else:
        run.status = "rejected"
        run.stage = "manual_rejected"
        run.error_message = note or "管理员人工复核驳回"
        if resource is not None:
            resource.published = False
            resource.manual_review_note = note or "管理员人工复核驳回"
        summary["published"] = False
        summary.pop("resource_id", None)

    summary["manual_review"] = {
        "action": payload.action,
        "note": note,
        "reviewer": admin.email,
        "reviewed_at": now.isoformat(),
    }
    run.result_summary = summary
    run.updated_at = now

    max_seq = session.scalar(
        select(func.max(AgentEvent.seq)).where(AgentEvent.run_id == run.id)
    ) or 0
    event_message = note or (
        "管理员人工复核通过" if payload.action == "approve" else "管理员人工复核驳回"
    )
    session.add(
        AgentEvent(
            run_id=run.id,
            seq=int(max_seq) + 1,
            kind="decision",
            stage=run.stage,
            data={
                "run_id": str(run.id),
                "action": payload.action,
                "note": note,
                "message": event_message,
                "error_message": run.error_message,
                "reviewer": admin.email,
                "status": run.status,
                "published": bool(resource and resource.published),
                "resource_id": str(resource.id) if (resource and resource.published) else None,
            },
            created_at=now,
        )
    )
    session.flush()
    detail = _load_run_detail(session, run)
    session.commit()
    return detail


def _case_review_item(attempt: DiagnosticAttempt) -> dict:
    result = attempt.result or {}
    question = attempt.questions[0] if attempt.questions else {}
    qid = question.get("id")
    return {
        "id": str(attempt.id),
        "role_id": attempt.role_id,
        "submitted_at": attempt.submitted_at.isoformat() if attempt.submitted_at else None,
        "skill_name": result.get("skill_name"),
        "prompt": question.get("prompt", ""),
        "answer": (attempt.answers or {}).get(qid, "") if qid else "",
        "result": result,
    }


@router.get("/case-submissions")
def admin_case_submissions(
    session: DatabaseSession,
    _admin: AdminUser,
    status: Literal["pending", "reviewed"] = "pending",
    role_id: str | None = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    page_size = 20
    mode_filter = (
        DiagnosticAttempt.result["grading_mode"].as_string().in_(PENDING_CASE_REVIEW_MODES)
        if status == "pending"
        else DiagnosticAttempt.result["grading_mode"].as_string() == "human_reviewed"
    )
    query = (
        select(DiagnosticAttempt)
        .join(Role, Role.id == DiagnosticAttempt.role_id)
        .where(
            Role.owner_user_id.is_(None),
            DiagnosticAttempt.kind == "practical_case",
            DiagnosticAttempt.submitted_at.is_not(None),
            mode_filter,
        )
    )
    if (clean_role := (role_id or "").strip()):
        query = query.where(DiagnosticAttempt.role_id == clean_role)
    rows = list(
        session.scalars(
            query
            .order_by(DiagnosticAttempt.submitted_at.desc(), DiagnosticAttempt.id.desc())
            .offset(offset)
            .limit(page_size + 1)
        )
    )
    return {
        "items": [_case_review_item(row) for row in rows[:page_size]],
        "has_more": len(rows) > page_size,
    }


@router.post("/case-submissions/{attempt_id}/review")
def admin_review_case(
    attempt_id: UUID,
    payload: CaseReviewRequest,
    session: DatabaseSession,
    admin: AdminUser,
) -> dict:
    attempt = session.scalar(
        select(DiagnosticAttempt)
        .where(
            DiagnosticAttempt.id == attempt_id,
            DiagnosticAttempt.kind == "practical_case",
            DiagnosticAttempt.submitted_at.is_not(None),
        )
        .with_for_update()
    )
    if attempt is None or not attempt.result:
        raise HTTPException(404, "实战提交不存在")
    role = session.get(Role, attempt.role_id)
    if role is not None and role.owner_user_id is not None:
        raise HTTPException(404, "实战提交不存在")
    original = attempt.result
    if original.get("grading_mode") not in PENDING_CASE_REVIEW_MODES:
        raise HTTPException(409, "该提交不在待复核状态")
    provisional = original.get("rubric_breakdown") or []
    if len(provisional) != len(payload.scores):
        raise HTTPException(422, "请为每项评审标准填写分数及评语")
    breakdown = []
    for criterion, proposed in zip(provisional, payload.scores):
        if proposed.score > criterion["max_score"]:
            raise HTTPException(422, f"「{criterion['criterion']}」超过该项满分")
        breakdown.append({**criterion, **proposed.model_dump()})
    total = sum(item["score"] for item in breakdown)
    max_score = sum(item["max_score"] for item in breakdown)
    if max_score <= 0:
        raise HTTPException(422, "评分标准满分无效")
    profile = session.get(LearningProfile, attempt.user_id, with_for_update=True)
    # Older rule scores already affected mastery; preserve that history without counting twice.
    skill_id = original.get("skill_id") or (attempt.questions[0].get("skill_id") if attempt.questions else None)
    apply_mastery = original.get("mastery_pending") is True and bool(skill_id)
    plan_data = original.get("plan")
    if apply_mastery:
        role_active_plan = session.scalar(
            select(TrainingPlan)
            .where(
                TrainingPlan.user_id == attempt.user_id,
                TrainingPlan.role_id == attempt.role_id,
                TrainingPlan.active.is_(True),
            )
            .order_by(TrainingPlan.version.desc(), TrainingPlan.created_at.desc())
            .limit(1)
        )
        if role_active_plan is not None:
            minutes = int(role_active_plan.daily_minutes)
        elif profile and profile.role_id == attempt.role_id:
            minutes = int(profile.daily_minutes)
        else:
            minutes = int(original.get("daily_minutes_at_submission") or 30)
        plan = sync_mastery_and_plan(
            session,
            user_id=attempt.user_id,
            role_id=attempt.role_id,
            skill_scores={str(skill_id): (total / max_score, 1)},
            source_type="practical_case",
            source_id=attempt.id,
            daily_minutes=minutes,
            reason=f"实战案例人工复核（{total}/{max_score} 分）",
        )
        plan_data = serialize_plan(session, plan)
    is_llm_initial = original.get("grading_mode") in ("llm", "llm_rubric", "llm_pending_review")
    attempt.result = {
        **original,
        "total_score": total,
        "max_score": max_score,
        "score_rate": round(total / max_score, 3),
        "rubric_breakdown": breakdown,
        "suggestions": [payload.note] if payload.note else [],
        "grading_mode": "human_reviewed",
        "mastery_pending": False,
        "plan": plan_data,
        "review_notice": (
            "人工复核已完成，正式成绩已计入能力画像"
            if apply_mastery
            else (
                "人工复核已完成。AI 初评分已计入能力画像，本次更新最终成绩展示且不重复计入历史掌握度。"
                if is_llm_initial
                else "人工复核已完成。旧版初评分已入账，本次不重复计算历史掌握度。"
            )
        ),
        "reviewed_at": datetime.now(UTC).isoformat(),
        "initial_assessment": {
            "total_score": original["total_score"],
            "grading_mode": original.get("grading_mode"),
            "rubric_breakdown": provisional,
        },
    }
    response = _case_review_item(attempt)
    session.commit()
    return response

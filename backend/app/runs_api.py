"""Training run, SSE event replay, resource, source citation, and hybrid RAG meta routes."""

from __future__ import annotations

import asyncio
import json
import logging
from collections.abc import AsyncIterator, Awaitable, Callable
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from time import monotonic
from typing import Annotated, Any, Literal
from uuid import UUID, uuid4

from fastapi import APIRouter, Body, Depends, Header, HTTPException, Query
from fastapi.responses import Response, StreamingResponse
from pydantic import BaseModel, ConfigDict
from sqlalchemy import func, select
from sqlalchemy.exc import IntegrityError, SQLAlchemyError
from sqlalchemy.orm import Session

from app.agent_runtime import (
    active_run_task_count,
    recover_interrupted_runs,
    schedule_agent_run,
)
from app.config import load_settings
from app.database import engine
from app.learner_api import CurrentSession, DatabaseSession, OptionalSession
from app.models import (
    AgentEvent,
    AgentRun,
    Chunk,
    Document,
    LearningResource,
    ResourceCitation,
    Role,
    TrainingPlan,
    TrainingTask,
    User,
)
from app.rag_hybrid import search_role_knowledge

logger = logging.getLogger(__name__)
_TERMINAL_STATUSES = {"published", "failed", "interrupted", "rejected"}
_ADMIN_ONLY_AUDIT_KEYS = {"reviewer", "reviewer_email", "admin_email"}


def _sanitize_event_data(data: dict[str, Any], *, include_admin_audit: bool) -> dict[str, Any]:
    if include_admin_audit or not isinstance(data, dict):
        return dict(data) if isinstance(data, dict) else {}
    return {k: v for k, v in data.items() if k not in _ADMIN_ONLY_AUDIT_KEYS}


def _sanitize_result_summary(
    summary: Any,
    *,
    visible_resource_id: str | None,
    include_admin_audit: bool,
) -> Any:
    if not isinstance(summary, dict):
        return summary
    clean = dict(summary)
    if visible_resource_id is None:
        clean.pop("resource_id", None)
    if not include_admin_audit:
        for key in _ADMIN_ONLY_AUDIT_KEYS:
            clean.pop(key, None)
        manual_review = clean.get("manual_review")
        if isinstance(manual_review, dict):
            clean["manual_review"] = {
                k: v for k, v in manual_review.items() if k not in _ADMIN_ONLY_AUDIT_KEYS
            }
    return clean


@asynccontextmanager
async def _runs_lifespan(_app: Any) -> AsyncIterator[None]:
    try:
        recovered = await asyncio.to_thread(recover_interrupted_runs)
        if recovered:
            logger.info("Recovered %d interrupted agent run(s) on startup", recovered)
    except SQLAlchemyError as exc:
        logger.warning("Skipping startup run recovery (%s)", type(exc).__name__)
    yield


router = APIRouter(prefix="/api/v1", lifespan=_runs_lifespan)
IdempotencyKey = Annotated[UUID, Header()]


def get_runtime_llm_client() -> Any:
    """Dependency hook allowing tests to inject an LLM test double."""
    return None


def get_runtime_rag_search() -> Callable[..., Awaitable[dict[str, Any]]] | None:
    """Dependency hook allowing tests to inject a RAG search function."""
    return None


class CreateRunRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    retry_of_run_id: UUID | None = None


def _is_admin(session: Session, user_id: UUID) -> bool:
    user = session.get(User, user_id)
    return bool(user and user.account_role == "admin")


def _owned_run(session: Session, user_id: UUID, run_id: UUID) -> AgentRun:
    run = session.get(AgentRun, run_id)
    if run is None or (run.user_id != user_id and not _is_admin(session, user_id)):
        raise HTTPException(404, "训练运行不存在")
    return run


def _run_summary(run: AgentRun) -> dict[str, Any]:
    return {
        "run_id": str(run.id),
        "status": run.status,
        "stage": run.stage,
        "rework_count": run.rework_count,
    }


def _parse_last_event_id(raw: str | None) -> int:
    if raw is None or not raw.strip():
        return 0
    try:
        value = int(raw.strip())
    except ValueError as exc:
        raise HTTPException(400, "Last-Event-ID 必须为非负整数") from exc
    if value < 0:
        raise HTTPException(400, "Last-Event-ID 必须为非负整数")
    return value


def _fetch_events_snapshot(
    run_id: UUID,
    cursor: int,
    *,
    include_admin_audit: bool = False,
) -> tuple[str, list[dict[str, Any]]]:
    with Session(engine) as session:
        run = session.get(AgentRun, run_id)
        if run is None:
            return "failed", []
        rows = list(
            session.scalars(
                select(AgentEvent)
                .where(AgentEvent.run_id == run_id, AgentEvent.seq > cursor)
                .order_by(AgentEvent.seq)
            )
        )
        events = [
            {
                "seq": ev.seq,
                "kind": ev.kind,
                "data": {
                    "run_id": str(run_id),
                    "seq": ev.seq,
                    **_sanitize_event_data(ev.data, include_admin_audit=include_admin_audit),
                },
            }
            for ev in rows
        ]
        return run.status, events


async def _stream_run_events(
    run_id: UUID,
    cursor: int,
    *,
    include_admin_audit: bool = False,
    keepalive_seconds: float = 10.0,
    max_wait_seconds: float = 300.0,
) -> AsyncIterator[str]:
    deadline = monotonic() + max_wait_seconds
    keepalive_at = monotonic() + keepalive_seconds
    while monotonic() < deadline:
        status, events = await asyncio.to_thread(
            _fetch_events_snapshot,
            run_id,
            cursor,
            include_admin_audit=include_admin_audit,
        )
        for ev in events:
            cursor = ev["seq"]
            payload = json.dumps(ev["data"], ensure_ascii=False)
            yield f"id: {cursor}\nevent: {ev['kind']}\ndata: {payload}\n\n"
        if status in _TERMINAL_STATUSES:
            return
        if monotonic() >= keepalive_at:
            yield ": keep-alive\n\n"
            keepalive_at = monotonic() + keepalive_seconds
        await asyncio.sleep(0.25)


@router.post("/tasks/{task_id}/runs", status_code=202, tags=["Agent Runs & Resources"])
async def start_task_run(
    task_id: UUID,
    session: DatabaseSession,
    login: CurrentSession,
    idempotency_key: IdempotencyKey,
    payload: CreateRunRequest = Body(default_factory=CreateRunRequest),
    llm_client: Annotated[Any, Depends(get_runtime_llm_client)] = None,
    rag_search: Annotated[Callable[..., Awaitable[dict[str, Any]]] | None, Depends(get_runtime_rag_search)] = None,
) -> dict[str, Any]:
    existing = session.scalar(
        select(AgentRun).where(
            AgentRun.user_id == login.user_id,
            AgentRun.start_key == idempotency_key,
        )
    )
    if existing is not None:
        if existing.task_id != task_id:
            raise HTTPException(409, {"code": "idempotency_conflict", "message": "幂等键已被其他任务使用"})
        return _run_summary(existing)

    task_row = session.execute(
        select(TrainingTask, TrainingPlan)
        .join(TrainingPlan, TrainingPlan.id == TrainingTask.plan_id)
        .where(TrainingTask.id == task_id, TrainingPlan.user_id == login.user_id)
    ).first()
    if task_row is None:
        raise HTTPException(404, "学习任务不存在")
    _, plan = task_row

    if payload.retry_of_run_id is not None:
        prior = session.get(AgentRun, payload.retry_of_run_id)
        if prior is None or prior.user_id != login.user_id or prior.task_id != task_id:
            raise HTTPException(404, "被重试的运行记录不存在")

    cfg = load_settings()
    if active_run_task_count() >= max(8, cfg.max_generation_concurrency * 4):
        raise HTTPException(429, "当前生成队列繁忙，请稍后再试")

    now = datetime.now(UTC)
    run = AgentRun(
        id=uuid4(),
        user_id=login.user_id,
        role_id=plan.role_id,
        task_id=task_id,
        retry_of_run_id=payload.retry_of_run_id,
        start_key=idempotency_key,
        status="queued",
        stage="queued",
        rework_count=0,
        created_at=now,
        updated_at=now,
    )
    first_event = AgentEvent(
        run_id=run.id,
        seq=1,
        kind="progress",
        stage="queued",
        data={
            "run_id": str(run.id),
            "seq": 1,
            "status": "queued",
            "stage": "queued",
            "rework_count": 0,
            "message": "任务已入队等待执行",
        },
        created_at=now,
    )
    try:
        session.add(run)
        session.flush()
        session.add(first_event)
        session.commit()
    except IntegrityError:
        session.rollback()
        existing = session.scalar(
            select(AgentRun).where(
                AgentRun.user_id == login.user_id,
                AgentRun.start_key == idempotency_key,
            )
        )
        if existing is not None and existing.task_id == task_id:
            return _run_summary(existing)
        raise HTTPException(409, {"code": "idempotency_conflict", "message": "幂等键冲突"}) from None

    schedule_agent_run(run.id, llm_client=llm_client, rag_search=rag_search)
    return _run_summary(run)


@router.get("/runs/{run_id}", tags=["Agent Runs & Resources"])
def get_run(run_id: UUID, session: DatabaseSession, login: CurrentSession) -> dict[str, Any]:
    run = _owned_run(session, login.user_id, run_id)
    is_admin = _is_admin(session, login.user_id)
    resource = session.scalar(select(LearningResource).where(LearningResource.run_id == run.id))
    events = list(
        session.scalars(
            select(AgentEvent)
            .where(AgentEvent.run_id == run.id)
            .order_by(AgentEvent.seq)
        )
    )
    visible_resource_id = (
        str(resource.id)
        if resource is not None and (resource.published or is_admin)
        else None
    )
    visible_summary = _sanitize_result_summary(
        run.result_summary,
        visible_resource_id=visible_resource_id,
        include_admin_audit=is_admin,
    )
    return {
        "run_id": str(run.id),
        "task_id": str(run.task_id),
        "role_id": run.role_id,
        "retry_of_run_id": str(run.retry_of_run_id) if run.retry_of_run_id else None,
        "status": run.status,
        "stage": run.stage,
        "rework_count": run.rework_count,
        "error_message": run.error_message,
        "result_summary": visible_summary,
        "resource_id": visible_resource_id,
        "created_at": run.created_at.isoformat(),
        "updated_at": run.updated_at.isoformat(),
        "events": [
            {
                "seq": ev.seq,
                "kind": ev.kind,
                "stage": ev.stage,
                "data": _sanitize_event_data(ev.data, include_admin_audit=is_admin),
                "created_at": ev.created_at.isoformat(),
            }
            for ev in events
        ],
    }


@router.get("/runs/{run_id}/events", response_class=StreamingResponse, tags=["Agent Runs & Resources"])
def stream_run_events(
    run_id: UUID,
    session: DatabaseSession,
    login: CurrentSession,
    last_event_id: Annotated[str | None, Header(alias="Last-Event-ID")] = None,
) -> Response:
    run = _owned_run(session, login.user_id, run_id)
    is_admin = _is_admin(session, login.user_id)
    cursor = _parse_last_event_id(last_event_id)
    latest_seq = int(
        session.scalar(select(func.max(AgentEvent.seq)).where(AgentEvent.run_id == run.id)) or 0
    )
    if cursor > latest_seq:
        raise HTTPException(400, "Last-Event-ID 超出当前最新事件序号")
    if cursor == latest_seq and run.status in _TERMINAL_STATUSES:
        return Response(status_code=204)

    session.close()
    return StreamingResponse(
        _stream_run_events(run.id, cursor, include_admin_audit=is_admin),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@router.get("/resources/{resource_id}", tags=["Agent Runs & Resources"])
def get_resource(resource_id: UUID, session: DatabaseSession, login: CurrentSession) -> dict[str, Any]:
    resource = session.get(LearningResource, resource_id)
    is_admin = _is_admin(session, login.user_id)
    if resource is None or (resource.user_id != login.user_id and not is_admin):
        raise HTTPException(404, "学习资源不存在")
    if not resource.published and not is_admin:
        raise HTTPException(
            409,
            {"code": "resource_not_published", "message": "资源尚未通过审核发布"},
        )

    citations = list(
        session.scalars(
            select(ResourceCitation)
            .where(ResourceCitation.resource_id == resource.id)
            .order_by(ResourceCitation.citation_index)
        )
    )
    return {
        "id": str(resource.id),
        "run_id": str(resource.run_id),
        "role_id": resource.role_id,
        "skill_id": resource.skill_id,
        "task_id": str(resource.task_id),
        "title": resource.title,
        "lecture_markdown": resource.lecture_markdown,
        "case_guide_markdown": resource.case_guide_markdown,
        "exercise_json": resource.exercise_json,
        "review_report": resource.review_report,
        "published": resource.published,
        "manual_review_note": resource.manual_review_note,
        "created_at": resource.created_at.isoformat(),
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


@router.get("/sources/{chunk_id}", tags=["Agent Runs & Resources"])
def get_source_chunk(
    chunk_id: int,
    session: DatabaseSession,
    login: CurrentSession,
) -> dict[str, Any]:
    row = session.execute(
        select(Chunk, Document, Role)
        .join(Document, Document.id == Chunk.document_id)
        .join(Role, Role.id == Document.role_id)
        .where(Chunk.id == chunk_id)
    ).first()
    if row is None:
        raise HTTPException(404, "来源片段不存在")
    chunk, document, role = row
    if (
        role.owner_user_id is not None
        and role.owner_user_id != login.user_id
        and not _is_admin(session, login.user_id)
    ):
        raise HTTPException(404, "来源片段不存在")
    return {
        "chunk_id": chunk.id,
        "document_id": document.id,
        "role_id": document.role_id,
        "source_path": document.source_path,
        "title": document.title,
        "heading": chunk.heading,
        "start_line": chunk.start_line,
        "text": chunk.text,
        "snippet": chunk.text[:300],
        "active": document.active,
    }


@router.get("/roles/{role_id}/knowledge/search/meta", tags=["Catalog & Knowledge"])
async def search_knowledge_meta(
    role_id: str,
    session: DatabaseSession,
    login_session: OptionalSession,
    q: Annotated[str, Query(min_length=1, max_length=100)],
    limit: Annotated[int, Query(ge=1, le=20)] = 5,
    mode: Literal["auto", "lexical", "semantic", "hybrid"] = "auto",
) -> dict[str, Any]:
    phrase = q.strip()
    if not phrase:
        raise HTTPException(422, {"code": "empty_query", "message": "请输入关键词"})
    role = session.get(Role, role_id)
    if role is None or (
        role.owner_user_id is not None
        and (login_session is None or role.owner_user_id != login_session.user_id)
    ):
        raise HTTPException(404, {"code": "role_not_found", "message": "岗位不存在"})
    return await search_role_knowledge(session, role_id, phrase, limit=limit, mode=mode)

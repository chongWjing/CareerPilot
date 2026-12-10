"""AI tutor multi-turn conversation and SSE streaming endpoints with idempotent recovery."""

from __future__ import annotations

import asyncio
import json
import logging
from collections.abc import AsyncIterator, Awaitable, Callable
from datetime import UTC, datetime, timedelta
from typing import Annotated, Any
from uuid import UUID, uuid4

from fastapi import APIRouter, Depends, HTTPException, Query
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, StringConstraints
from sqlalchemy import case, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from app.database import engine
from app.learner_api import CurrentSession, DatabaseSession
from app.llm_client import LLMNotConfiguredError, get_llm_client
from app.models import (
    Conversation,
    ConversationMessage,
    LearningProfile,
    Role,
)
from app.rag_hybrid import search_role_knowledge

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/v1", tags=["AI Tutor"])


def get_tutor_llm_client() -> Any:
    """Dependency hook allowing tests to inject an LLM test double."""
    return None


def get_tutor_rag_search() -> Callable[..., Awaitable[dict[str, Any]]] | None:
    """Dependency hook allowing tests to inject a RAG search callable."""
    return None


class CreateConversationRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role_id: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=64)] | None = None
    title: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=200)] | None = None


class PostMessageRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    client_message_id: UUID
    content: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=4000)]


def _serialize_conversation(conv: Conversation) -> dict[str, Any]:
    return {
        "id": str(conv.id),
        "role_id": conv.role_id,
        "title": conv.title,
        "created_at": conv.created_at.isoformat(),
        "updated_at": conv.updated_at.isoformat(),
    }


def _serialize_message(msg: ConversationMessage) -> dict[str, Any]:
    return {
        "id": str(msg.id),
        "conversation_id": str(msg.conversation_id),
        "client_message_id": str(msg.client_message_id),
        "role": msg.role,
        "content": msg.content,
        "citations": msg.citations or [],
        "retrieval_mode": msg.retrieval_mode,
        "status": msg.status,
        "error_detail": msg.error_detail,
        "created_at": msg.created_at.isoformat(),
    }


def _owned_conversation(session: Session, user_id: UUID, conversation_id: UUID) -> Conversation:
    conv = session.get(Conversation, conversation_id)
    if conv is None or conv.user_id != user_id:
        raise HTTPException(404, "对话会话不存在")
    return conv


def _duplicate_message_response(
    session: Session,
    conversation_id: UUID,
    client_message_id: UUID,
) -> JSONResponse | None:
    existing_user = session.scalar(
        select(ConversationMessage).where(
            ConversationMessage.conversation_id == conversation_id,
            ConversationMessage.client_message_id == client_message_id,
            ConversationMessage.role == "user",
        )
    )
    if existing_user is None:
        return None
    existing_assistant = session.scalar(
        select(ConversationMessage).where(
            ConversationMessage.conversation_id == conversation_id,
            ConversationMessage.client_message_id == client_message_id,
            ConversationMessage.role == "assistant",
        )
    )
    target = existing_assistant or existing_user
    return JSONResponse(
        status_code=409,
        content={
            "code": "duplicate_client_message_id",
            "message": "消息已提交，请通过会话历史对账",
            "message_id": str(target.id),
            "user_message_id": str(existing_user.id),
            "assistant_message_id": str(existing_assistant.id) if existing_assistant else None,
            "status": target.status,
        },
    )


def _finalize_assistant_message(
    message_id: UUID,
    *,
    content: str,
    status: str,
    error_detail: str | None = None,
) -> None:
    with Session(engine) as session, session.begin():
        msg = session.get(ConversationMessage, message_id)
        if msg is None:
            return
        msg.content = content
        msg.status = status
        msg.error_detail = error_detail
        conv = session.get(Conversation, msg.conversation_id)
        if conv is not None:
            conv.updated_at = datetime.now(UTC)


def _build_tutor_messages(
    *,
    role_name: str,
    profile_summary: str | None,
    citations: list[dict[str, Any]],
    history: list[dict[str, str]],
    user_content: str,
) -> list[dict[str, str]]:
    if citations:
        evidence_lines = "\n\n".join(
            f"[{c['citation_index']}] {c['title']} - {c['heading']} ({c['source_path']}:{c['start_line']})\n"
            f"{c['text']}"
            for c in citations
        )
        grounding_rules = (
            "【检索证据约束】\n"
            "1. 必须优先依据以下经过核验的岗位知识片段回答问题，并在对应论断后使用 [n] 标注引用编号。\n"
            "2. 若给定证据不足以支撑用户问题，或问题超出当前岗位知识库覆盖范围，必须诚实说明依据不足并指出缺失点，严禁编造结论或引用。\n\n"
            f"{evidence_lines}"
        )
    else:
        grounding_rules = (
            "【检索证据约束】\n"
            "当前岗位知识库未检索到与该问题相关的材料片段。你必须诚实告知用户"
            "“当前岗位知识库中暂未检索到足够依据回答该问题”，说明需要补充的材料方向，绝不允许凭空编造事实或引用编号。"
        )

    profile_block = f"\n【学员画像】\n{profile_summary}\n" if profile_summary else ""
    system_prompt = (
        f"你是 CareerPilot「{role_name}」岗位 AI 助教。请用简洁、准确、可验证的中文解答学员问题。\n"
        f"{profile_block}\n{grounding_rules}"
    )
    messages: list[dict[str, str]] = [{"role": "system", "content": system_prompt}]
    messages.extend(history)
    messages.append({"role": "user", "content": user_content})
    return messages


def _sse_frame(event: str, payload: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.post("/conversations", status_code=201)
def create_conversation(
    payload: CreateConversationRequest,
    session: DatabaseSession,
    login: CurrentSession,
) -> dict[str, Any]:
    role_id = payload.role_id
    if role_id is None:
        profile = session.get(LearningProfile, login.user_id)
        if profile is None:
            raise HTTPException(409, "请先选择岗位或保存学习画像")
        role_id = profile.role_id
    elif session.get(Role, role_id) is None:
        raise HTTPException(404, "岗位不存在")

    now = datetime.now(UTC)
    conv = Conversation(
        id=uuid4(),
        user_id=login.user_id,
        role_id=role_id,
        title=(payload.title or "新的学习对话")[:200],
        created_at=now,
        updated_at=now,
    )
    session.add(conv)
    session.commit()
    return _serialize_conversation(conv)


@router.get("/conversations")
def list_conversations(
    session: DatabaseSession,
    login: CurrentSession,
    limit: Annotated[int | None, Query(ge=1, le=200)] = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict[str, Any]:
    query = (
        select(Conversation)
        .where(Conversation.user_id == login.user_id)
        .order_by(Conversation.updated_at.desc(), Conversation.created_at.desc())
    )
    if offset:
        query = query.offset(offset)
    if limit is not None:
        query = query.limit(limit)
    rows = list(session.scalars(query))
    return {"items": [_serialize_conversation(row) for row in rows]}


@router.get("/conversations/{conversation_id}/messages")
def list_messages(
    conversation_id: UUID,
    session: DatabaseSession,
    login: CurrentSession,
) -> dict[str, Any]:
    conv = _owned_conversation(session, login.user_id, conversation_id)
    role_order = case((ConversationMessage.role == "user", 0), else_=1)
    rows = list(
        session.scalars(
            select(ConversationMessage)
            .where(ConversationMessage.conversation_id == conv.id)
            .order_by(ConversationMessage.created_at.asc(), role_order, ConversationMessage.id.asc())
        )
    )
    return {
        "conversation_id": str(conv.id),
        "role_id": conv.role_id,
        "title": conv.title,
        "items": [_serialize_message(row) for row in rows],
    }


@router.post("/conversations/{conversation_id}/messages", response_class=StreamingResponse)
async def post_message(
    conversation_id: UUID,
    payload: PostMessageRequest,
    session: DatabaseSession,
    login: CurrentSession,
    llm_client: Annotated[Any, Depends(get_tutor_llm_client)] = None,
    rag_search: Annotated[Callable[..., Awaitable[dict[str, Any]]] | None, Depends(get_tutor_rag_search)] = None,
) -> Any:
    conv = _owned_conversation(session, login.user_id, conversation_id)
    duplicate = _duplicate_message_response(session, conv.id, payload.client_message_id)
    if duplicate is not None:
        return duplicate

    role = session.get(Role, conv.role_id)
    role_name = role.name if role else conv.role_id
    profile = session.get(LearningProfile, login.user_id)
    profile_summary = (
        f"水平={profile.level}，目标={profile.goal}，每日预算={profile.daily_minutes}分钟"
        if profile
        else None
    )

    role_order = case((ConversationMessage.role == "user", 0), else_=1)
    recent_rows = list(
        session.scalars(
            select(ConversationMessage)
            .where(
                ConversationMessage.conversation_id == conv.id,
                ConversationMessage.status == "completed",
                ConversationMessage.role.in_(("user", "assistant")),
                ConversationMessage.content != "",
            )
            .order_by(
                ConversationMessage.created_at.desc(),
                role_order.desc(),
                ConversationMessage.id.desc(),
            )
            .limit(10)
        )
    )
    history = [
        {"role": msg.role, "content": msg.content}
        for msg in reversed(recent_rows)
    ]

    search_fn = rag_search or search_role_knowledge
    bundle = await search_fn(session, conv.role_id, payload.content, limit=5, mode="auto")
    retrieval_mode = str(bundle.get("mode") or "lexical")
    raw_hits = bundle.get("results") or []

    citations_for_prompt = [
        {
            "citation_index": idx,
            "chunk_id": hit["chunk_id"],
            "document_id": hit["document_id"],
            "source_path": hit["source_path"],
            "title": hit["title"],
            "heading": hit["heading"],
            "start_line": hit["start_line"],
            "snippet": hit.get("snippet") or str(hit.get("text") or "")[:240],
            "text": hit.get("text") or hit.get("snippet") or "",
        }
        for idx, hit in enumerate(raw_hits, start=1)
    ]
    persisted_citations = [
        {k: v for k, v in item.items() if k != "text"}
        for item in citations_for_prompt
    ]

    now = datetime.now(UTC)
    user_msg = ConversationMessage(
        id=uuid4(),
        conversation_id=conv.id,
        client_message_id=payload.client_message_id,
        role="user",
        content=payload.content,
        citations=None,
        retrieval_mode=None,
        status="completed",
        error_detail=None,
        created_at=now,
    )
    assistant_id = uuid4()
    assistant_msg = ConversationMessage(
        id=assistant_id,
        conversation_id=conv.id,
        client_message_id=payload.client_message_id,
        role="assistant",
        content="",
        citations=persisted_citations,
        retrieval_mode=retrieval_mode,
        status="streaming",
        error_detail=None,
        created_at=now + timedelta(microseconds=1),
    )
    if conv.title == "新的学习对话":
        conv.title = " ".join(payload.content.split())[:36] or "新的学习对话"
    conv.updated_at = now
    conversation_id_str = str(conv.id)

    try:
        session.add(user_msg)
        session.add(assistant_msg)
        session.commit()
    except IntegrityError:
        session.rollback()
        duplicate = _duplicate_message_response(session, UUID(conversation_id_str), payload.client_message_id)
        if duplicate is not None:
            return duplicate
        raise HTTPException(409, {"code": "duplicate_client_message_id", "message": "消息已提交"}) from None

    prompt_messages = _build_tutor_messages(
        role_name=role_name,
        profile_summary=profile_summary,
        citations=citations_for_prompt,
        history=history,
        user_content=payload.content,
    )
    session.close()

    async def event_stream() -> AsyncIterator[str]:
        yield _sse_frame(
            "meta",
            {
                "conversation_id": conversation_id_str,
                "message_id": str(assistant_id),
                "client_message_id": str(payload.client_message_id),
                "retrieval_mode": retrieval_mode,
                "citations": persisted_citations,
            },
        )

        try:
            active_llm = llm_client if llm_client is not None else get_llm_client()
        except LLMNotConfiguredError:
            msg = "模型密钥未配置，请设置 .env 中的 LLM_API_KEY"
            await asyncio.to_thread(
                _finalize_assistant_message,
                assistant_id,
                content="",
                status="failed",
                error_detail=msg,
            )
            yield _sse_frame(
                "error",
                {"code": "llm_not_configured", "message": msg, "message_id": str(assistant_id)},
            )
            return

        collected: list[str] = []
        try:
            async for delta in active_llm.chat_stream(messages=prompt_messages, temperature=0.5):
                if delta:
                    collected.append(delta)
                    yield _sse_frame("delta", {"text": delta})
            full_text = "".join(collected)
            if not full_text.strip():
                raise RuntimeError("模型未返回有效回答")
            await asyncio.to_thread(
                _finalize_assistant_message,
                assistant_id,
                content=full_text,
                status="completed",
            )
            yield _sse_frame(
                "done",
                {
                    "message_id": str(assistant_id),
                    "status": "completed",
                    "citations": persisted_citations,
                },
            )
        except asyncio.CancelledError:
            await asyncio.to_thread(
                _finalize_assistant_message,
                assistant_id,
                content="".join(collected),
                status="interrupted",
                error_detail="客户端连接已中断",
            )
            raise
        except Exception as exc:
            logger.exception("Tutor streaming failed for message %s", assistant_id)
            err_text = str(exc)[:500]
            await asyncio.to_thread(
                _finalize_assistant_message,
                assistant_id,
                content="".join(collected),
                status="failed",
                error_detail=err_text,
            )
            yield _sse_frame(
                "error",
                {"code": "tutor_error", "message": err_text, "message_id": str(assistant_id)},
            )

    return StreamingResponse(
        event_stream(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )

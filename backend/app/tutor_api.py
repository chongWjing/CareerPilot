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
from app.diagnostic_feedback import summarize_error_focus
from app.fsrs_scheduler import is_due_for_review
from app.learner_api import CurrentSession, DatabaseSession
from app.llm_client import LLMNotConfiguredError, get_llm_client
from app.models import (
    Conversation,
    ConversationMessage,
    LearningProfile,
    MistakeEntry,
    Role,
    RoleSkill,
    Skill,
    SkillMastery,
    TrainingPlan,
    TrainingTask,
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


def _default_tutor_prompts(role_id: str) -> list[str]:
    if "eval" in role_id.lower() or "llm" in role_id.lower():
        return [
            "如何设计覆盖幻觉、拒答边界和推理鲁棒性的大模型评测集？",
            "模型对比实验中，如何减少人工与 LLM-as-a-Judge 的评分偏误？",
            "回归评测通过率下降时，应该按什么顺序定位问题？",
        ]
    return [
        "如何把业务场景拆解为可验证的 AI 产品验收条件？",
        "上线后一次解决率和引用有效性同时下降应该先查什么？",
        "AI 功能面对高不确定性时，降级与人工接管边界该怎么设计？",
    ]


def _build_learner_memory_context(
    session: Session,
    *,
    user_id: UUID,
    role_id: str,
    profile: LearningProfile | None,
) -> dict[str, Any]:
    """Assemble DeepTutor-inspired 3-layer learner memory scoped strictly to (user_id, role_id)."""
    now = datetime.now(UTC)

    # Layer 2a: weak skills from SkillMastery vs RoleSkill targets
    mastery_rows = session.execute(
        select(SkillMastery, RoleSkill, Skill.name)
        .join(
            RoleSkill,
            (RoleSkill.role_id == SkillMastery.role_id) & (RoleSkill.skill_id == SkillMastery.skill_id),
        )
        .join(Skill, Skill.id == SkillMastery.skill_id)
        .where(SkillMastery.user_id == user_id, SkillMastery.role_id == role_id)
    ).all()
    weak_candidates: list[tuple[float, dict[str, Any]]] = []
    for mastery, role_skill, skill_name in mastery_rows:
        score = float(mastery.score)
        target = float(role_skill.target_mastery)
        if score < target:
            weak_candidates.append(
                (
                    target - score,
                    {
                        "skill_id": mastery.skill_id,
                        "skill_name": skill_name,
                        "score": round(score, 3),
                        "target_mastery": round(target, 3),
                    },
                )
            )
    weak_candidates.sort(key=lambda item: (-item[0], item[1]["skill_id"]))
    weak_skills = [item[1] for item in weak_candidates[:2]]

    # Layer 2b: next pending training task in active plan for this role
    next_task: dict[str, Any] | None = None
    active_plan = session.scalar(
        select(TrainingPlan)
        .where(
            TrainingPlan.user_id == user_id,
            TrainingPlan.role_id == role_id,
            TrainingPlan.active.is_(True),
        )
        .order_by(TrainingPlan.version.desc(), TrainingPlan.created_at.desc())
        .limit(1)
    )
    if active_plan is not None:
        task_row = session.execute(
            select(TrainingTask, Skill.name)
            .join(Skill, Skill.id == TrainingTask.skill_id)
            .where(TrainingTask.plan_id == active_plan.id, TrainingTask.status == "pending")
            .order_by(TrainingTask.day.asc(), TrainingTask.id.asc())
            .limit(1)
        ).one_or_none()
        if task_row is not None:
            task, task_skill_name = task_row
            next_task = {
                "id": str(task.id),
                "day": int(task.day),
                "title": task.title,
                "skill_id": task.skill_id,
                "skill_name": task_skill_name,
                "minutes": int(task.minutes),
            }

    # Layer 3: recurring mistake focus + due FSRS count + role-matching profile
    mistake_rows = list(
        session.scalars(
            select(MistakeEntry).where(
                MistakeEntry.user_id == user_id,
                MistakeEntry.role_id == role_id,
            )
        )
    )
    due_mistakes = [
        row
        for row in mistake_rows
        if is_due_for_review(row.resolved, row.next_review_at, now)
    ]
    due_mistake_count = len(due_mistakes)
    raw_error_focus = summarize_error_focus(
        (row.error_tags or []) for row in due_mistakes
    )
    error_focus = [str(item["tag"]) for item in raw_error_focus if item.get("tag")]

    lines: list[str] = []
    if profile is not None and profile.role_id == role_id:
        pref_suffix = f"，偏好={profile.preferences}" if profile.preferences else ""
        lines.append(
            f"- 长期画像：水平={profile.level}，目标={profile.goal}，每日预算={profile.daily_minutes}分钟{pref_suffix}"
        )
    if weak_skills:
        weak_text = "；".join(
            f"{item['skill_name']}({round(item['score'] * 100)}%/{round(item['target_mastery'] * 100)}%)"
            for item in weak_skills
        )
        lines.append(f"- 当前薄弱项：{weak_text}")
    if error_focus or due_mistake_count > 0:
        focus_text = "、".join(error_focus) if error_focus else "概念巩固"
        lines.append(f"- FSRS 错题记忆：{due_mistake_count} 题待复训，高频错因={focus_text}")
    if next_task is not None:
        lines.append(
            f"- 当前训练推进：第 {next_task['day']} 天「{next_task['title']}」（{next_task['skill_name']}，约 {next_task['minutes']} 分钟）"
        )

    prompts: list[str] = []
    if weak_skills and error_focus:
        prompts.append(
            f"我在「{weak_skills[0]['skill_name']}」常出现「{error_focus[0]}」问题，结合岗位资料该怎么专项补强？"
        )
    elif weak_skills:
        prompts.append(
            f"围绕「{weak_skills[0]['skill_name']}」，结合岗位资料应该重点补齐哪些方法与验收标准？"
        )
    if next_task is not None:
        prompts.append(
            f"准备开始「{next_task['title']}」（{next_task['skill_name']}），核心步骤和常见避坑要点有哪些？"
        )
    for fallback in _default_tutor_prompts(role_id):
        if len(prompts) >= 3:
            break
        if fallback not in prompts:
            prompts.append(fallback)

    return {
        "role_id": role_id,
        "weak_skills": weak_skills,
        "error_focus": error_focus,
        "due_mistake_count": due_mistake_count,
        "next_task": next_task,
        "suggested_prompts": prompts[:3],
        "memory_prompt_block": "\n".join(lines),
    }


def _build_tutor_messages(
    *,
    role_name: str,
    memory_block: str | None,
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

    profile_block = f"\n【三层学习者记忆】\n{memory_block}\n" if memory_block else ""
    system_prompt = (
        f"你是 CareerPilot「{role_name}」岗位 AI 助教。请结合学习者薄弱项、高频错因与当前任务，用简洁、准确、可验证的中文解答学员问题。\n"
        f"{profile_block}\n{grounding_rules}"
    )
    messages: list[dict[str, str]] = [{"role": "system", "content": system_prompt}]
    messages.extend(history)
    messages.append({"role": "user", "content": user_content})
    return messages


def _sse_frame(event: str, payload: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.get("/me/tutor-context")
def get_tutor_context(
    session: DatabaseSession,
    login: CurrentSession,
    role_id: str | None = None,
) -> dict[str, Any]:
    profile = session.get(LearningProfile, login.user_id)
    target_role = (role_id or "").strip() or (profile.role_id if profile is not None else "")
    if not target_role:
        raise HTTPException(409, "请先选择岗位或保存学习画像")
    role = session.get(Role, target_role)
    if role is None or (role.owner_user_id is not None and role.owner_user_id != login.user_id):
        raise HTTPException(404, "岗位不存在")

    ctx = _build_learner_memory_context(
        session,
        user_id=login.user_id,
        role_id=target_role,
        profile=profile,
    )
    return {
        "role_id": ctx["role_id"],
        "weak_skills": ctx["weak_skills"],
        "error_focus": ctx["error_focus"],
        "due_mistake_count": ctx["due_mistake_count"],
        "next_task": ctx["next_task"],
        "suggested_prompts": ctx["suggested_prompts"],
    }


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
    role = session.get(Role, role_id)
    if role is None or (role.owner_user_id is not None and role.owner_user_id != login.user_id):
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
    learner_memory = _build_learner_memory_context(
        session,
        user_id=login.user_id,
        role_id=conv.role_id,
        profile=profile,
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
        memory_block=learner_memory["memory_prompt_block"],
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

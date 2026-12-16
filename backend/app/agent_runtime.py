"""Multi-agent resource generation runtime, startup recovery, and execution orchestration.

State machine:
    queued -> retrieving -> generating -> reviewing -> arbitrating
        -> published (done)
        -> reworking (up to max_rework_rounds=2 targeting failed assertions)
        -> failed (error; never force-published or assigned random review scores)

Rule checks, LLM semantic verification, and arbitration live in ``app.agent_reviewers``
and are re-exported here for callers and benchmark scripts.
"""

from __future__ import annotations

import asyncio
import json
import logging
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from typing import Any
from uuid import UUID, uuid4
from weakref import WeakKeyDictionary

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.agent_reviewers import (
    REQUIRED_GUIDE_SECTIONS,
    arbitrate_reviews,
    merge_semantic_into_reviews,
    review_draft_rules,
    review_draft_semantic,
)
from app.config import load_settings
from app.database import engine
from app.llm_client import LLMNotConfiguredError, get_llm_client
from app.models import (
    AgentEvent,
    AgentRun,
    LearningProfile,
    LearningResource,
    ResourceCitation,
    Role,
    Skill,
    TrainingTask,
)
from app.rag_hybrid import search_role_knowledge

logger = logging.getLogger(__name__)

__all__ = [
    "REQUIRED_GUIDE_SECTIONS",
    "active_run_task_count",
    "arbitrate_reviews",
    "execute_agent_run",
    "grade_practical_case",
    "merge_semantic_into_reviews",
    "recover_interrupted_runs",
    "review_draft_rules",
    "review_draft_semantic",
    "schedule_agent_run",
]

_LOOP_SEMAPHORES: WeakKeyDictionary[asyncio.AbstractEventLoop, asyncio.Semaphore] = WeakKeyDictionary()
_ACTIVE_TASKS: set[asyncio.Task[None]] = set()


def _get_loop_semaphore() -> asyncio.Semaphore:
    loop = asyncio.get_running_loop()
    sem = _LOOP_SEMAPHORES.get(loop)
    if sem is None:
        cfg = load_settings()
        sem = asyncio.Semaphore(cfg.max_generation_concurrency)
        _LOOP_SEMAPHORES[loop] = sem
    return sem


def active_run_task_count() -> int:
    return len(_ACTIVE_TASKS)


def _utc_now() -> datetime:
    return datetime.now(UTC)


def _append_event(
    session: Session,
    run: AgentRun,
    *,
    kind: str,
    stage: str,
    payload: dict[str, Any] | None = None,
) -> AgentEvent:
    max_seq = session.scalar(
        select(func.max(AgentEvent.seq)).where(AgentEvent.run_id == run.id)
    ) or 0
    seq = int(max_seq) + 1
    now = _utc_now()
    data = {
        "run_id": str(run.id),
        "seq": seq,
        "status": run.status,
        "stage": stage,
        "rework_count": run.rework_count,
        **(payload or {}),
    }
    event = AgentEvent(
        run_id=run.id,
        seq=seq,
        kind=kind,
        stage=stage,
        data=data,
        created_at=now,
    )
    run.stage = stage
    run.updated_at = now
    session.add(event)
    return event


def recover_interrupted_runs(session: Session | None = None) -> int:
    """Mark stale queued/running runs as interrupted on process startup."""
    def _recover(db: Session) -> int:
        stale_runs = list(
            db.scalars(
                select(AgentRun)
                .where(AgentRun.status.in_(("queued", "running")))
                .order_by(AgentRun.created_at)
                .with_for_update()
            )
        )
        message = "服务重启，运行已中断，请点击重试"
        for run in stale_runs:
            run.status = "interrupted"
            run.error_message = message
            _append_event(
                db,
                run,
                kind="error",
                stage="interrupted",
                payload={"code": "run_interrupted", "message": message},
            )
        return len(stale_runs)

    if session is not None:
        return _recover(session)
    with Session(engine) as owned, owned.begin():
        return _recover(owned)


async def _generate_draft(
    llm_client: Any,
    *,
    role_name: str,
    skill_name: str,
    task_title: str,
    task_activity: str,
    task_difficulty: str,
    profile: dict[str, Any] | None,
    evidence: list[dict[str, Any]],
    revision_feedback: list[dict[str, Any]],
    previous_draft: dict[str, Any] | None,
) -> dict[str, Any]:
    evidence_block = "\n\n".join(
        f"[{item['index']}] {item['title']}｜{item['heading']} ({item['source_path']}:{item['start_line']})\n"
        f"{item['text']}"
        for item in evidence
    )
    profile_hint = json.dumps(profile, ensure_ascii=False) if profile else "无额外画像"

    system_prompt = (
        "你是 CareerPilot 个性化岗位训练资源生成专家。"
        "你必须严格依据给定的岗位检索证据 [1]..[N] 生成训练包，不得编造不存在的引用编号或超出资料依据的事实。\n"
        "请只返回一个 JSON 对象，字段如下：\n"
        "{\n"
        '  "title": "训练资源标题",\n'
        '  "lecture_markdown": "不少于180字的结构化讲义，关键结论后附 [n] 引用",\n'
        '  "case_guide_markdown": "包含 ## 环境与前置条件、## 操作步骤（至少3条 1. 2. 3. 编号步骤）、## 预期结果、## 异常处理、## 安全边界、## 验收清单 的实战案例指南，并附 [n] 引用",\n'
        '  "exercise_json": {\n'
        '    "items": [\n'
        '      {"id": "ex-1", "type": "mcq", "difficulty": "basic", "question": "...", "options": [{"id": "a", "text": "..."}, {"id": "b", "text": "..."}], "answer": "a", "explanation": "... [1]", "source_index": 1},\n'
        '      {"id": "ex-2", "type": "mcq", "difficulty": "medium", "question": "...", "options": [{"id": "a", "text": "..."}, {"id": "b", "text": "..."}], "answer": "b", "explanation": "... [1]", "source_index": 1},\n'
        '      {"id": "ex-3", "type": "mcq", "difficulty": "challenge", "question": "...", "options": [{"id": "a", "text": "..."}, {"id": "b", "text": "..."}], "answer": "a", "explanation": "... [2]", "source_index": 2}\n'
        "    ]\n"
        "  }\n"
        "}"
    )

    revision_section = ""
    if revision_feedback:
        revision_section = (
            "\n\n【上一轮审核未通过断言，必须针对性修复】\n"
            + json.dumps(revision_feedback, ensure_ascii=False, indent=2)
        )
        if previous_draft:
            revision_section += (
                "\n\n【上一轮草稿摘要（保留通过部分，修复失败断言）】\n"
                + json.dumps(previous_draft, ensure_ascii=False)[:2500]
            )

    user_prompt = (
        f"目标岗位：{role_name}\n"
        f"核心能力：{skill_name}\n"
        f"当前任务：{task_title}（{task_activity}，难度：{task_difficulty}）\n"
        f"学员画像：{profile_hint}\n\n"
        f"【可用检索证据（仅允许使用这些编号）】\n{evidence_block}"
        f"{revision_section}"
    )
    raw = await llm_client.chat_structured(
        messages=[
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        temperature=0.3,
    )
    ex_json = raw.get("exercise_json")
    if not isinstance(ex_json, dict):
        ex_json = {"items": ex_json if isinstance(ex_json, list) else []}
    if not isinstance(ex_json.get("items"), list):
        ex_json["items"] = []

    return {
        "title": str(raw.get("title") or f"{task_title} · 训练资源")[:240],
        "lecture_markdown": str(raw.get("lecture_markdown") or ""),
        "case_guide_markdown": str(raw.get("case_guide_markdown") or ""),
        "exercise_json": ex_json,
    }


def _load_run_context(run_id: UUID) -> dict[str, Any] | None:
    with Session(engine) as session:
        run = session.get(AgentRun, run_id)
        if run is None:
            return None
        task = session.get(TrainingTask, run.task_id)
        if task is None:
            return None
        role = session.get(Role, run.role_id)
        skill = session.get(Skill, task.skill_id)
        profile = session.get(LearningProfile, run.user_id)
        return {
            "run_id": run.id,
            "user_id": run.user_id,
            "role_id": run.role_id,
            "role_name": role.name if role else run.role_id,
            "task_id": task.id,
            "skill_id": task.skill_id,
            "skill_name": skill.name if skill else task.skill_id,
            "task_title": task.title,
            "task_activity": task.activity,
            "task_difficulty": task.difficulty,
            "profile": (
                {
                    "level": profile.level,
                    "goal": profile.goal,
                    "daily_minutes": profile.daily_minutes,
                    "preferences": profile.preferences,
                }
                if profile
                else None
            ),
        }


def _record_step(
    run_id: UUID,
    *,
    status: str,
    stage: str,
    kind: str,
    rework_count: int | None = None,
    error_message: str | None = None,
    result_summary: dict[str, Any] | None = None,
    payload: dict[str, Any] | None = None,
) -> None:
    with Session(engine) as session, session.begin():
        run = session.scalar(select(AgentRun).where(AgentRun.id == run_id).with_for_update())
        if run is None:
            return
        run.status = status
        if rework_count is not None:
            run.rework_count = rework_count
        if error_message is not None:
            run.error_message = error_message
        if result_summary is not None:
            run.result_summary = result_summary
        _append_event(session, run, kind=kind, stage=stage, payload=payload)


def _persist_terminal_resource(
    run_id: UUID,
    *,
    ctx: dict[str, Any],
    draft: dict[str, Any],
    evidence: list[dict[str, Any]],
    review_report: dict[str, Any],
    published: bool,
    rework_count: int,
    error_message: str | None = None,
) -> UUID:
    with Session(engine) as session, session.begin():
        run = session.scalar(select(AgentRun).where(AgentRun.id == run_id).with_for_update())
        if run is None:
            raise RuntimeError(f"AgentRun {run_id} disappeared")
        now = _utc_now()
        resource_id = uuid4()
        resource = LearningResource(
            id=resource_id,
            run_id=run.id,
            user_id=ctx["user_id"],
            role_id=ctx["role_id"],
            skill_id=ctx["skill_id"],
            task_id=ctx["task_id"],
            title=str(draft.get("title") or ctx["task_title"])[:240],
            lecture_markdown=str(draft.get("lecture_markdown") or ""),
            case_guide_markdown=str(draft.get("case_guide_markdown") or ""),
            exercise_json=draft.get("exercise_json") or {"items": []},
            review_report=review_report,
            published=published,
            manual_review_note=None,
            created_at=now,
        )
        session.add(resource)
        session.flush()

        for item in evidence:
            session.add(
                ResourceCitation(
                    id=uuid4(),
                    resource_id=resource_id,
                    citation_index=int(item["index"]),
                    chunk_id=item.get("chunk_id"),
                    source_path=str(item["source_path"]),
                    title=str(item["title"]),
                    heading=str(item["heading"]),
                    start_line=int(item.get("start_line") or 1),
                    snippet=str(item.get("snippet") or "")[:500],
                )
            )

        run.rework_count = rework_count
        run.result_summary = {
            "resource_id": str(resource_id),
            "published": published,
            "decision": review_report.get("arbiter", {}).get("decision"),
            "quality_score": review_report.get("arbiter", {}).get("quality_score"),
            "hallucination_rate": review_report.get("arbiter", {}).get("hallucination_rate"),
        }
        if published:
            run.status = "published"
            run.error_message = None
            _append_event(
                session,
                run,
                kind="done",
                stage="done",
                payload={
                    "resource_id": str(resource_id),
                    "published": True,
                    "quality_score": run.result_summary["quality_score"],
                },
            )
        else:
            run.status = "failed"
            run.error_message = error_message or "资源审核未通过"
            _append_event(
                session,
                run,
                kind="error",
                stage="failed",
                payload={
                    "code": "review_failed_max_rework",
                    "message": run.error_message,
                    "resource_id": str(resource_id),
                    "published": False,
                },
            )
        return resource_id


async def execute_agent_run(
    run_id: UUID,
    *,
    llm_client: Any = None,
    rag_search: Callable[..., Awaitable[dict[str, Any]]] | None = None,
) -> None:
    """Execute one AgentRun through the bounded multi-agent state machine."""
    sem = _get_loop_semaphore()
    async with sem:
        ctx = await asyncio.to_thread(_load_run_context, run_id)
        if ctx is None:
            return

        cfg = load_settings()
        max_rework = cfg.max_rework_rounds

        # 1. Resolve LLM client upfront (never fake outputs when key is missing).
        try:
            active_llm = llm_client if llm_client is not None else get_llm_client()
        except LLMNotConfiguredError:
            msg = "模型密钥未配置，请设置 .env 中的 LLM_API_KEY"
            await asyncio.to_thread(
                _record_step,
                run_id,
                status="failed",
                stage="failed",
                kind="error",
                error_message=msg,
                payload={"code": "llm_not_configured", "message": msg},
            )
            return

        try:
            # 2. Retrieve role-scoped evidence.
            await asyncio.to_thread(
                _record_step,
                run_id,
                status="running",
                stage="retrieving",
                kind="progress",
                payload={"message": "正在按岗位检索相关知识片段"},
            )
            search_fn = rag_search or search_role_knowledge
            query = f"{ctx['skill_name']} {ctx['task_title']} {ctx['task_activity']}".strip()

            async def _do_retrieve(q: str) -> dict[str, Any]:
                with Session(engine) as session:
                    return await search_fn(session, ctx["role_id"], q, limit=6, mode="auto")

            bundle = await _do_retrieve(query)
            raw_hits = bundle.get("results") or []
            if not raw_hits and ctx["skill_name"]:
                bundle = await _do_retrieve(ctx["skill_name"])
                raw_hits = bundle.get("results") or []

            if not raw_hits:
                msg = "当前岗位知识库未检索到可用依据，无法生成有证据支撑的训练资源"
                await asyncio.to_thread(
                    _record_step,
                    run_id,
                    status="failed",
                    stage="retrieving",
                    kind="error",
                    error_message=msg,
                    payload={"code": "insufficient_knowledge", "message": msg},
                )
                return

            evidence = [
                {
                    "index": idx,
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

            rework_count = 0
            revision_feedback: list[dict[str, Any]] = []
            previous_draft: dict[str, Any] | None = None

            while True:
                stage_name = "reworking" if rework_count > 0 else "generating"
                await asyncio.to_thread(
                    _record_step,
                    run_id,
                    status="running",
                    stage=stage_name,
                    kind="progress",
                    rework_count=rework_count,
                    payload={
                        "message": (
                            f"正在进行第 {rework_count} 轮定向返工"
                            if rework_count > 0
                            else "正在生成个性化讲义、实战指南与练习"
                        ),
                        "evidence_count": len(evidence),
                        "retrieval_mode": bundle.get("mode", "lexical"),
                    },
                )

                draft = await _generate_draft(
                    active_llm,
                    role_name=ctx["role_name"],
                    skill_name=ctx["skill_name"],
                    task_title=ctx["task_title"],
                    task_activity=ctx["task_activity"],
                    task_difficulty=ctx["task_difficulty"],
                    profile=ctx["profile"],
                    evidence=evidence,
                    revision_feedback=revision_feedback,
                    previous_draft=previous_draft,
                )
                previous_draft = draft

                # 3. Review (rule checks + LLM semantic claim-to-evidence review)
                await asyncio.to_thread(
                    _record_step,
                    run_id,
                    status="running",
                    stage="reviewing",
                    kind="progress",
                    rework_count=rework_count,
                    payload={"message": "正在执行规则完整性校验与语义证据核对"},
                )
                rule_reviews = review_draft_rules(draft, evidence, skill_name=ctx["skill_name"])
                semantic_review = await review_draft_semantic(active_llm, draft, evidence)
                combined_reviews = merge_semantic_into_reviews(rule_reviews, semantic_review)

                await asyncio.to_thread(
                    _record_step,
                    run_id,
                    status="running",
                    stage="reviewing",
                    kind="review",
                    rework_count=rework_count,
                    payload={"reviews": combined_reviews},
                )

                # 4. Arbitrate (publish, rework, or fail)
                decision_result = arbitrate_reviews(
                    combined_reviews,
                    draft,
                    rework_count=rework_count,
                    max_rework_rounds=max_rework,
                )
                await asyncio.to_thread(
                    _record_step,
                    run_id,
                    status="running",
                    stage="arbitrating",
                    kind="decision",
                    rework_count=rework_count,
                    payload=decision_result,
                )

                review_report = {
                    "reviews": combined_reviews,
                    "arbiter": decision_result,
                }
                decision = decision_result["decision"]
                if decision == "publish":
                    await asyncio.to_thread(
                        _persist_terminal_resource,
                        run_id,
                        ctx=ctx,
                        draft=draft,
                        evidence=evidence,
                        review_report=review_report,
                        published=True,
                        rework_count=rework_count,
                    )
                    return

                if decision == "rework":
                    rework_count += 1
                    revision_feedback = list(decision_result.get("failed_assertions") or [])
                    continue

                # Exhausted max_rework_rounds -> persist unpublished draft + fail honestly.
                await asyncio.to_thread(
                    _persist_terminal_resource,
                    run_id,
                    ctx=ctx,
                    draft=draft,
                    evidence=evidence,
                    review_report=review_report,
                    published=False,
                    rework_count=rework_count,
                    error_message=decision_result["summary"],
                )
                return

        except Exception as exc:
            logger.exception("Agent run %s failed unexpectedly", run_id)
            err_msg = f"训练资源生成失败：{exc}"
            await asyncio.to_thread(
                _record_step,
                run_id,
                status="failed",
                stage="failed",
                kind="error",
                error_message=err_msg[:500],
                payload={"code": "runtime_error", "message": err_msg[:500]},
            )


def schedule_agent_run(
    run_id: UUID,
    *,
    llm_client: Any = None,
    rag_search: Callable[..., Awaitable[dict[str, Any]]] | None = None,
) -> asyncio.Task[None]:
    """Schedule an AgentRun on the running asyncio event loop and track its task."""
    task = asyncio.create_task(
        execute_agent_run(run_id, llm_client=llm_client, rag_search=rag_search)
    )
    _ACTIVE_TASKS.add(task)
    task.add_done_callback(_ACTIVE_TASKS.discard)
    return task


async def grade_practical_case(
    *,
    question: dict[str, Any],
    answer_text: str,
    rubric: list[dict[str, Any]],
) -> dict[str, Any]:
    """Delegate rubric-based practical case grading to the unified LLM client."""
    from app.llm_client import grade_practical_case as llm_grade_practical_case

    return await llm_grade_practical_case(
        prompt=str(question.get("prompt") or ""),
        rubric=rubric,
        submission=answer_text,
    )

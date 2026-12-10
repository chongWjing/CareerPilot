"""Multi-agent resource generation runtime, review checks, arbitration, and startup recovery.

State machine:
    queued -> retrieving -> generating -> reviewing -> arbitrating
        -> published (done)
        -> reworking (up to max_rework_rounds=2 targeting failed assertions)
        -> failed (error; never force-published or assigned random review scores)

Adapted from StudyMate's ``review_agents.py`` (rule-based citation, section,
and exercise checks) and ``arbiter_agent.py`` (structured release gates),
adding LLM semantic claim-to-evidence verification and atomic PostgreSQL persistence.
"""

from __future__ import annotations

import asyncio
import json
import logging
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from typing import Any
from uuid import UUID, uuid4
from weakref import WeakKeyDictionary

from sqlalchemy import func, select
from sqlalchemy.orm import Session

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

REQUIRED_GUIDE_SECTIONS: tuple[tuple[str, str, str], ...] = (
    ("环境与前置条件", "high", "补充环境、工具、输入数据和必要前置条件"),
    ("操作步骤", "blocker", "给出至少 3 条编号步骤，并写明每步操作与输入"),
    ("预期结果", "high", "为实操过程补充可观察的预期结果"),
    ("异常处理", "blocker", "补充失败停止、排查和回退策略"),
    ("安全边界", "blocker", "明确教学仿真、数据合规和自动纠偏边界"),
    ("验收清单", "high", "提供可勾选的完成与质量检查项"),
)
_STEP_LINE_RE = re.compile(r"(?m)^\s*\d+[.、]")
_CITATION_RE = re.compile(r"\[(\d+)\]")
_DIFFICULTY_MAP = {"basic": 1, "beginner": 1, "1": 1, "medium": 2, "intermediate": 2, "2": 2, "challenge": 3, "advanced": 3, "3": 3, "4": 4}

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


def _finding(code: str, severity: str, message: str, suggestion: str, target: str) -> dict[str, str]:
    return {
        "code": code,
        "severity": severity,
        "message": message,
        "suggestion": suggestion,
        "target": target,
    }


def _build_review_result(
    reviewer: str,
    score: int,
    findings: list[dict[str, str]],
    metrics: dict[str, Any],
    target: str,
) -> dict[str, Any]:
    has_blocker = any(item["severity"] == "blocker" for item in findings)
    clamped = max(0, min(100, int(score)))
    status = "fail" if has_blocker or clamped < 70 else "warn" if findings or clamped < 85 else "pass"
    return {
        "reviewer": reviewer,
        "status": status,
        "score": clamped,
        "findings": findings,
        "metrics": metrics,
        "target": target,
        "decision": "accept" if status == "pass" and not findings else "rework",
    }


def _parse_difficulty(value: Any) -> int:
    key = str(value or "2").strip().casefold()
    return _DIFFICULTY_MAP.get(key, 2)


def review_draft_rules(
    draft: dict[str, Any],
    evidence: list[dict[str, Any]],
    *,
    skill_name: str = "",
) -> dict[str, dict[str, Any]]:
    """Run deterministic StudyMate-adapted citation, section, and exercise checks."""
    lecture = str(draft.get("lecture_markdown") or "")
    guide = str(draft.get("case_guide_markdown") or "")
    exercise_json = draft.get("exercise_json") or {}
    exercises = exercise_json.get("items") if isinstance(exercise_json, dict) else []
    if not isinstance(exercises, list):
        exercises = []

    valid_indexes = {int(item["index"]) for item in evidence if "index" in item}

    # 1. Evidence & citation review
    ev_findings: list[dict[str, str]] = []
    lecture_cited = {int(m) for m in _CITATION_RE.findall(lecture)}
    lecture_invalid = sorted(lecture_cited - valid_indexes)
    if not valid_indexes:
        ev_findings.append(
            _finding(
                "missing_evidence",
                "blocker",
                "未检索到可追溯的岗位知识来源",
                "重新检索岗位知识库并绑定有效 [n] 引用",
                "lecture",
            )
        )
    if valid_indexes and not lecture_cited:
        ev_findings.append(
            _finding(
                "citations_not_used",
                "high",
                "讲义正文未标注 [n] 来源引用",
                "在核心专业结论后补充对应的 [n] 引用编号",
                "lecture",
            )
        )
    if lecture_invalid:
        ev_findings.append(
            _finding(
                "invalid_citation_index",
                "blocker",
                f"讲义引用了不存在的来源编号：{lecture_invalid}",
                "删除无效引用编号，仅引用检索返回的编号",
                "lecture",
            )
        )
    compact_lecture_len = len(re.sub(r"\s+", "", lecture))
    if compact_lecture_len < 120:
        ev_findings.append(
            _finding(
                "insufficient_explanation",
                "medium",
                "讲义正文过短，不足以覆盖概念定义、工作流与边界",
                "补充岗位场景解释、核心步骤与常见误区，并绑定引用",
                "lecture",
            )
        )

    guide_cited = {int(m) for m in _CITATION_RE.findall(guide)}
    guide_invalid = sorted(guide_cited - valid_indexes)
    if not valid_indexes or not guide_cited:
        ev_findings.append(
            _finding(
                "guide_claims_unsupported",
                "blocker",
                "实战案例指南未与知识库来源 [n] 建立绑定",
                "在实战指南关键步骤中补充有效的 [n] 引用编号",
                "guide",
            )
        )
    if guide_invalid:
        ev_findings.append(
            _finding(
                "guide_invalid_citation_index",
                "blocker",
                f"实战案例指南引用了不存在的编号：{guide_invalid}",
                "仅使用检索证据列表内的有效 [n] 编号",
                "guide",
            )
        )

    unsupported_exercises: list[str] = []
    for idx, item in enumerate(exercises, start=1):
        if not isinstance(item, dict):
            unsupported_exercises.append(str(idx))
            continue
        try:
            src_idx = int(item.get("source_index") or 0)
        except (TypeError, ValueError):
            src_idx = 0
        if src_idx not in valid_indexes or not str(item.get("question") or "").strip():
            unsupported_exercises.append(str(item.get("id") or idx))

    if not exercises or unsupported_exercises:
        ev_findings.append(
            _finding(
                "quiz_claims_unsupported",
                "blocker",
                f"练习题缺少有效知识来源或题干不完整：{unsupported_exercises or ['empty']}",
                "为每道练习题绑定有效 source_index 并补充完整题干与解析",
                "exercise",
            )
        )

    lecture_ok = bool(valid_indexes and lecture_cited and not lecture_invalid)
    guide_ok = bool(valid_indexes and guide_cited and not guide_invalid)
    total_units = 2 + max(len(exercises), 1)
    unsupported_units = int(not lecture_ok) + int(not guide_ok) + (
        len(unsupported_exercises) if exercises else 1
    )
    hallucination_rate = round(unsupported_units / total_units * 100, 2)
    ev_score = round(100 - hallucination_rate)
    if compact_lecture_len < 120:
        ev_score -= 10
    if valid_indexes and not lecture_cited:
        ev_score -= 15

    evidence_review = _build_review_result(
        "事实与来源校验",
        ev_score,
        ev_findings,
        {
            "citation_count": len(valid_indexes),
            "lecture_used_citations": sorted(lecture_cited & valid_indexes),
            "guide_used_citations": sorted(guide_cited & valid_indexes),
            "exercise_count": len(exercises),
            "unsupported_exercise_count": len(unsupported_exercises),
            "total_units": total_units,
            "unsupported_units": unsupported_units,
            "hallucination_rate": hallucination_rate,
        },
        "lecture",
    )

    # 2. Practical case guide completeness review
    pr_findings: list[dict[str, str]] = []
    missing_sections: list[str] = []
    for section, severity, suggestion in REQUIRED_GUIDE_SECTIONS:
        if section not in guide:
            missing_sections.append(section)
            pr_findings.append(
                _finding(
                    f"missing_{section}",
                    severity,
                    f"实战案例指南缺少“{section}”",
                    suggestion,
                    "guide",
                )
            )
    numbered_steps = len(_STEP_LINE_RE.findall(guide))
    if numbered_steps < 3:
        pr_findings.append(
            _finding(
                "steps_not_actionable",
                "high",
                f"实战指南可执行编号步骤不足 3 项（当前 {numbered_steps} 项）",
                "使用 1. 2. 3. 编号拆解准备、执行与验收步骤",
                "guide",
            )
        )
    if not guide_cited:
        pr_findings.append(
            _finding(
                "guide_missing_evidence",
                "blocker",
                "实战指南缺少领域知识 [n] 引用",
                "为实操步骤补充对应来源编号",
                "guide",
            )
        )
    completeness = round((len(REQUIRED_GUIDE_SECTIONS) - len(missing_sections)) / len(REQUIRED_GUIDE_SECTIONS) * 100)
    pr_score = completeness - (30 if not guide_cited else 0) - (15 if numbered_steps < 3 else 0)
    practice_review = _build_review_result(
        "实操规范校验",
        pr_score,
        pr_findings,
        {
            "section_completeness": completeness,
            "missing_sections": missing_sections,
            "numbered_steps": numbered_steps,
            "safety_boundary_present": "安全边界" in guide,
        },
        "guide",
    )

    # 3. Exercise tiers & skill coverage review
    df_findings: list[dict[str, str]] = []
    difficulties = [_parse_difficulty(item.get("difficulty")) for item in exercises if isinstance(item, dict)]
    if len(exercises) < 3:
        df_findings.append(
            _finding(
                "insufficient_tiered_items",
                "blocker",
                f"分阶练习少于 3 题（当前 {len(exercises)} 题）",
                "至少生成 3 道覆盖不同难度的练习题",
                "exercise",
            )
        )
    if exercises and len(set(difficulties)) < 2:
        df_findings.append(
            _finding(
                "single_difficulty",
                "high",
                "练习题集中在单一难度层级，缺乏基础/进阶区分",
                "提供 basic、medium、challenge 等多层级题目",
                "exercise",
            )
        )
    corpus = "\n".join(
        [lecture, guide] + [str(item.get("question") or "") for item in exercises if isinstance(item, dict)]
    )
    coverage = 100
    if skill_name and skill_name not in corpus:
        tokens = [tok for tok in re.findall(r"[a-zA-Z0-9_]+|[\u4e00-\u9fff]{2,}", skill_name)]
        matched = sum(1 for tok in tokens if tok in corpus)
        coverage = round(matched / len(tokens) * 100) if tokens else 0
        if coverage < 90:
            df_findings.append(
                _finding(
                    "core_coverage_low",
                    "high",
                    f"输出内容未充分覆盖目标能力“{skill_name}”",
                    f"在讲义、指南和练习中显式聚焦“{skill_name}”核心方法与指标",
                    "lecture",
                )
            )
    count_score = min(100, round(len(exercises) / 3 * 100)) if exercises else 0
    diversity_score = 100 if len(set(difficulties)) >= 2 else (50 if exercises else 0)
    df_score = round(count_score * 0.4 + diversity_score * 0.3 + coverage * 0.3)
    difficulty_review = _build_review_result(
        "难度与覆盖校验",
        df_score,
        df_findings,
        {
            "exercise_count": len(exercises),
            "difficulty_levels": sorted(set(difficulties)),
            "core_coverage": coverage,
        },
        "exercise",
    )

    return {
        "evidence_review": evidence_review,
        "practice_review": practice_review,
        "difficulty_review": difficulty_review,
    }


async def review_draft_semantic(
    llm_client: Any,
    draft: dict[str, Any],
    evidence: list[dict[str, Any]],
) -> dict[str, Any]:
    """Use LLM to verify key claims in the generated draft against retrieved evidence."""
    evidence_block = "\n".join(
        f"[{item['index']}] {item['title']} - {item['heading']} ({item['source_path']}:{item['start_line']})\n"
        f"{item.get('text') or item.get('snippet') or ''}"
        for item in evidence
    )
    system_prompt = (
        "你是严谨的事实与证据语义审核员。请核对讲义、实战指南和练习题中的关键专业主张是否得到给定检索证据的真实支持。"
        "必须只返回 JSON 对象：\n"
        '{"claims": [{"section": "lecture"|"guide"|"exercise", "claim": str, "cited_index": int, '
        '"verdict": "supported"|"insufficient"|"contradicted", "reason": str, "suggestion": str}], '
        '"overall_verdict": "pass"|"rework"}'
    )
    supplied_claims = draft.get("claims")
    claim_block = (
        "\n\n【需逐条核验的主张与引用编号】\n"
        + json.dumps(supplied_claims, ensure_ascii=False)
        if isinstance(supplied_claims, list) and supplied_claims
        else ""
    )
    user_prompt = (
        f"【检索证据】\n{evidence_block}\n\n"
        f"【待审核草稿】\n"
        f"讲义：\n{draft.get('lecture_markdown', '')[:3000]}\n\n"
        f"实战指南：\n{draft.get('case_guide_markdown', '')[:3000]}\n\n"
        f"练习题：\n{json.dumps(draft.get('exercise_json') or {}, ensure_ascii=False)[:2500]}"
        f"{claim_block}"
    )
    parsed = await llm_client.chat_structured(
        messages=[
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        temperature=0.1,
    )
    valid_indexes = {int(item["index"]) for item in evidence if "index" in item}
    raw_claims = parsed.get("claims")
    claims: list[dict[str, Any]] = []
    findings: list[dict[str, str]] = []

    if isinstance(raw_claims, list):
        for entry in raw_claims:
            if not isinstance(entry, dict):
                continue
            section = str(entry.get("section") or "lecture").strip()
            if section not in {"lecture", "guide", "exercise"}:
                section = "lecture"
            verdict = str(entry.get("verdict") or "supported").strip().casefold()
            if verdict not in {"supported", "insufficient", "contradicted"}:
                verdict = "insufficient"
            try:
                cited_idx = int(entry.get("cited_index") or 0)
            except (TypeError, ValueError):
                cited_idx = 0
            claim_text = str(entry.get("claim") or "").strip()
            reason = str(entry.get("reason") or "").strip()
            suggestion = str(entry.get("suggestion") or "").strip() or "补充与检索证据一致的表述并纠正引用"

            if cited_idx not in valid_indexes:
                verdict = "insufficient"
                findings.append(
                    _finding(
                        "semantic_invalid_citation",
                        "blocker",
                        f"主张“{claim_text[:60]}”引用了无效来源 [{cited_idx}]",
                        suggestion,
                        section,
                    )
                )
            elif verdict == "contradicted":
                findings.append(
                    _finding(
                        "semantic_claim_contradicted",
                        "blocker",
                        f"主张与证据[{cited_idx}]矛盾：{claim_text[:60]}（{reason}）",
                        suggestion,
                        section,
                    )
                )
            elif verdict == "insufficient":
                findings.append(
                    _finding(
                        "semantic_claim_insufficient",
                        "blocker",
                        f"证据[{cited_idx}]不足以支持主张：{claim_text[:60]}（{reason}）",
                        suggestion,
                        section,
                    )
                )
            claims.append(
                {
                    "section": section,
                    "claim": claim_text,
                    "cited_index": cited_idx,
                    "verdict": verdict,
                    "reason": reason,
                    "suggestion": suggestion,
                }
            )

    if not claims:
        findings.append(
            _finding(
                "semantic_claims_empty",
                "blocker",
                "语义审核未识别到可核验的引用主张",
                "确保讲义、指南和练习题均包含明确的专业主张与 [n] 引用",
                "lecture",
            )
        )

    overall = "rework" if findings or str(parsed.get("overall_verdict") or "").casefold() == "rework" else "pass"
    return {
        "claims": claims,
        "findings": findings,
        "overall_verdict": overall,
    }


def merge_semantic_into_reviews(
    rule_reviews: dict[str, dict[str, Any]],
    semantic_review: dict[str, Any],
) -> dict[str, dict[str, Any]]:
    """Combine deterministic rule checks with LLM semantic claim-to-evidence results."""
    merged = {
        key: {
            **value,
            "findings": list(value.get("findings") or []),
            "metrics": dict(value.get("metrics") or {}),
        }
        for key, value in rule_reviews.items()
    }
    ev = merged["evidence_review"]
    semantic_findings = list(semantic_review.get("findings") or [])
    claims = list(semantic_review.get("claims") or [])
    ev["findings"].extend(semantic_findings)
    ev["semantic_claims"] = claims

    rule_total = int(ev["metrics"].get("total_units") or 0)
    rule_bad = int(ev["metrics"].get("unsupported_units") or 0)
    sem_total = len(claims)
    sem_bad = sum(1 for c in claims if c.get("verdict") != "supported")
    combined_total = rule_total + sem_total
    combined_bad = rule_bad + sem_bad
    hallucination_rate = round(combined_bad / combined_total * 100, 2) if combined_total else 100.0
    ev["metrics"]["semantic_claim_count"] = sem_total
    ev["metrics"]["semantic_failed_claims"] = sem_bad
    ev["metrics"]["hallucination_rate"] = hallucination_rate

    recomputed_score = round(100 - hallucination_rate)
    if ev["metrics"].get("citation_count", 0) and not ev["metrics"].get("lecture_used_citations"):
        recomputed_score -= 15
    ev_updated = _build_review_result(
        ev["reviewer"],
        min(int(ev["score"]), recomputed_score) if semantic_findings else ev["score"],
        ev["findings"],
        ev["metrics"],
        ev["target"],
    )
    ev_updated["semantic_claims"] = claims
    merged["evidence_review"] = ev_updated
    return merged


def arbitrate_reviews(
    reviews: dict[str, dict[str, Any]],
    draft: dict[str, Any],
    *,
    rework_count: int,
    max_rework_rounds: int = 2,
) -> dict[str, Any]:
    """Decide publish, targeted rework, or fail purely from structured review evidence."""
    findings = [
        finding
        for review in reviews.values()
        for finding in (review.get("findings") or [])
    ]
    blockers = [item for item in findings if item.get("severity") == "blocker"]
    nonpassing_reviews = [
        name
        for name, review in reviews.items()
        if review.get("decision") != "accept"
        or review.get("status") != "pass"
        or int(review.get("score", 0)) < 85
    ]

    ev_metrics = (reviews.get("evidence_review") or {}).get("metrics") or {}
    df_metrics = (reviews.get("difficulty_review") or {}).get("metrics") or {}
    hallucination_rate = float(ev_metrics.get("hallucination_rate", 100.0))
    core_coverage = float(df_metrics.get("core_coverage", 0.0))

    exercises = (draft.get("exercise_json") or {}).get("items") or []
    missing_sections = [
        name
        for name, present in (
            ("lecture", bool(str(draft.get("lecture_markdown") or "").strip())),
            ("guide", bool(str(draft.get("case_guide_markdown") or "").strip())),
            ("exercise", bool(exercises)),
        )
        if not present
    ]
    quality_metrics = {
        "hallucination_rate": {
            "value": hallucination_rate,
            "operator": "<",
            "threshold": 5.0,
            "passed": hallucination_rate < 5.0,
        },
        "core_coverage": {
            "value": core_coverage,
            "operator": ">=",
            "threshold": 90.0,
            "passed": core_coverage >= 90.0,
        },
        "resource_completeness": {
            "value": round((3 - len(missing_sections)) / 3 * 100),
            "operator": "==",
            "threshold": 100,
            "passed": not missing_sections,
        },
    }
    failed_metrics = [key for key, item in quality_metrics.items() if not item["passed"]]

    targets = list(
        dict.fromkeys(
            [
                str(item.get("target"))
                for item in findings
                if item.get("target") in {"lecture", "guide", "exercise"}
            ]
            + missing_sections
        )
    )
    if not targets and (nonpassing_reviews or failed_metrics):
        targets = ["lecture", "guide", "exercise"]

    review_scores = {key: int(val.get("score", 0)) for key, val in reviews.items()}
    quality_score = round(sum(review_scores.values()) / max(len(review_scores), 1))

    all_passed = (
        len(reviews) == 3
        and not missing_sections
        and not findings
        and not nonpassing_reviews
        and not failed_metrics
    )

    if all_passed:
        decision = "publish"
        summary = "讲义、实战指南与练习均通过规则与语义审核门禁，已批准发布"
    elif rework_count < max_rework_rounds:
        decision = "rework"
        summary = (
            f"发现 {len(findings)} 项审核问题（阻断项 {len(blockers)} 项），"
            f"进入第 {rework_count + 1} 轮定向返工（目标：{', '.join(targets)}）"
        )
    else:
        decision = "fail"
        summary = (
            f"已达最大返工次数（{max_rework_rounds} 轮）仍未通过发布门禁"
            f"（遗留问题 {len(findings)} 项，幻觉率 {hallucination_rate}%）"
        )

    return {
        "decision": decision,
        "summary": summary,
        "quality_score": quality_score,
        "rework_count": rework_count,
        "rework_targets": targets if decision in {"rework", "fail"} else [],
        "failed_assertions": findings,
        "required_fixes": list(
            dict.fromkeys(str(item.get("suggestion") or "") for item in findings if item.get("suggestion"))
        )[:8],
        "review_scores": review_scores,
        "quality_metrics": quality_metrics,
        "hallucination_rate": hallucination_rate,
        "release_gate": {
            "review_count": len(reviews),
            "blocker_count": len(blockers),
            "missing_sections": missing_sections,
            "failed_metrics": failed_metrics,
            "all_passed": all_passed,
        },
    }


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

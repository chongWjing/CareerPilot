"""Real retrieval and review evaluation runner writing JSON metrics to evaluation/results/latest.json."""

from __future__ import annotations

import argparse
import asyncio
import json
import math
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from pathlib import Path
from time import perf_counter
from typing import Any

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.agent_runtime import (
    arbitrate_reviews,
    merge_semantic_into_reviews,
    review_draft_rules,
    review_draft_semantic,
)
from app.config import has_embedding_key, has_llm_key, load_settings
from app.database import engine
from app.llm_client import LLMNotConfiguredError, LLMUpstreamError, get_llm_client
from app.models import Chunk, Document, Role
from app.rag_hybrid import search_all_knowledge, search_role_knowledge

_ROLE_NAME_MAP = {
    "AI 产品经理": "ai-product-manager",
    "大模型评测工程师": "llm-evaluation-engineer",
    "AI 应用开发工程师": "ai-application-engineer",
}
_DRAFT_SECTION_RE = re.compile(r"^###\s+(R-\d+)\s+(.+?)\s*$")
_DRAFT_REL_LINE_RE = re.compile(
    r"^\s*-\s*([12])：\[[^\]]+\]\(([^)]+)\)(?:「([^」]+)」)?"
)


def default_eval_dir() -> Path:
    container_path = Path("/evaluation")
    if container_path.is_dir():
        return container_path
    return Path(__file__).resolve().parents[2] / "evaluation"


def _normalize_source_path(raw_path: str) -> str:
    cleaned = raw_path.strip().replace("\\", "/")
    while cleaned.startswith("../"):
        cleaned = cleaned[3:]
    if cleaned.startswith("./"):
        cleaned = cleaned[2:]
    return cleaned


def _resolve_role_id(raw_role: str, session: Session | None = None) -> str:
    value = raw_role.strip()
    if value in _ROLE_NAME_MAP:
        return _ROLE_NAME_MAP[value]
    if session is not None:
        by_name = session.scalar(select(Role.id).where(Role.name == value))
        if by_name:
            return by_name
    return value


def parse_retrieval_draft(markdown_path: Path, session: Session | None = None) -> list[dict[str, Any]]:
    """Parse ``evaluation/retrieval-draft.md`` into structured evaluation cases."""
    lines = markdown_path.read_text(encoding="utf-8").splitlines()
    cases: list[dict[str, Any]] = []
    current: dict[str, Any] | None = None
    in_relevant = False

    for line in lines:
        sec = _DRAFT_SECTION_RE.match(line)
        if sec:
            if current is not None:
                cases.append(current)
            current = {
                "id": sec.group(1),
                "category": sec.group(2).strip(),
                "query": "",
                "role_id": "",
                "relevant": [],
            }
            in_relevant = False
            continue
        if current is None:
            continue
        stripped = line.strip()
        if stripped.startswith("- **查询**："):
            current["query"] = stripped.split("：", 1)[1].strip()
            in_relevant = False
        elif stripped.startswith("- **目标岗位**："):
            current["role_id"] = _resolve_role_id(stripped.split("：", 1)[1].strip(), session=session)
            in_relevant = False
        elif stripped.startswith("- **相关材料与章节**："):
            in_relevant = True
        elif stripped.startswith("- **") and in_relevant:
            in_relevant = False
        elif in_relevant:
            rel_match = _DRAFT_REL_LINE_RE.match(line)
            if rel_match:
                current["relevant"].append(
                    {
                        "grade": int(rel_match.group(1)),
                        "source_path": _normalize_source_path(rel_match.group(2)),
                        "heading": rel_match.group(3).strip() if rel_match.group(3) else None,
                    }
                )

    if current is not None:
        cases.append(current)
    return [case for case in cases if case["query"] and case["role_id"]]


def load_retrieval_eval_set(eval_dir: Path, session: Session | None = None) -> tuple[str, list[dict[str, Any]]]:
    json_path = eval_dir / "retrieval_eval_set.json"
    if json_path.is_file():
        raw = json.loads(json_path.read_text(encoding="utf-8"))
        items = raw if isinstance(raw, list) else (raw.get("items") or raw.get("queries") or raw.get("cases") or [])
        normalized: list[dict[str, Any]] = []
        for idx, item in enumerate(items, start=1):
            role_raw = str(
                item.get("role_id")
                or item.get("target_role_id")
                or item.get("target_role")
                or ""
            )
            rel_raw = item.get("relevant") or item.get("expected") or item.get("targets") or []
            rels = []
            for rel in rel_raw:
                rels.append(
                    {
                        "grade": int(rel.get("grade", rel.get("relevance", 2))),
                        "source_path": _normalize_source_path(str(rel.get("source_path") or "")),
                        "heading": rel.get("heading") or rel.get("section"),
                        "chunk_id": rel.get("chunk_id"),
                    }
                )
            normalized.append(
                {
                    "id": str(item.get("id") or f"Q-{idx:02d}"),
                    "category": str(item.get("category") or item.get("type") or "general"),
                    "query": str(item.get("query") or item.get("q") or "").strip(),
                    "role_id": _resolve_role_id(role_raw, session=session),
                    "relevant": rels,
                }
            )
        return str(json_path), [c for c in normalized if c["query"] and c["role_id"]]

    draft_path = eval_dir / "retrieval-draft.md"
    if draft_path.is_file():
        return str(draft_path), parse_retrieval_draft(draft_path, session=session)
    raise FileNotFoundError(f"Neither retrieval_eval_set.json nor retrieval-draft.md exists under {eval_dir}")


def _match_grade(hit: dict[str, Any], relevant: list[dict[str, Any]]) -> tuple[int, int | None]:
    """Return (best_grade, matched_rel_index) for a retrieved hit."""
    hit_path = _normalize_source_path(str(hit.get("source_path") or ""))
    hit_heading = str(hit.get("heading") or "")
    hit_chunk_id = hit.get("chunk_id")

    best_grade = 0
    best_idx: int | None = None
    for idx, rel in enumerate(relevant):
        if rel.get("chunk_id") is not None:
            grade = int(rel.get("grade", 2))
            if hit_chunk_id == rel["chunk_id"] and grade > best_grade:
                best_grade = grade
                best_idx = idx
            continue
        rel_path = rel.get("source_path") or ""
        if rel_path and hit_path != rel_path:
            continue
        rel_heading = rel.get("heading")
        if not rel_path or (rel_heading and (
            not hit_heading or (rel_heading not in hit_heading and hit_heading not in rel_heading)
        )):
            continue
        grade = int(rel.get("grade", 2))
        if grade > best_grade:
            best_grade = grade
            best_idx = idx
    return best_grade, best_idx


def _compute_query_metrics(results: list[dict[str, Any]], relevant: list[dict[str, Any]], k: int = 5) -> dict[str, Any]:
    top_k = results[:k]
    seen_rel_indices: set[int] = set()
    graded_gains: list[int] = []
    first_grade2_rank: int | None = None
    matched_grade2_indices: set[int] = set()

    for rank, hit in enumerate(top_k, start=1):
        grade, rel_idx = _match_grade(hit, relevant)
        if rel_idx is not None and rel_idx in seen_rel_indices:
            graded_gains.append(0)
            continue
        if rel_idx is not None:
            seen_rel_indices.add(rel_idx)
            if grade == 2:
                matched_grade2_indices.add(rel_idx)
                if first_grade2_rank is None:
                    first_grade2_rank = rank
        graded_gains.append(grade)

    grade2_total = sum(1 for item in relevant if int(item.get("grade", 2)) == 2)
    recall_at_k = (
        len(matched_grade2_indices) / grade2_total
        if grade2_total > 0
        else (1.0 if seen_rel_indices else 0.0)
    )
    hit_at_k = 1.0 if matched_grade2_indices or (grade2_total == 0 and seen_rel_indices) else 0.0
    mrr_at_k = (1.0 / first_grade2_rank) if first_grade2_rank is not None else 0.0

    dcg = sum(((2**g - 1) / math.log2(rank + 1)) for rank, g in enumerate(graded_gains, start=1))
    ideal_grades = sorted((int(item.get("grade", 2)) for item in relevant), reverse=True)[:k]
    idcg = sum(((2**g - 1) / math.log2(rank + 1)) for rank, g in enumerate(ideal_grades, start=1))
    ndcg_at_k = (dcg / idcg) if idcg > 0 else 0.0

    return {
        "recall_at_5": round(recall_at_k, 4),
        "mrr_at_5": round(mrr_at_k, 4),
        "ndcg_at_5": round(ndcg_at_k, 4),
        "hit_at_5": round(hit_at_k, 4),
        "first_grade2_rank": first_grade2_rank,
    }


def _p95(values: list[float]) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    idx = min(len(ordered) - 1, max(0, math.ceil(0.95 * len(ordered)) - 1))
    return round(ordered[idx], 2)


async def evaluate_retrieval(
    session: Session,
    cases: list[dict[str, Any]],
    *,
    embedder: Callable[[str], Awaitable[list[float]]] | None = None,
) -> dict[str, Any]:
    role_counts = {
        role_id: int(count)
        for role_id, count in session.execute(
            select(Document.role_id, func.count(Chunk.id))
            .join(Chunk, Chunk.document_id == Document.id)
            .where(Document.active.is_(True))
            .group_by(Document.role_id)
        ).all()
    }
    vector_count = int(
        session.scalar(
            select(func.count(Chunk.id))
            .join(Document, Document.id == Chunk.document_id)
            .where(
                Document.active.is_(True),
                Chunk.embedding.is_not(None),
                Chunk.embedding_model == load_settings().embedding_model,
            )
        )
        or 0
    )
    can_semantic = vector_count > 0 and (embedder is not None or has_embedding_key())

    evaluable_cases = [c for c in cases if role_counts.get(c["role_id"], 0) > 0]
    skipped_cases = [
        {"id": c["id"], "role_id": c["role_id"], "reason": "role_corpus_not_imported"}
        for c in cases
        if role_counts.get(c["role_id"], 0) == 0
    ]

    modes_output: dict[str, Any] = {}
    for mode in ("lexical", "semantic", "hybrid"):
        if mode in ("semantic", "hybrid") and not can_semantic:
            reason = (
                "no_chunk_embeddings_in_db"
                if vector_count == 0
                else "EMBEDDING_API_KEY not configured"
            )
            modes_output[mode] = {"status": "skipped", "reason": reason}
            continue

        per_query: list[dict[str, Any]] = []
        excluded_queries: list[dict[str, Any]] = []
        latencies: list[float] = []
        leaked_hits = 0
        total_hits = 0

        for case in evaluable_cases:
            t0 = perf_counter()
            bundle = await search_role_knowledge(
                session,
                case["role_id"],
                case["query"],
                limit=5,
                mode=mode,
                embedder=embedder,
            )
            elapsed_ms = round((perf_counter() - t0) * 1000, 2)
            if mode != "lexical" and bundle["semantic_status"] != "completed":
                excluded_queries.append({
                    "id": case["id"],
                    "role_id": case["role_id"],
                    "actual_mode": bundle["mode"],
                    "reason": bundle["semantic_status"],
                })
                continue
            latencies.append(elapsed_ms)
            hits = bundle["results"]
            metrics = _compute_query_metrics(hits, case["relevant"], k=5)

            foreign = sum(1 for h in hits if h.get("role_id") != case["role_id"])
            leaked_hits += foreign
            total_hits += len(hits)

            per_query.append(
                {
                    "id": case["id"],
                    "category": case["category"],
                    "role_id": case["role_id"],
                    "query": case["query"],
                    "actual_mode": bundle["mode"],
                    "active_branches": bundle["active_branches"],
                    "latency_ms": elapsed_ms,
                    "cross_role_hits": foreign,
                    **metrics,
                    "top_hits": [
                        {
                            "chunk_id": h["chunk_id"],
                            "role_id": h.get("role_id"),
                            "source_path": h["source_path"],
                            "heading": h["heading"],
                            "rank": h["rank"],
                            "score": h["score"],
                        }
                        for h in hits
                    ],
                }
            )

        if excluded_queries or not per_query:
            modes_output[mode] = {
                "status": "incomplete" if per_query else "skipped",
                "reason": "incomplete_semantic_coverage" if excluded_queries else "no_evaluable_queries",
                "query_count": len(per_query),
                "expected_query_count": len(evaluable_cases),
                "excluded_queries": excluded_queries,
                "per_query": per_query,
            }
            continue
        n = len(per_query)
        modes_output[mode] = {
            "status": "completed",
            "query_count": len(per_query),
            "recall_at_5": round(sum(q["recall_at_5"] for q in per_query) / n, 4),
            "mrr_at_5": round(sum(q["mrr_at_5"] for q in per_query) / n, 4),
            "ndcg_at_5": round(sum(q["ndcg_at_5"] for q in per_query) / n, 4),
            "hit_at_5": round(sum(q["hit_at_5"] for q in per_query) / n, 4),
            "cross_role_leakage_rate": round(leaked_hits / total_hits, 4) if total_hits else 0.0,
            "avg_latency_ms": round(sum(latencies) / n, 2) if latencies else 0.0,
            "p95_latency_ms": _p95(latencies),
            "per_query": per_query,
        }

    # Cross-role baseline: unfiltered search across all active chunks vs role-filtered search.
    # Both sides use the same queries and lexical ranking to isolate the filter.
    unfiltered_mode = "lexical"
    unfiltered_leaked = 0
    unfiltered_total = 0
    unfiltered_details: list[dict[str, Any]] = []
    for case in evaluable_cases:
        bundle = await search_all_knowledge(
            session,
            case["query"],
            limit=5,
            mode=unfiltered_mode,
            embedder=embedder,
        )
        hits = bundle["results"]
        foreign = sum(1 for h in hits if h.get("role_id") != case["role_id"])
        unfiltered_leaked += foreign
        unfiltered_total += len(hits)
        unfiltered_details.append(
            {
                "id": case["id"],
                "target_role_id": case["role_id"],
                "hit_count": len(hits),
                "foreign_hits": foreign,
            }
        )

    return {
        "corpus_chunks_by_role": role_counts,
        "vectorized_chunks": vector_count,
        "total_eval_queries": len(cases),
        "evaluated_queries": len(evaluable_cases),
        "skipped_queries": skipped_cases,
        "modes": modes_output,
        "cross_role_comparison": {
            "filtered_leakage_rate": modes_output["lexical"].get("cross_role_leakage_rate"),
            "unfiltered_mode": unfiltered_mode,
            "unfiltered_leakage_rate": (
                round(unfiltered_leaked / unfiltered_total, 4) if unfiltered_total else None
            ),
            "unfiltered_per_query": unfiltered_details,
        },
    }


def _expected_publish_flag(case: dict[str, Any]) -> bool | None:
    if "expected_publish" in case:
        return bool(case["expected_publish"])
    if "expected_pass" in case:
        return bool(case["expected_pass"])
    decision = str(
        case.get("expected_verdict")
        or case.get("expected_decision")
        or case.get("label")
        or ""
    ).strip().casefold()
    if decision in {"publish", "pass", "supported", "accept"}:
        return True
    if decision in {"rework", "fail", "reject", "contradicted", "insufficient", "insufficient_evidence", "contradiction"}:
        return False
    return None


def _review_claim_citations_only(
    draft: dict[str, Any],
    indexed_evidence: list[dict[str, Any]],
) -> dict[str, Any]:
    """Rule-only citation verification for claim-grounded review benchmark cases."""
    valid_indexes = {int(item["index"]) for item in indexed_evidence if "index" in item}
    lecture = str(draft.get("lecture_markdown") or "")
    guide = str(draft.get("case_guide_markdown") or "")
    claims = draft.get("claims") or []

    findings: list[dict[str, str]] = []
    used_indexes: set[int] = set()
    for text in (lecture, guide):
        used_indexes.update(int(m) for m in re.findall(r"\[(\d+)\]", text))
    for claim in claims:
        if isinstance(claim, dict):
            for idx in claim.get("citation_indices") or []:
                try:
                    used_indexes.add(int(idx))
                except (TypeError, ValueError):
                    findings.append({"code": "invalid_citation_index", "severity": "blocker", "message": "无效引用格式"})

    invalid = sorted(used_indexes - valid_indexes)
    if not valid_indexes:
        findings.append({"code": "missing_evidence", "severity": "blocker", "message": "缺少检索证据"})
    if invalid:
        findings.append({"code": "invalid_citation_index", "severity": "blocker", "message": f"引用编号不存在：{invalid}"})
    if valid_indexes and not used_indexes:
        findings.append({"code": "citations_not_used", "severity": "high", "message": "正文中未引用任何证据编号"})

    passed = len(findings) == 0
    return {
        "decision": "publish" if passed else "rework",
        "failed_assertions": findings,
        "evidence_review": {
            "reviewer": "事实与来源校验（规则）",
            "status": "pass" if passed else "fail",
            "score": 100 if passed else 0,
            "findings": findings,
        },
    }


async def evaluate_reviews(
    eval_dir: Path,
    *,
    llm_client: Any = None,
) -> dict[str, Any]:
    review_path = eval_dir / "review_eval_set.json"
    if not review_path.is_file():
        return {"status": "skipped", "reason": "evaluation/review_eval_set.json not found"}

    raw = json.loads(review_path.read_text(encoding="utf-8"))
    items = raw if isinstance(raw, list) else (raw.get("items") or raw.get("cases") or [])
    if not items:
        return {"status": "skipped", "reason": "review_eval_set.json contains 0 cases"}

    active_llm = llm_client
    if active_llm is None and has_llm_key():
        active_llm = get_llm_client()

    rule_results: list[dict[str, Any]] = []
    semantic_results: list[dict[str, Any]] = []
    semantic_errors: list[dict[str, Any]] = []

    for idx, case in enumerate(items, start=1):
        case_id = str(case.get("id") or f"REV-{idx:02d}")
        evidence = case.get("evidence") or case.get("chunks") or []
        indexed_evidence = [
            {
                "index": int(item.get("index") or item.get("citation_index") or pos),
                "chunk_id": item.get("chunk_id"),
                "source_path": item.get("source_path") or "",
                "title": item.get("title") or "",
                "heading": item.get("heading") or "",
                "start_line": int(item.get("start_line") or 1),
                "snippet": item.get("snippet") or str(item.get("text") or "")[:240],
                "text": item.get("text") or item.get("snippet") or "",
            }
            for pos, item in enumerate(evidence, start=1)
        ]
        draft = case.get("draft") or {
            "lecture_markdown": case.get("lecture_markdown", ""),
            "case_guide_markdown": case.get("case_guide_markdown", ""),
            "exercise_json": case.get("exercise_json", {"items": []}),
        }
        expected_pass = _expected_publish_flag(case)
        skill_name = str(case.get("skill_name") or "")
        is_claim_benchmark = "claims" in draft and "exercise_json" not in draft

        t0 = perf_counter()
        if is_claim_benchmark:
            claim_rule = _review_claim_citations_only(draft, indexed_evidence)
            rule_reviews = {"evidence_review": claim_rule["evidence_review"]}
            rule_findings = claim_rule["failed_assertions"]
            rule_decision = claim_rule["decision"]
        else:
            rule_reviews = review_draft_rules(draft, indexed_evidence, skill_name=skill_name)
            rule_arbiter = arbitrate_reviews(rule_reviews, draft, rework_count=0, max_rework_rounds=2)
            rule_findings = rule_arbiter["failed_assertions"]
            rule_decision = rule_arbiter["decision"]
        rule_ms = round((perf_counter() - t0) * 1000, 2)
        rule_passed = rule_decision == "publish"
        rule_results.append(
            {
                "id": case_id,
                "expected_publish": expected_pass,
                "predicted_publish": rule_passed,
                "decision": rule_decision,
                "correct": (rule_passed == expected_pass) if expected_pass is not None else None,
                "finding_count": len(rule_findings),
                "latency_ms": rule_ms,
            }
        )

        if active_llm is not None:
            t1 = perf_counter()
            try:
                sem_review = await review_draft_semantic(active_llm, draft, indexed_evidence)
            except (LLMNotConfiguredError, LLMUpstreamError) as error:
                semantic_errors.append({
                    "id": case_id,
                    "reason": type(error).__name__,
                    "latency_ms": round((perf_counter() - t1) * 1000, 2),
                })
                continue
            if is_claim_benchmark:
                sem_findings = list(rule_findings) + list(sem_review.get("findings") or [])
                sem_decision = "publish" if not sem_findings and sem_review["overall_verdict"] == "pass" else "rework"
            else:
                combined = merge_semantic_into_reviews(rule_reviews, sem_review)
                sem_arbiter = arbitrate_reviews(combined, draft, rework_count=0, max_rework_rounds=2)
                sem_findings = sem_arbiter["failed_assertions"]
                sem_decision = sem_arbiter["decision"]
            sem_ms = round((perf_counter() - t1) * 1000, 2)
            sem_passed = sem_decision == "publish"
            semantic_results.append(
                {
                    "id": case_id,
                    "expected_publish": expected_pass,
                    "predicted_publish": sem_passed,
                    "decision": sem_decision,
                    "correct": (sem_passed == expected_pass) if expected_pass is not None else None,
                    "finding_count": len(sem_findings),
                    "latency_ms": sem_ms,
                }
            )

    def _summarize(entries: list[dict[str, Any]]) -> dict[str, Any]:
        labeled = [e for e in entries if e["correct"] is not None]
        correct = sum(1 for e in labeled if e["correct"])
        return {
            "status": "completed",
            "case_count": len(entries),
            "labeled_count": len(labeled),
            "accuracy": round(correct / len(labeled), 4) if labeled else None,
            "avg_latency_ms": round(sum(e["latency_ms"] for e in entries) / max(len(entries), 1), 2),
            "cases": entries,
        }

    if active_llm is None:
        semantic_summary = {"status": "skipped", "reason": "LLM_API_KEY not configured"}
    elif semantic_errors:
        semantic_summary = {
            "status": "incomplete" if semantic_results else "skipped",
            "reason": "incomplete_semantic_review_coverage",
            "case_count": len(semantic_results),
            "expected_case_count": len(items),
            "excluded_cases": semantic_errors,
            "cases": semantic_results,
        }
    else:
        semantic_summary = _summarize(semantic_results)

    return {
        "status": "completed",
        "source": str(review_path),
        "rule_only": _summarize(rule_results),
        "rule_plus_semantic": semantic_summary,
    }


async def run_evaluation(
    session: Session,
    *,
    eval_dir: Path | None = None,
    output_path: Path | None = None,
    embedder: Callable[[str], Awaitable[list[float]]] | None = None,
    llm_client: Any = None,
) -> dict[str, Any]:
    resolved_dir = eval_dir or default_eval_dir()
    source_path, cases = load_retrieval_eval_set(resolved_dir, session=session)
    retrieval_report = await evaluate_retrieval(session, cases, embedder=embedder)
    review_report = await evaluate_reviews(resolved_dir, llm_client=llm_client)

    cfg = load_settings()
    report = {
        "generated_at": datetime.now(UTC).isoformat(),
        "retrieval_source": source_path,
        "embedding_model": cfg.embedding_model,
        "llm_model": cfg.llm_model,
        "retrieval": retrieval_report,
        "review": review_report,
    }

    dest = output_path or (resolved_dir / "results" / "latest.json")
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="python -m app.eval_runner",
        description="Run CareerPilot retrieval and review evaluation suite.",
    )
    parser.add_argument("--eval-dir", type=Path, default=None, help="Directory holding evaluation datasets")
    parser.add_argument("--output", type=Path, default=None, help="Output JSON file path")
    args = parser.parse_args(argv)

    with Session(engine) as session:
        report = asyncio.run(
            run_evaluation(
                session,
                eval_dir=args.eval_dir,
                output_path=args.output,
            )
        )
    lex = report["retrieval"]["modes"]["lexical"]
    print(
        f"Evaluation complete: lexical Recall@5={lex.get('recall_at_5')} "
        f"MRR@5={lex.get('mrr_at_5')} nDCG@5={lex.get('ndcg_at_5')} "
        f"leakage={lex.get('cross_role_leakage_rate')}."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

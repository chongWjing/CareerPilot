"""Local regression coverage for honest retrieval comparisons."""

import asyncio
import json
import sys
from pathlib import Path

from sqlalchemy import create_engine
from sqlalchemy.orm import Session

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app.database import Base
from app.eval_runner import _match_grade, evaluate_retrieval, evaluate_reviews, load_retrieval_eval_set
from app.llm_client import LLMUpstreamError
from app.models import Chunk, Document, Role


def test_incompatible_and_failed_vectors_are_not_scored(monkeypatch):
    monkeypatch.setenv("EMBEDDING_MODEL", "current-model")
    db = create_engine("sqlite://")
    Base.metadata.create_all(db, tables=[Role.__table__, Document.__table__, Chunk.__table__])
    with Session(db) as db_session:
        for role_id, model in (("current", "current-model"), ("old", "old-model")):
            db_session.add(Role(id=role_id, name=role_id))
            document = Document(role_id=role_id, source_path=f"{role_id}.md", title=role_id,
                                content_sha256="0" * 64, active=True)
            db_session.add(document)
            db_session.flush()
            db_session.add(Chunk(document_id=document.id, heading="quality", start_line=1, text="quality",
                                 embedding_model=model, embedding=[1.0, 0.0]))
        db_session.commit()

        cases = [
            {"id": label, "role_id": role_id, "category": "test", "query": query,
             "relevant": [{"source_path": f"{role_id}.md", "grade": 2}]}
            for label, role_id, query in (
                ("success", "current", "quality"), ("failure", "current", "provider error"),
                ("old-vector", "old", "quality"), ("unseeded", "not-imported", "quality"),
            )
        ]

        async def embed(query):
            if query == "provider error":
                raise RuntimeError("offline")
            return [1.0, 0.0]

        report = asyncio.run(evaluate_retrieval(db_session, cases, embedder=embed))

    assert report["vectorized_chunks"] == 1
    assert report["modes"]["lexical"]["query_count"] == 3
    for mode in ("semantic", "hybrid"):
        section = report["modes"][mode]
        assert section["status"] == "incomplete"
        assert section["query_count"] == 1
        assert section["expected_query_count"] == 3
        assert "recall_at_5" not in section
        assert {row["id"]: row["reason"] for row in section["excluded_queries"]} == {
            "failure": "provider_error", "old-vector": "no_compatible_embeddings",
        }
    comparison = report["cross_role_comparison"]
    assert comparison["unfiltered_mode"] == "lexical"
    assert len(comparison["unfiltered_per_query"]) == 3


def test_labels_do_not_match_unrelated_chunks(tmp_path):
    labels = [{"id": "Q", "query": "quality", "role_id": "pm", "relevant": [
        {"source_path": "test.md", "grade": 0},
    ]}]
    (tmp_path / "retrieval_eval_set.json").write_text(json.dumps(labels), encoding="utf-8")
    assert load_retrieval_eval_set(tmp_path)[1][0]["relevant"][0]["grade"] == 0
    hit = {"chunk_id": 11, "source_path": "test.md", "heading": ""}
    assert _match_grade(hit, [{"chunk_id": 10, "source_path": "test.md", "grade": 2}]) == (0, None)
    assert _match_grade(hit, [{"source_path": "test.md", "heading": "Quality", "grade": 2}]) == (0, None)


def test_semantic_claim_benchmark_preserves_baseline_on_provider_error(tmp_path):
    items = [
        {
            "id": case_id,
            "expected_verdict": "pass",
            "draft": {"claims": [{"claim": claim, "citation_indices": [1]}]},
            "evidence": [{"index": 1, "snippet": claim}],
        }
        for case_id, claim in (("ok", "explicit supported claim"), ("error", "second claim"))
    ]
    (tmp_path / "review_eval_set.json").write_text(json.dumps(items), encoding="utf-8")

    class Client:
        async def chat_structured(self, *, messages, temperature):
            prompt = messages[1]["content"]
            assert '"citation_indices": [1]' in prompt
            if '"claim": "second claim"' in prompt:
                raise LLMUpstreamError("provider unavailable")
            assert '"claim": "explicit supported claim"' in prompt
            return {
                "overall_verdict": "pass",
                "claims": [{"claim": "explicit supported claim", "cited_index": 1, "verdict": "supported"}],
            }

    report = asyncio.run(evaluate_reviews(tmp_path, llm_client=Client()))
    assert report["rule_only"]["accuracy"] == 1.0
    assert report["rule_only"]["case_count"] == 2
    semantic = report["rule_plus_semantic"]
    assert semantic["status"] == "incomplete"
    assert "accuracy" not in semantic
    assert semantic["cases"][0]["predicted_publish"] is True
    assert semantic["excluded_cases"][0]["id"] == "error"

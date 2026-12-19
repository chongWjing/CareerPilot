"""Integration and unit tests for the CareerPilot V1.0 AI pipeline against PostgreSQL."""

from __future__ import annotations

import asyncio
import json
import sys
import time
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from uuid import UUID, uuid4

_BACKEND_ROOT = str(Path(__file__).resolve().parents[1])
if _BACKEND_ROOT not in sys.path:
    sys.path.insert(0, _BACKEND_ROOT)

import httpx
import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy import delete, select
from sqlalchemy.orm import Session

from app.agent_runtime import recover_interrupted_runs
from app.database import engine
from app.embed_knowledge import embed_role_chunks
from app.embed_knowledge import main as embed_cli_main
from app.eval_runner import default_eval_dir, load_retrieval_eval_set, parse_retrieval_draft, run_evaluation
from app.eval_runner import main as eval_cli_main
from app.learner_api import router as learner_router
from app.llm_client import (
    EmbeddingNotConfiguredError,
    LLMClient,
    LLMNotConfiguredError,
    embed_query,
    embed_texts,
    get_llm_client,
    grade_practical_case,
)
from app.models import (
    AgentEvent,
    AgentRun,
    Chunk,
    Conversation,
    Document,
    LearningProfile,
    LearningResource,
    Role,
    RoleSkill,
    Skill,
    TrainingPlan,
    TrainingTask,
    User,
)
from app.rag_hybrid import search_role_knowledge
from app.runs_api import (
    get_runtime_llm_client,
    get_runtime_rag_search,
)
from app.runs_api import (
    router as runs_router,
)
from app.tutor_api import (
    get_tutor_llm_client,
    get_tutor_rag_search,
)
from app.tutor_api import (
    router as tutor_router,
)


def _create_test_app() -> FastAPI:
    app = FastAPI(title="CareerPilot AI Test App")
    app.include_router(learner_router)
    app.include_router(runs_router)
    app.include_router(tutor_router)
    return app


def _parse_sse_frames(raw_text: str) -> list[dict[str, Any]]:
    frames: list[dict[str, Any]] = []
    for block in raw_text.replace("\r\n", "\n").split("\n\n"):
        lines = [line for line in block.split("\n") if line.strip()]
        if not lines:
            continue
        frame_id: str | None = None
        event_name = "message"
        data_lines: list[str] = []
        for line in lines:
            if line.startswith(":"):
                continue
            if line.startswith("id:"):
                frame_id = line[3:].strip()
            elif line.startswith("event:"):
                event_name = line[6:].strip()
            elif line.startswith("data:"):
                data_lines.append(line[5:].strip())
        if not data_lines:
            continue
        raw_data = "\n".join(data_lines)
        try:
            parsed_data: Any = json.loads(raw_data)
        except json.JSONDecodeError:
            parsed_data = raw_data
        frames.append({"id": frame_id, "event": event_name, "data": parsed_data})
    return frames


def _poll_run_until_terminal(client: TestClient, headers: dict[str, str], run_id: str) -> dict[str, Any]:
    for _ in range(120):
        resp = client.get(f"/api/v1/runs/{run_id}", headers=headers)
        assert resp.status_code == 200, resp.text
        data = resp.json()
        if data["status"] in {"published", "failed", "interrupted"}:
            return data
        time.sleep(0.05)
    raise AssertionError(f"Run {run_id} did not reach terminal status in time")


def _cleanup_roles(role_ids: list[str], skill_ids: list[str]) -> None:
    with Session(engine) as session, session.begin():
        if role_ids:
            doc_ids = list(session.scalars(select(Document.id).where(Document.role_id.in_(role_ids))))
            if doc_ids:
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.id.in_(doc_ids)))
            session.execute(delete(RoleSkill).where(RoleSkill.role_id.in_(role_ids)))
            session.execute(delete(Role).where(Role.id.in_(role_ids)))
        if skill_ids:
            session.execute(delete(Skill).where(Skill.id.in_(skill_ids)))


def _cleanup_users(emails: list[str]) -> None:
    with Session(engine) as session, session.begin():
        user_ids = list(session.scalars(select(User.id).where(User.email.in_(emails))))
        if user_ids:
            session.execute(delete(Conversation).where(Conversation.user_id.in_(user_ids)))
            session.execute(delete(AgentRun).where(AgentRun.user_id.in_(user_ids)))
            session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(user_ids)))
            session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(user_ids)))
            session.execute(delete(User).where(User.id.in_(user_ids)))


def _seed_role_corpus(role_id: str, role_name: str, skill_id: str, skill_name: str, docs: list[dict[str, Any]]) -> list[int]:
    chunk_ids: list[int] = []
    with Session(engine) as session, session.begin():
        session.add(Role(id=role_id, name=role_name))
        session.add(Skill(id=skill_id, name=skill_name))
        session.flush()
        session.add(
            RoleSkill(
                role_id=role_id,
                skill_id=skill_id,
                weight=1,
                target_mastery=0.8,
                position=1,
            )
        )
        for doc_spec in docs:
            doc = Document(
                role_id=role_id,
                source_path=doc_spec["source_path"],
                title=doc_spec["title"],
                content_sha256=doc_spec["sha256"],
                active=doc_spec.get("active", True),
            )
            session.add(doc)
            session.flush()
            for chunk_spec in doc_spec["chunks"]:
                chunk = Chunk(
                    document_id=doc.id,
                    heading=chunk_spec["heading"],
                    start_line=chunk_spec["start_line"],
                    text=chunk_spec["text"],
                    embedding=chunk_spec.get("embedding"),
                    embedding_model=chunk_spec.get("embedding_model"),
                )
                session.add(chunk)
                session.flush()
                chunk_ids.append(chunk.id)
    return chunk_ids


def _register_user_and_seed_plan(
    client: TestClient,
    email: str,
    role_id: str,
    skill_id: str,
) -> tuple[dict[str, str], UUID, UUID]:
    reg = client.post(
        "/api/v1/auth/register",
        json={"email": email, "password": "StrongPassword123!"},
    )
    assert reg.status_code == 201, reg.text
    token = reg.json()["access_token"]
    headers = {"Authorization": f"Bearer {token}"}
    prof = client.put(
        "/api/v1/me/profile",
        headers=headers,
        json={
            "role_id": role_id,
            "level": "intermediate",
            "goal": "掌握拒答率与质量验收指标",
            "daily_minutes": 30,
            "preferences": "实战案例",
        },
    )
    assert prof.status_code == 200, prof.text

    now = datetime.now(UTC)
    with Session(engine) as session, session.begin():
        user = session.scalar(select(User).where(User.email == email.casefold()))
        assert user is not None
        user_id = user.id
        plan_id = uuid4()
        session.add(
            TrainingPlan(
                id=plan_id,
                user_id=user_id,
                role_id=role_id,
                version=1,
                daily_minutes=30,
                active=True,
                replan_reason="test-init",
                created_at=now,
            )
        )
        session.flush()
        task_id = uuid4()
        session.add(
            TrainingTask(
                id=task_id,
                plan_id=plan_id,
                day=1,
                skill_id=skill_id,
                task_type="practical_case",
                title="知识库助理质量评估与拒答率设计",
                activity="设计拒答正确率与引用有效性指标",
                minutes=30,
                difficulty="medium",
                source_path=None,
                status="pending",
                completed_at=None,
            )
        )
    return headers, user_id, task_id


def _valid_draft_payload(skill_name: str) -> dict[str, Any]:
    return {
        "title": f"{skill_name} · 实战训练资源",
        "lecture_markdown": (
            f"# {skill_name} 核心讲义\n\n"
            "在企业知识库问答系统中，上线前的核心质量指标包括拒答正确率与引用有效性 [1]。"
            "拒答正确率用于衡量系统在知识库无依据时诚实拒答、避免幻觉编造的能力，通常需要在独立标注的无依据样本集上达到门槛要求 [1]。"
            "引用有效性则要求回答中的每一处引用编号都能够定位到真实的来源片段，并支持用户在界面上展开原文核对 [2]。"
            "因此，在产品设计与验收阶段，必须用可复现的评测集驱动版本迭代，而不能仅靠主观感觉评估效果 [1][2]。"
        ),
        "case_guide_markdown": (
            "# 知识库助理质量评估实操指南\n\n"
            "## 环境与前置条件\n"
            "- 准备隔离的测试环境与 100 条标注无依据样本集 [1]。\n\n"
            "## 操作步骤\n"
            "1. 导入岗位知识库材料并确认文档版本号与切片编号有效 [2]。\n"
            "2. 对 100 条无依据问题运行问答评测，统计明确拒答占比作为拒答正确率 [1]。\n"
            "3. 抽检带引用回答，核对引用编号是否对应真实原文且语义一致 [2]。\n\n"
            "## 预期结果\n"
            "- 输出拒答正确率与引用有效性评测报告，定位未达标样本 [1]。\n\n"
            "## 异常处理\n"
            "- 若拒答正确率低于 95%，立即阻塞灰度放量并回退提示词与检索阈值 [1]。\n\n"
            "## 安全边界\n"
            "- 仅在仿真评测集上执行验证，禁止将未脱敏生产日志直接导入外部模型接口 [2]。\n\n"
            "## 验收清单\n"
            "- [ ] 拒答正确率与引用有效性均已记录可复现实验结果 [1][2]\n"
        ),
        "exercise_json": {
            "items": [
                {
                    "id": "ex-1",
                    "type": "mcq",
                    "difficulty": "basic",
                    "question": f"围绕{skill_name}，拒答正确率主要衡量以下哪项能力？",
                    "options": [{"id": "a", "text": "无依据时诚实拒答"}, {"id": "b", "text": "生成字数越多越好"}],
                    "answer": "a",
                    "explanation": "拒答正确率衡量无依据样本上的诚实拒答比例 [1]。",
                    "source_index": 1,
                },
                {
                    "id": "ex-2",
                    "type": "mcq",
                    "difficulty": "medium",
                    "question": "如何核验回答中的引用是否有效？",
                    "options": [{"id": "a", "text": "核对引用编号与原文支持关系"}, {"id": "b", "text": "只看引用数量"}],
                    "answer": "a",
                    "explanation": "引用有效性要求编号对应真实片段并支持正文论断 [2]。",
                    "source_index": 2,
                },
                {
                    "id": "ex-3",
                    "type": "mcq",
                    "difficulty": "challenge",
                    "question": "上线前评测发现引用有效性下降，应采取什么策略？",
                    "options": [{"id": "a", "text": "阻塞放量并修复检索与引用约束"}, {"id": "b", "text": "忽略指标直接全量"}],
                    "answer": "a",
                    "explanation": "未达标应阻塞放量并回退检查 [1][2]。",
                    "source_index": 1,
                },
            ]
        },
    }


def _semantic_pass_payload() -> dict[str, Any]:
    return {
        "claims": [
            {
                "section": "lecture",
                "claim": "拒答正确率衡量系统在无依据样本上诚实拒答的能力",
                "cited_index": 1,
                "verdict": "supported",
                "reason": "与证据 [1] 一致",
                "suggestion": "",
            },
            {
                "section": "guide",
                "claim": "引用有效性要求回答中的引用编号能对应真实来源片段",
                "cited_index": 2,
                "verdict": "supported",
                "reason": "与证据 [2] 一致",
                "suggestion": "",
            },
        ],
        "overall_verdict": "pass",
    }


def test_llm_client_unconfigured_and_http_parsing(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
    monkeypatch.delenv("LLM_API_KEY", raising=False)
    monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)

    with pytest.raises(LLMNotConfiguredError):
        get_llm_client()
    with pytest.raises(EmbeddingNotConfiguredError):
        asyncio.run(embed_texts(["hello"]))

    monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
    monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
    monkeypatch.setenv("LLM_BASE_URL", "https://mock-llm.local/v1")
    monkeypatch.setenv("LLM_MODEL", "deepseek-chat")
    monkeypatch.setenv("EMBEDDING_API_KEY", "test-emb-key")
    monkeypatch.setenv("EMBEDDING_BASE_URL", "https://mock-emb.local/v1")
    monkeypatch.setenv("EMBEDDING_MODEL", "text-embedding-v3")

    chat_calls: list[dict[str, Any]] = []

    def chat_handler(request: httpx.Request) -> httpx.Response:
        assert request.headers["Authorization"] == "Bearer test-llm-key"
        body = json.loads(request.content.decode("utf-8"))
        chat_calls.append(body)
        if body.get("stream"):
            sse = (
                b': keep-alive\n\n'
                b'data: {"choices":[{"index":0,"delta":{"role":"assistant"}}]}\n\n'
                b'data: {"choices":[{"index":0,"delta":{"content":"\xe4\xbd\xa0\xe5\xa5\xbd"}}]}\n\n'
                b'data: {"choices":[{"index":0,"delta":{"content":"\xef\xbc\x8cAI PM"}}]}\n\n'
                b'data: [DONE]\n\n'
            )
            return httpx.Response(
                200,
                headers={"Content-Type": "text/event-stream"},
                content=sse,
            )
        if body.get("response_format") == {"type": "json_object"}:
            # First test fallback when provider rejects response_format; second call succeeds directly for rubric grading
            if len(chat_calls) == 1:
                return httpx.Response(400, json={"error": {"message": "response_format unsupported"}})
            return httpx.Response(
                200,
                json={
                    "choices": [
                        {
                            "message": {
                                "content": json.dumps(
                                    {
                                        "rubric_breakdown": [
                                            {"criterion": "场景定义", "score": 99, "comment": "完整清晰"},
                                            {"criterion": "验收指标", "score": 8, "comment": "包含拒答率"},
                                        ],
                                        "suggestions": ["补充边界示例"],
                                    },
                                    ensure_ascii=False,
                                )
                            }
                        }
                    ]
                },
            )
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "message": {
                            "content": '这是结构化结果：\n```json\n{"status": "ok", "count": 2}\n```'
                        }
                    }
                ]
            },
        )

    client = get_llm_client(transport=httpx.MockTransport(chat_handler))
    structured = asyncio.run(client.chat_structured([{"role": "user", "content": "hi"}]))
    assert structured == {"status": "ok", "count": 2}
    assert len(chat_calls) == 2

    graded = asyncio.run(
        grade_practical_case(
            "设计客服知识库上线方案",
            [
                {"criterion": "场景定义", "max_score": 10, "guidance": "角色与触发条件"},
                {"criterion": "验收指标", "max_score": 10, "guidance": "拒答率与引用"},
            ],
            "学员作答内容",
            client=client,
        )
    )
    assert graded["grading_mode"] == "llm"
    assert graded["max_score"] == 20
    assert graded["total_score"] == 18  # clamped 99 -> 10, plus 8
    assert graded["suggestions"] == ["补充边界示例"]

    async def collect_stream() -> list[str]:
        return [chunk async for chunk in client.chat_stream([{"role": "user", "content": "stream"}])]

    assert asyncio.run(collect_stream()) == ["你好", "，AI PM"]

    emb_batches: list[list[str]] = []

    def emb_handler(request: httpx.Request) -> httpx.Response:
        assert request.headers["Authorization"] == "Bearer test-emb-key"
        body = json.loads(request.content.decode("utf-8"))
        assert body["encoding_format"] == "float"
        inputs = body["input"]
        emb_batches.append(inputs)
        # Return out-of-order indices to confirm index sorting
        rows = [
            {"index": i, "embedding": [float(i + 1), 0.5, 0.25]}
            for i in reversed(range(len(inputs)))
        ]
        return httpx.Response(200, json={"data": rows})

    emb_transport = httpx.MockTransport(emb_handler)
    vectors = asyncio.run(embed_texts(["a", "b", "c"], batch_size=2, transport=emb_transport))
    assert emb_batches == [["a", "b"], ["c"]]
    assert vectors == [[1.0, 0.5, 0.25], [2.0, 0.5, 0.25], [1.0, 0.5, 0.25]]
    qvec = asyncio.run(embed_query("q", transport=emb_transport))
    assert qvec == [1.0, 0.5, 0.25]


@pytest.mark.usefixtures("isolated_test_db")
def test_embed_knowledge_idempotent_and_hybrid_rag_role_isolation(monkeypatch: pytest.MonkeyPatch) -> None:
    suffix = uuid4().hex[:8]
    role_a = f"test-role-a-{suffix}"
    role_b = f"test-role-b-{suffix}"
    skill_a = f"test-skill-a-{suffix}"
    skill_b = f"test-skill-b-{suffix}"

    try:
        chunks_a = _seed_role_corpus(
            role_a,
            "测试岗位A",
            skill_a,
            "质量评估",
            [
                {
                    "source_path": f"knowledge/{role_a}/quality.md",
                    "title": "质量与风险评估",
                    "sha256": f"sha-a1-{suffix}",
                    "active": True,
                    "chunks": [
                        {
                            "heading": "拒答正确率口径",
                            "start_line": 10,
                            "text": "拒答正确率用于检验知识库助理在无依据样本上是否诚实拒答。",
                        },
                        {
                            "heading": "引用有效性验证",
                            "start_line": 28,
                            "text": "引用有效性确保输出编号与知识片段原文形成一一对应。",
                        },
                    ],
                },
                {
                    "source_path": f"knowledge/{role_a}/inactive.md",
                    "title": "已下线旧文档",
                    "sha256": f"sha-a2-{suffix}",
                    "active": False,
                    "chunks": [
                        {
                            "heading": "旧版拒答规则",
                            "start_line": 1,
                            "text": "已停用旧文档不应出现在拒答正确率检索结果中。",
                        }
                    ],
                },
            ],
        )
        _seed_role_corpus(
            role_b,
            "测试岗位B",
            skill_b,
            "回归评测",
            [
                {
                    "source_path": f"knowledge/{role_b}/calibration.md",
                    "title": "判分校准",
                    "sha256": f"sha-b1-{suffix}",
                    "active": True,
                    "chunks": [
                        {
                            "heading": "拒答正确率跨岗对照",
                            "start_line": 5,
                            "text": "其他岗位的拒答正确率材料必须被岗位过滤严格隔离。",
                            "embedding": [1.0, 0.0, 0.0, 0.0],
                            "embedding_model": "text-embedding-v3",
                        }
                    ],
                }
            ],
        )

        # 1. Missing embedding key degrades cleanly to lexical and blocks CLI embedding
        monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
        monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
        assert embed_cli_main([role_a]) == 1
        with Session(engine) as session:
            with pytest.raises(EmbeddingNotConfiguredError):
                asyncio.run(embed_role_chunks(session, role_a))
            lex_res = asyncio.run(search_role_knowledge(session, role_a, "拒答正确率", limit=5, mode="auto"))
        assert lex_res["mode"] == "lexical"
        assert lex_res["active_branches"] == 1
        assert all(hit["role_id"] == role_a for hit in lex_res["results"])
        assert all("inactive.md" not in hit["source_path"] for hit in lex_res["results"])

        # 2. Configure embedding key + MockTransport, verify idempotent persistence & hybrid RRF
        monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
        monkeypatch.setenv("EMBEDDING_API_KEY", "test-emb-key")
        monkeypatch.setenv("EMBEDDING_MODEL", "text-embedding-v3")

        def emb_handler(request: httpx.Request) -> httpx.Response:
            body = json.loads(request.content.decode("utf-8"))
            rows = []
            for idx, text in enumerate(body["input"]):
                if any(term in text for term in ("拒答", "诚实", "拒绝回答")):
                    vec = [1.0, 0.0, 0.0, 0.0]
                else:
                    vec = [0.2, 0.9, 0.0, 0.0]
                rows.append({"index": idx, "embedding": vec})
            return httpx.Response(200, json={"data": rows})

        transport = httpx.MockTransport(emb_handler)
        with Session(engine) as session:
            first = asyncio.run(embed_role_chunks(session, role_a, transport=transport))
            second = asyncio.run(embed_role_chunks(session, role_a, transport=transport))
            assert first["updated_chunks"] == 2
            assert first["skipped_chunks"] == 0
            assert second["updated_chunks"] == 0
            assert second["skipped_chunks"] == 2

            # Inactive chunk in role_a must remain unvectorized
            inactive_chunk = session.get(Chunk, chunks_a[2])
            assert inactive_chunk is not None and inactive_chunk.embedding is None

            hybrid = asyncio.run(
                search_role_knowledge(session, role_a, "拒答正确率", limit=5, mode="hybrid", transport=transport)
            )
            assert hybrid["mode"] == "hybrid"
            assert hybrid["active_branches"] == 2
            assert len(hybrid["results"]) == 2
            assert hybrid["results"][0]["chunk_id"] == chunks_a[0]
            assert all(hit["role_id"] == role_a for hit in hybrid["results"])

            sem_only = asyncio.run(
                search_role_knowledge(session, role_a, "无依据怎么拒绝回答", limit=5, mode="semantic", transport=transport)
            )
            assert sem_only["mode"] == "semantic"
            assert sem_only["active_branches"] == 1
            assert sem_only["results"][0]["chunk_id"] == chunks_a[0]

        # 3. Verify HTTP meta search endpoint on FastAPI app
        with TestClient(_create_test_app()) as client:
            resp = client.get(f"/api/v1/roles/{role_a}/knowledge/search/meta", params={"q": "拒答", "mode": "lexical"})
            assert resp.status_code == 200, resp.text
            payload = resp.json()
            assert payload["mode"] == "lexical"
            assert payload["active_branches"] == 1
            assert all(item["role_id"] == role_a for item in payload["results"])
    finally:
        _cleanup_roles([role_a, role_b], [skill_a, skill_b])


@pytest.mark.usefixtures("isolated_test_db")
def test_agent_run_unconfigured_fails_honestly(monkeypatch: pytest.MonkeyPatch) -> None:
    suffix = uuid4().hex[:8]
    role_id = f"test-role-nocfg-{suffix}"
    skill_id = f"test-skill-nocfg-{suffix}"
    email = f"nocfg-{suffix}@example.com"

    try:
        _seed_role_corpus(
            role_id,
            "未配置密钥测试岗位",
            skill_id,
            "需求拆解",
            [
                {
                    "source_path": f"knowledge/{role_id}/req.md",
                    "title": "需求拆解",
                    "sha256": f"sha-{suffix}",
                    "chunks": [{"heading": "场景句", "start_line": 1, "text": "场景句需写明角色和阻塞。"}],
                }
            ],
        )
        monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
        monkeypatch.delenv("LLM_API_KEY", raising=False)

        with TestClient(_create_test_app()) as client:
            headers, _, task_id = _register_user_and_seed_plan(client, email, role_id, skill_id)
            start_key = str(uuid4())
            r1 = client.post(
                f"/api/v1/tasks/{task_id}/runs",
                headers={**headers, "Idempotency-Key": start_key},
            )
            assert r1.status_code == 202, r1.text
            run_id = r1.json()["run_id"]

            # Same idempotency key + same task returns the same run
            r2 = client.post(
                f"/api/v1/tasks/{task_id}/runs",
                headers={**headers, "Idempotency-Key": start_key},
            )
            assert r2.status_code == 202
            assert r2.json()["run_id"] == run_id

            # Same idempotency key + different task returns 409
            r_conflict = client.post(
                f"/api/v1/tasks/{uuid4()}/runs",
                headers={**headers, "Idempotency-Key": start_key},
            )
            assert r_conflict.status_code == 409

            final = _poll_run_until_terminal(client, headers, run_id)
            assert final["status"] == "failed"
            assert final["error_message"] == "模型密钥未配置，请设置 .env 中的 LLM_API_KEY"
            assert final["resource_id"] is None
            assert any(ev["kind"] == "error" for ev in final["events"])
    finally:
        _cleanup_users([email])
        _cleanup_roles([role_id], [skill_id])


@pytest.mark.usefixtures("isolated_test_db")
def test_agent_run_publish_sse_replay_and_sources() -> None:
    suffix = uuid4().hex[:8]
    role_id = f"test-role-pub-{suffix}"
    skill_id = f"test-skill-pub-{suffix}"
    skill_name = "质量与风险评估"
    email = f"pub-{suffix}@example.com"
    other_email = f"other-{suffix}@example.com"

    try:
        chunk_ids = _seed_role_corpus(
            role_id,
            "AI 产品经理测试",
            skill_id,
            skill_name,
            [
                {
                    "source_path": f"knowledge/{role_id}/quality.md",
                    "title": "质量与风险评估",
                    "sha256": f"sha-pub1-{suffix}",
                    "chunks": [
                        {
                            "heading": "拒答正确率门槛",
                            "start_line": 12,
                            "text": "拒答正确率衡量系统在无依据样本上诚实拒答的比例，上线前建议在标注集上验证。",
                        },
                        {
                            "heading": "引用有效性核验",
                            "start_line": 34,
                            "text": "引用有效性要求回答中的 [n] 引用编号对应真实知识片段并可展开原文核对。",
                        },
                    ],
                }
            ],
        )

        call_index = 0

        def mock_llm_handler(request: httpx.Request) -> httpx.Response:
            nonlocal call_index
            call_index += 1
            body = json.loads(request.content.decode("utf-8"))
            sys_prompt = body["messages"][0]["content"]
            if "语义审核员" in sys_prompt:
                content = json.dumps(_semantic_pass_payload(), ensure_ascii=False)
            else:
                content = json.dumps(_valid_draft_payload(skill_name), ensure_ascii=False)
            return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

        mock_client = LLMClient(
            api_key="test-key",
            base_url="https://mock-llm.local/v1",
            model="deepseek-chat",
            transport=httpx.MockTransport(mock_llm_handler),
        )

        app = _create_test_app()
        app.dependency_overrides[get_runtime_llm_client] = lambda: mock_client

        with TestClient(app) as client:
            headers, _, task_id = _register_user_and_seed_plan(client, email, role_id, skill_id)
            other_headers, _, _ = _register_user_and_seed_plan(client, other_email, role_id, skill_id)

            start_resp = client.post(
                f"/api/v1/tasks/{task_id}/runs",
                headers={**headers, "Idempotency-Key": str(uuid4())},
            )
            assert start_resp.status_code == 202, start_resp.text
            run_id = start_resp.json()["run_id"]

            final = _poll_run_until_terminal(client, headers, run_id)
            assert final["status"] == "published", final
            assert final["rework_count"] == 0
            resource_id = final["resource_id"]
            assert resource_id is not None
            stages = [ev["stage"] for ev in final["events"]]
            assert stages == ["queued", "retrieving", "generating", "reviewing", "reviewing", "arbitrating", "done"]
            kinds = [ev["kind"] for ev in final["events"]]
            assert kinds == ["progress", "progress", "progress", "progress", "review", "decision", "done"]

            # Full SSE replay
            sse_all = client.get(f"/api/v1/runs/{run_id}/events", headers=headers)
            assert sse_all.status_code == 200
            frames_all = _parse_sse_frames(sse_all.text)
            assert [int(f["id"]) for f in frames_all] == [1, 2, 3, 4, 5, 6, 7]
            assert frames_all[-1]["event"] == "done"

            # Cursor replay with Last-Event-ID: 3 -> only seq 4..7
            sse_resume = client.get(
                f"/api/v1/runs/{run_id}/events",
                headers={**headers, "Last-Event-ID": "3"},
            )
            assert sse_resume.status_code == 200
            frames_resume = _parse_sse_frames(sse_resume.text)
            assert [int(f["id"]) for f in frames_resume] == [4, 5, 6, 7]

            # Terminal cursor replay -> 204
            sse_done = client.get(
                f"/api/v1/runs/{run_id}/events",
                headers={**headers, "Last-Event-ID": "7"},
            )
            assert sse_done.status_code == 204

            # Resource & citation verification
            res_resp = client.get(f"/api/v1/resources/{resource_id}", headers=headers)
            assert res_resp.status_code == 200, res_resp.text
            res_data = res_resp.json()
            assert res_data["published"] is True
            assert len(res_data["citations"]) >= 1
            cited_chunk_id = res_data["citations"][0]["chunk_id"]
            assert cited_chunk_id in chunk_ids

            src_resp = client.get(f"/api/v1/sources/{cited_chunk_id}", headers=headers)
            assert src_resp.status_code == 200, src_resp.text
            assert src_resp.json()["source_path"].endswith("quality.md")

            # Cross-user isolation
            assert client.get(f"/api/v1/runs/{run_id}", headers=other_headers).status_code == 404
            assert client.get(f"/api/v1/resources/{resource_id}", headers=other_headers).status_code == 404
    finally:
        _cleanup_users([email, other_email])
        _cleanup_roles([role_id], [skill_id])


@pytest.mark.usefixtures("isolated_test_db")
def test_agent_run_rework_twice_then_fail_without_force_publish() -> None:
    suffix = uuid4().hex[:8]
    role_id = f"test-role-fail-{suffix}"
    skill_id = f"test-skill-fail-{suffix}"
    skill_name = "上线指标"
    email = f"fail-{suffix}@example.com"

    try:
        _seed_role_corpus(
            role_id,
            "AI 产品经理失败测试",
            skill_id,
            skill_name,
            [
                {
                    "source_path": f"knowledge/{role_id}/metrics.md",
                    "title": "上线指标",
                    "sha256": f"sha-fail-{suffix}",
                    "chunks": [
                        {
                            "heading": "灰度回滚",
                            "start_line": 10,
                            "text": "上线指标需要定义灰度扩大与回滚条件。",
                        }
                    ],
                }
            ],
        )

        semantic_calls = 0

        def mock_llm_handler(request: httpx.Request) -> httpx.Response:
            nonlocal semantic_calls
            body = json.loads(request.content.decode("utf-8"))
            sys_prompt = body["messages"][0]["content"]
            if "语义审核员" in sys_prompt:
                semantic_calls += 1
                payload = {
                    "claims": [
                        {
                            "section": "lecture",
                            "claim": "强行编造不存在的 99.99% 阈值",
                            "cited_index": 1,
                            "verdict": "contradicted",
                            "reason": "证据 [1] 未提及该数值",
                            "suggestion": "删除无依据阈值表述",
                        }
                    ],
                    "overall_verdict": "rework",
                }
            else:
                payload = _valid_draft_payload(skill_name)
            return httpx.Response(200, json={"choices": [{"message": {"content": json.dumps(payload, ensure_ascii=False)}}]})

        mock_client = LLMClient(
            api_key="test-key",
            base_url="https://mock-llm.local/v1",
            model="deepseek-chat",
            transport=httpx.MockTransport(mock_llm_handler),
        )

        rag_calls: list[str] = []

        async def wrapped_rag(session: Session, rid: str, query: str, limit: int = 6, mode: str = "auto") -> dict[str, Any]:
            rag_calls.append(f"{rid}:{query}")
            return await search_role_knowledge(session, rid, query, limit=limit, mode=mode)

        app = _create_test_app()
        app.dependency_overrides[get_runtime_llm_client] = lambda: mock_client
        app.dependency_overrides[get_runtime_rag_search] = lambda: wrapped_rag

        with TestClient(app) as client:
            headers, user_id, task_id = _register_user_and_seed_plan(client, email, role_id, skill_id)
            start_resp = client.post(
                f"/api/v1/tasks/{task_id}/runs",
                headers={**headers, "Idempotency-Key": str(uuid4())},
            )
            assert start_resp.status_code == 202
            run_id = start_resp.json()["run_id"]

            final = _poll_run_until_terminal(client, headers, run_id)
            assert len(rag_calls) >= 1
            assert final["status"] == "failed"
            assert final["rework_count"] == 2
            assert semantic_calls == 3  # initial round + 2 rework rounds
            assert final["resource_id"] is None

            decisions = [ev["data"]["decision"] for ev in final["events"] if ev["kind"] == "decision"]
            assert decisions == ["rework", "rework", "fail"]
            assert final["events"][-1]["kind"] == "error"

            # Persisted resource exists as unpublished (published=False) and is blocked from learner access
            with Session(engine) as session:
                res = session.scalar(select(LearningResource).where(LearningResource.run_id == UUID(run_id)))
                assert res is not None
                assert res.published is False
                unpublished_id = str(res.id)
            blocked = client.get(f"/api/v1/resources/{unpublished_id}", headers=headers)
            assert blocked.status_code == 409
    finally:
        _cleanup_users([email])
        _cleanup_roles([role_id], [skill_id])


@pytest.mark.usefixtures("isolated_test_db")
def test_startup_recovers_interrupted_runs() -> None:
    suffix = uuid4().hex[:8]
    role_id = f"test-role-rec-{suffix}"
    skill_id = f"test-skill-rec-{suffix}"
    email = f"rec-{suffix}@example.com"

    try:
        _seed_role_corpus(
            role_id,
            "恢复测试岗位",
            skill_id,
            "恢复测试技能",
            [
                {
                    "source_path": f"knowledge/{role_id}/doc.md",
                    "title": "恢复文档",
                    "sha256": f"sha-rec-{suffix}",
                    "chunks": [{"heading": "H1", "start_line": 1, "text": "内容片段"}],
                }
            ],
        )

        with TestClient(_create_test_app()) as pre_client:
            headers, user_id, task_id = _register_user_and_seed_plan(pre_client, email, role_id, skill_id)

        now = datetime.now(UTC)
        stale_queued_id = uuid4()
        stale_running_id = uuid4()
        with Session(engine) as session, session.begin():
            for stale_id, stale_status in ((stale_queued_id, "queued"), (stale_running_id, "running")):
                session.add(
                    AgentRun(
                        id=stale_id,
                        user_id=user_id,
                        role_id=role_id,
                        task_id=task_id,
                        start_key=uuid4(),
                        status=stale_status,
                        stage=stale_status,
                        rework_count=0,
                        created_at=now,
                        updated_at=now,
                    )
                )
                session.flush()
                session.add(
                    AgentEvent(
                        run_id=stale_id,
                        seq=1,
                        kind="progress",
                        stage=stale_status,
                        data={"run_id": str(stale_id), "seq": 1, "status": stale_status, "stage": stale_status, "rework_count": 0},
                        created_at=now,
                    )
                )

        # App startup lifespan invokes recover_interrupted_runs()
        with TestClient(_create_test_app()) as client:
            for stale_id in (stale_queued_id, stale_running_id):
                resp = client.get(f"/api/v1/runs/{stale_id}", headers=headers)
                assert resp.status_code == 200
                data = resp.json()
                assert data["status"] == "interrupted"
                assert data["stage"] == "interrupted"
                assert [ev["seq"] for ev in data["events"]] == [1, 2]
                assert data["events"][-1]["kind"] == "error"

            # Idempotent second call recovers 0
            assert recover_interrupted_runs() == 0

            # Retry linking to interrupted run succeeds
            retry_resp = client.post(
                f"/api/v1/tasks/{task_id}/runs",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"retry_of_run_id": str(stale_running_id)},
            )
            assert retry_resp.status_code == 202
            retry_id = retry_resp.json()["run_id"]
            _poll_run_until_terminal(client, headers, retry_id)
            retry_detail = client.get(f"/api/v1/runs/{retry_id}", headers=headers).json()
            assert retry_detail["retry_of_run_id"] == str(stale_running_id)
    finally:
        _cleanup_users([email])
        _cleanup_roles([role_id], [skill_id])


@pytest.mark.usefixtures("isolated_test_db")
def test_tutor_sse_rag_citations_honest_refusal_and_409_idempotency(monkeypatch: pytest.MonkeyPatch) -> None:
    suffix = uuid4().hex[:8]
    role_with_docs = f"test-role-tut1-{suffix}"
    role_empty = f"test-role-tut2-{suffix}"
    skill_id = f"test-skill-tut-{suffix}"
    skill_empty = f"test-skill-tut-empty-{suffix}"
    email = f"tutor-{suffix}@example.com"

    try:
        _seed_role_corpus(
            role_with_docs,
            "助教有资料岗位",
            skill_id,
            "上线指标",
            [
                {
                    "source_path": f"knowledge/{role_with_docs}/launch.md",
                    "title": "上线指标",
                    "sha256": f"sha-tut-{suffix}",
                    "chunks": [
                        {
                            "heading": "灰度回滚条件",
                            "start_line": 15,
                            "text": "灰度发布应设定拒答正确率或错误率触发回滚的明确阈值。",
                        }
                    ],
                }
            ],
        )
        _seed_role_corpus(role_empty, "助教空知识库岗位", skill_empty, "空白技能", [])

        captured_prompts: list[str] = []

        def tutor_llm_handler(request: httpx.Request) -> httpx.Response:
            body = json.loads(request.content.decode("utf-8"))
            sys_content = body["messages"][0]["content"]
            captured_prompts.append(sys_content)
            if "未检索到与该问题相关的材料片段" in sys_content:
                reply = "当前岗位知识库中暂未检索到足够依据回答该问题。"
            else:
                reply = "灰度回滚需提前约定错误率阈值 [1]。"
            sse = (
                f'data: {json.dumps({"choices": [{"delta": {"content": reply[:8]}}]}, ensure_ascii=False)}\n\n'
                f'data: {json.dumps({"choices": [{"delta": {"content": reply[8:]}}]}, ensure_ascii=False)}\n\n'
                "data: [DONE]\n\n"
            ).encode("utf-8")
            return httpx.Response(200, headers={"Content-Type": "text/event-stream"}, content=sse)

        mock_client = LLMClient(
            api_key="test-key",
            base_url="https://mock-llm.local/v1",
            model="deepseek-chat",
            transport=httpx.MockTransport(tutor_llm_handler),
        )

        tutor_rag_calls: list[str] = []

        async def wrapped_tutor_rag(session: Session, rid: str, query: str, limit: int = 5, mode: str = "auto") -> dict[str, Any]:
            tutor_rag_calls.append(f"{rid}:{query}")
            return await search_role_knowledge(session, rid, query, limit=limit, mode=mode)

        app = _create_test_app()
        app.dependency_overrides[get_tutor_llm_client] = lambda: mock_client
        app.dependency_overrides[get_tutor_rag_search] = lambda: wrapped_tutor_rag

        with TestClient(app) as client:
            headers, _, _ = _register_user_and_seed_plan(client, email, role_with_docs, skill_id)

            conv_resp = client.post("/api/v1/conversations", headers=headers, json={"role_id": role_with_docs})
            assert conv_resp.status_code == 201, conv_resp.text
            conv_id = conv_resp.json()["id"]

            list_resp = client.get("/api/v1/conversations", headers=headers)
            assert list_resp.status_code == 200
            assert any(item["id"] == conv_id for item in list_resp.json()["items"])

            cmsg_id = str(uuid4())
            sse_resp = client.post(
                f"/api/v1/conversations/{conv_id}/messages",
                headers=headers,
                json={"client_message_id": cmsg_id, "content": "灰度回滚条件怎么定？"},
            )
            assert sse_resp.status_code == 200
            frames = _parse_sse_frames(sse_resp.text)
            assert [f["event"] for f in frames] == ["meta", "delta", "delta", "done"]
            meta = frames[0]["data"]
            assert meta["retrieval_mode"] == "lexical"
            assert len(meta["citations"]) >= 1
            assistant_msg_id = meta["message_id"]
            assert "检索证据约束" in captured_prompts[-1]
            assert "灰度发布应设定拒答正确率" in captured_prompts[-1]
            assert len(tutor_rag_calls) == 1

            # Duplicate client_message_id returns 409 with existing assistant message_id
            dup_resp = client.post(
                f"/api/v1/conversations/{conv_id}/messages",
                headers=headers,
                json={"client_message_id": cmsg_id, "content": "灰度回滚条件怎么定？"},
            )
            assert dup_resp.status_code == 409
            assert dup_resp.json()["message_id"] == assistant_msg_id

            # History reconciliation matches persisted messages
            hist = client.get(f"/api/v1/conversations/{conv_id}/messages", headers=headers).json()["items"]
            assert len(hist) == 2
            assert hist[0]["role"] == "user"
            assert hist[1]["role"] == "assistant"
            assert hist[1]["id"] == assistant_msg_id
            assert hist[1]["status"] == "completed"
            assert len(hist[1]["citations"]) >= 1

            # Empty knowledge role enforces honest refusal
            empty_conv = client.post("/api/v1/conversations", headers=headers, json={"role_id": role_empty}).json()["id"]
            empty_sse = client.post(
                f"/api/v1/conversations/{empty_conv}/messages",
                headers=headers,
                json={"client_message_id": str(uuid4()), "content": "量子计算如何优化？"},
            )
            assert empty_sse.status_code == 200
            empty_frames = _parse_sse_frames(empty_sse.text)
            assert empty_frames[0]["data"]["citations"] == []
            assert "未检索到足够依据" in "".join(
                f["data"]["text"] for f in empty_frames if f["event"] == "delta"
            )

        # Unconfigured LLM yields error SSE frame and persists failed status
        monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
        monkeypatch.delenv("LLM_API_KEY", raising=False)
        app_no_key = _create_test_app()
        with TestClient(app_no_key) as client_no_key:
            cmsg_fail = str(uuid4())
            fail_sse = client_no_key.post(
                f"/api/v1/conversations/{conv_id}/messages",
                headers=headers,
                json={"client_message_id": cmsg_fail, "content": "再次提问"},
            )
            assert fail_sse.status_code == 200
            fail_frames = _parse_sse_frames(fail_sse.text)
            assert [f["event"] for f in fail_frames] == ["meta", "error"]
            assert fail_frames[1]["data"]["code"] == "llm_not_configured"
            hist_after = client_no_key.get(f"/api/v1/conversations/{conv_id}/messages", headers=headers).json()["items"]
            failed_assistant = [m for m in hist_after if m["client_message_id"] == cmsg_fail and m["role"] == "assistant"][0]
            assert failed_assistant["status"] == "failed"
    finally:
        _cleanup_users([email])
        _cleanup_roles([role_with_docs, role_empty], [skill_id, skill_empty])


def test_eval_runner_metrics_leakage_and_review_comparison(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    official_corpus: dict[str, Any],  # noqa: ARG001
) -> None:
    monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
    monkeypatch.setenv("EMBEDDING_MODEL", "text-embedding-v3")
    suffix = uuid4().hex[:8]
    role_pm = f"test-eval-pm-{suffix}"
    role_ev = f"test-eval-ev-{suffix}"
    skill_pm = f"test-eval-sp-{suffix}"
    skill_ev = f"test-eval-se-{suffix}"

    try:
        _seed_role_corpus(
            role_pm,
            "AI产品评估",
            skill_pm,
            "拒答率",
            [
                {
                    "source_path": f"knowledge/{role_pm}/metrics.md",
                    "title": "上线指标",
                    "sha256": f"sha-epm-{suffix}",
                    "chunks": [
                        {
                            "heading": "拒答正确率门槛",
                            "start_line": 10,
                            "text": "知识库助理在无依据问题上的拒答正确率需要达到 95%。",
                            "embedding": [1.0, 0.0, 0.0],
                            "embedding_model": "text-embedding-v3",
                        }
                    ],
                }
            ],
        )
        _seed_role_corpus(
            role_ev,
            "大模型评测评估",
            skill_ev,
            "位置偏误",
            [
                {
                    "source_path": f"knowledge/{role_ev}/calibration.md",
                    "title": "判分校准",
                    "sha256": f"sha-eev-{suffix}",
                    "chunks": [
                        {
                            "heading": "位置偏误检验",
                            "start_line": 8,
                            "text": "验证模型评审者时通过交换顺序复评缓解位置偏误，拒答正确率不适用此处。",
                            "embedding": [0.0, 1.0, 0.0],
                            "embedding_model": "text-embedding-v3",
                        }
                    ],
                }
            ],
        )

        # Verify both JSON dataset loading and Markdown draft parser against repo evaluation dir
        repo_eval_dir = default_eval_dir()
        if repo_eval_dir.is_dir():
            source, eval_cases = load_retrieval_eval_set(repo_eval_dir)
            assert source.endswith(("retrieval_eval_set.json", "retrieval-draft.md"))
            assert len(eval_cases) >= 6
            draft_md = repo_eval_dir / "retrieval-draft.md"
            if draft_md.is_file():
                assert len(parse_retrieval_draft(draft_md)) >= 6

        eval_dir = tmp_path / "evaluation"
        eval_dir.mkdir()
        (eval_dir / "retrieval_eval_set.json").write_text(
            json.dumps(
                {
                    "items": [
                        {
                            "id": "E-01",
                            "category": "direct",
                            "role_id": role_pm,
                            "query": "什么是拒答正确率",
                            "relevant": [
                                {"source_path": f"knowledge/{role_pm}/metrics.md", "heading": "拒答正确率门槛", "grade": 2}
                            ],
                        },
                        {
                            "id": "E-02",
                            "category": "cross",
                            "role_id": role_ev,
                            "query": "位置偏误怎么交换顺序复评",
                            "relevant": [
                                {"source_path": f"knowledge/{role_ev}/calibration.md", "heading": "位置偏误检验", "grade": 2}
                            ],
                        },
                    ]
                },
                ensure_ascii=False,
            ),
            encoding="utf-8",
        )
        good_draft = _valid_draft_payload("拒答率")
        bad_semantic_draft = _valid_draft_payload("拒答率")
        (eval_dir / "review_eval_set.json").write_text(
            json.dumps(
                {
                    "items": [
                        {
                            "id": "REV-GOOD",
                            "expected_decision": "publish",
                            "skill_name": "拒答率",
                            "evidence": [
                                {
                                    "index": 1,
                                    "chunk_id": 1,
                                    "source_path": f"knowledge/{role_pm}/metrics.md",
                                    "title": "上线指标",
                                    "heading": "拒答正确率门槛",
                                    "start_line": 10,
                                    "text": "拒答正确率衡量无依据样本拒答比例。",
                                },
                                {
                                    "index": 2,
                                    "chunk_id": 2,
                                    "source_path": f"knowledge/{role_pm}/metrics.md",
                                    "title": "上线指标",
                                    "heading": "引用有效性",
                                    "start_line": 20,
                                    "text": "引用有效性要求编号对应原文。",
                                },
                            ],
                            "draft": good_draft,
                        },
                        {
                            "id": "REV-BAD-SEMANTIC",
                            "expected_decision": "rework",
                            "skill_name": "拒答率",
                            "evidence": [
                                {
                                    "index": 1,
                                    "chunk_id": 1,
                                    "source_path": f"knowledge/{role_pm}/metrics.md",
                                    "title": "上线指标",
                                    "heading": "拒答正确率门槛",
                                    "start_line": 10,
                                    "text": "拒答正确率衡量无依据样本拒答比例。",
                                },
                                {
                                    "index": 2,
                                    "chunk_id": 2,
                                    "source_path": f"knowledge/{role_pm}/metrics.md",
                                    "title": "上线指标",
                                    "heading": "引用有效性",
                                    "start_line": 20,
                                    "text": "引用有效性要求编号对应原文。",
                                },
                            ],
                            "draft": {
                                **bad_semantic_draft,
                                "lecture_markdown": bad_semantic_draft["lecture_markdown"] + "\n\n错误断言：拒答正确率允许随意编造。",
                            },
                        },
                    ]
                },
                ensure_ascii=False,
            ),
            encoding="utf-8",
        )

        async def mock_embedder(q: str) -> list[float]:
            return [1.0, 0.0, 0.0] if "拒答" in q else [0.0, 1.0, 0.0]

        def mock_reviewer_handler(request: httpx.Request) -> httpx.Response:
            body = json.loads(request.content.decode("utf-8"))
            user_prompt = body["messages"][1]["content"]
            if "错误断言" in user_prompt:
                payload = {
                    "claims": [
                        {
                            "section": "lecture",
                            "claim": "拒答正确率允许随意编造",
                            "cited_index": 1,
                            "verdict": "contradicted",
                            "reason": "与证据 [1] 相矛盾",
                            "suggestion": "删去矛盾表述",
                        }
                    ],
                    "overall_verdict": "rework",
                }
            else:
                payload = _semantic_pass_payload()
            return httpx.Response(200, json={"choices": [{"message": {"content": json.dumps(payload, ensure_ascii=False)}}]})

        mock_llm = LLMClient(
            api_key="test-key",
            base_url="https://mock-llm.local/v1",
            model="deepseek-chat",
            transport=httpx.MockTransport(mock_reviewer_handler),
        )
        out_path = tmp_path / "latest.json"

        with Session(engine) as session:
            report = asyncio.run(
                run_evaluation(
                    session,
                    eval_dir=eval_dir,
                    output_path=out_path,
                    embedder=mock_embedder,
                    llm_client=mock_llm,
                )
            )

        assert out_path.is_file()
        assert report["retrieval"]["modes"]["lexical"]["recall_at_5"] == 1.0
        assert report["retrieval"]["modes"]["semantic"]["recall_at_5"] == 1.0
        assert report["retrieval"]["modes"]["hybrid"]["recall_at_5"] == 1.0
        assert report["retrieval"]["modes"]["hybrid"]["mrr_at_5"] == 1.0
        assert report["retrieval"]["modes"]["hybrid"]["ndcg_at_5"] == 1.0
        assert report["retrieval"]["cross_role_comparison"]["filtered_leakage_rate"] == 0.0
        assert report["retrieval"]["cross_role_comparison"]["unfiltered_leakage_rate"] > 0.0
        # Rule-only passes both (surface format OK), rule+semantic catches semantic contradiction!
        assert report["review"]["rule_only"]["accuracy"] == 0.5
        assert report["review"]["rule_plus_semantic"]["accuracy"] == 1.0

        # Also test CLI entrypoint against repository retrieval eval set writing to tmp_path offline
        cli_out = tmp_path / "cli_latest.json"
        if repo_eval_dir.is_dir():
            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
            monkeypatch.delenv("LLM_API_KEY", raising=False)
            monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
            assert eval_cli_main(["--eval-dir", str(repo_eval_dir), "--output", str(cli_out)]) == 0
            cli_report = json.loads(cli_out.read_text(encoding="utf-8"))
            assert cli_report["retrieval"]["modes"]["lexical"]["status"] == "completed"
            assert cli_report["retrieval"]["evaluated_queries"] >= 20
            for expected_role in (
                "ai-product-manager",
                "llm-evaluation-engineer",
                "ai-application-engineer",
            ):
                assert cli_report["retrieval"]["corpus_chunks_by_role"].get(expected_role, 0) > 0
    finally:
        _cleanup_roles([role_pm, role_ev], [skill_pm, skill_ev])

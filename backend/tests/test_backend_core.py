"""Integration and unit tests for CareerPilot V1.0 core backend APIs."""

import json
import os
import subprocess
import sys
import types
from datetime import UTC, datetime
from hashlib import sha256
from pathlib import Path
from uuid import UUID, uuid4

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from fastapi import FastAPI
from fastapi.testclient import TestClient
import pytest
from sqlalchemy import delete, select
from sqlalchemy.orm import Session

from app import admin_api, learner_api, plan_api, runs_api
from app.admin_api import router as admin_router
from app.config import load_settings
from app.database import engine
from app.diagnostic_api import router as diagnostic_router
from app.learner_api import router as learner_router
from app.models import (
    AgentEvent,
    AgentRun,
    Chunk,
    DiagnosticAttempt,
    Document,
    ImportBatch,
    LearningResource,
    MistakeEntry,
    Question,
    ResourceCitation,
    TrainingPlan,
    TrainingTask,
    User,
)
from app.plan_api import router as plan_router
from app.question_seed import ensure_bootstrap_admin, seed_questions
from app.quiz_api import router as quiz_router
from app.seed_roles import seed_roles_with_session

pytestmark = pytest.mark.usefixtures("official_corpus")


def _build_test_app() -> FastAPI:
    app = FastAPI(title="CareerPilot Core Test")
    app.include_router(learner_router)
    app.include_router(diagnostic_router)
    app.include_router(plan_router)
    app.include_router(quiz_router)
    app.include_router(admin_router)
    return app


def _minimal_pdf_bytes(text: str = "CareerPilot Evaluation Guide") -> bytes:
    """Build a valid single-page PDF containing extractable literal text."""
    escaped = text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
    stream = f"BT\n/F1 12 Tf\n72 720 Td\n({escaped}) Tj\nET\n".encode("latin-1")
    objects = [
        b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
        b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
        (
            b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
            b"/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n"
        ),
        b"4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n",
        (
            f"5 0 obj\n<< /Length {len(stream)} >>\nstream\n".encode("latin-1")
            + stream
            + b"endstream\nendobj\n"
        ),
    ]
    out = bytearray(b"%PDF-1.4\n")
    offsets = [0]
    for obj in objects:
        offsets.append(len(out))
        out.extend(obj)
    xref_start = len(out)
    out.extend(f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n".encode("latin-1"))
    for offset in offsets[1:]:
        out.extend(f"{offset:010d} 00000 n \n".encode("latin-1"))
    out.extend(
        (
            f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\n"
            f"startxref\n{xref_start}\n%%EOF\n"
        ).encode("latin-1")
    )
    return bytes(out)


def test_question_seed_and_bootstrap_admin_idempotent(tmp_path: Path, monkeypatch) -> None:
    monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
    created_question_ids: list[str] = []
    created_admin_id: UUID | None = None

    with Session(engine) as session:
        preexisting_admin = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
        preexisting_qids = set(session.scalars(select(Question.id)))

        try:
            role_count = seed_roles_with_session(session, only_missing=True)
            assert role_count >= 1

            # 1) Fallback / default seeding is idempotent
            count1 = seed_questions(session, only_missing=True)
            count2 = seed_questions(session, only_missing=True)
            assert count1 >= 8
            assert count2 == count1

            # 2) Explicit question_bank.json with MCQ + practical_case
            custom_bank = tmp_path / "question_bank.json"
            custom_q_id = f"test-seed-case-{uuid4().hex[:8]}"
            created_question_ids.append(custom_q_id)
            custom_bank.write_text(
                json.dumps(
                    [
                        {
                            "id": custom_q_id,
                            "role_id": "ai-product-manager",
                            "skill_id": "ai-pm-feature-design",
                            "question_type": "practical_case",
                            "difficulty": "challenge",
                            "prompt": "为企业文档助理设计知识冲突处理与人工接管机制。",
                            "rubric": [
                                {"criterion": "冲突识别", "max_score": 10, "guidance": "说明如何展示来源冲突"},
                                {"criterion": "接管兜底", "max_score": 10, "guidance": "说明转人工与确认流程"},
                            ],
                            "explanation": "需展示冲突依据并引导人工核验。",
                            "source_path": "knowledge/ai-product-manager/ai-feature-design.md",
                            "review_status": "approved",
                        }
                    ],
                    ensure_ascii=False,
                ),
                encoding="utf-8",
            )
            assert seed_questions(session, seed_path=custom_bank) == 1
            assert seed_questions(session, seed_path=custom_bank) == 1

            seeded = session.get(Question, custom_q_id)
            assert seeded is not None
            assert seeded.question_type == "practical_case"
            assert seeded.review_status == "approved"

            admin_user = ensure_bootstrap_admin(session)
            assert admin_user.account_role == "admin"
            if preexisting_admin is None:
                created_admin_id = admin_user.id

            session.commit()
        finally:
            post_qids = set(session.scalars(select(Question.id))) - preexisting_qids
            cleanup_qids = list(set(created_question_ids) | post_qids)
            if cleanup_qids:
                session.execute(delete(Question).where(Question.id.in_(cleanup_qids)))
            if created_admin_id is not None:
                session.execute(delete(User).where(User.id == created_admin_id))
            session.commit()


def test_full_learner_and_admin_lifecycle(tmp_path: Path, monkeypatch) -> None:
    monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
    monkeypatch.delenv("LLM_API_KEY", raising=False)
    monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0

    app = _build_test_app()
    created_user_ids: list[UUID] = []
    created_question_ids: list[str] = []
    created_doc_ids: list[int] = []
    created_batch_ids: list[UUID] = []
    preexisting_admin_id: UUID | None = None

    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        preexisting_qids = set(session.scalars(select(Question.id)))
        seed_questions(session, only_missing=True)
        newly_seeded_qids = set(session.scalars(select(Question.id))) - preexisting_qids
        created_question_ids.extend(newly_seeded_qids)
        preexisting_admin_id = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
        session.commit()

    try:
        with TestClient(app) as client:
            # 1. Register learner and save profile
            learner_email = f"learner-{uuid4().hex[:8]}@example.com"
            reg_resp = client.post(
                "/api/v1/auth/register",
                json={"email": learner_email, "password": "LearnerPassword123!"},
            )
            assert reg_resp.status_code == 201, reg_resp.text
            learner_token = reg_resp.json()["access_token"]
            learner_headers = {"Authorization": f"Bearer {learner_token}"}

            with Session(engine) as session:
                learner_user = session.scalar(select(User).where(User.email == learner_email))
                assert learner_user is not None
                created_user_ids.append(learner_user.id)

            prof_resp = client.put(
                "/api/v1/me/profile",
                headers=learner_headers,
                json={
                    "role_id": "ai-product-manager",
                    "level": "intermediate",
                    "goal": "掌握 AI 产品经理核心设计与评测流程",
                    "daily_minutes": 30,
                    "preferences": "案例驱动",
                },
            )
            assert prof_resp.status_code == 200, prof_resp.text

            # Initial plan and mastery are empty
            assert client.get("/api/v1/plans/current", headers=learner_headers).json() == {"plan": None}
            assert client.get("/api/v1/me/mastery", headers=learner_headers).json() == {
                "role_id": "ai-product-manager",
                "items": [],
            }

            # 2. Create diagnostic attempt & check idempotency
            diag_start_key = str(uuid4())
            diag_resp = client.post(
                "/api/v1/attempts",
                headers={**learner_headers, "Idempotency-Key": diag_start_key},
                json={"kind": "diagnostic"},
            )
            assert diag_resp.status_code == 201, diag_resp.text
            diag_data = diag_resp.json()
            diag_id = diag_data["id"]
            assert diag_data["kind"] == "diagnostic"
            assert diag_data["status"] == "in_progress"
            assert len(diag_data["questions"]) == 8
            assert "correct_option_id" not in diag_data["questions"][0]

            # Same idempotency key returns identical attempt; mismatched kind returns 409
            diag_retry = client.post(
                "/api/v1/attempts",
                headers={**learner_headers, "Idempotency-Key": diag_start_key},
                json={"kind": "diagnostic"},
            )
            assert diag_retry.status_code == 201
            assert diag_retry.json()["id"] == diag_id

            conflict_start = client.post(
                "/api/v1/attempts",
                headers={**learner_headers, "Idempotency-Key": diag_start_key},
                json={"kind": "quiz"},
            )
            assert conflict_start.status_code == 409

            get_diag = client.get(f"/api/v1/attempts/{diag_id}", headers=learner_headers)
            assert get_diag.status_code == 200
            assert get_diag.json()["status"] == "in_progress"

            # 3. Submit diagnostic with known mix of scores across the 4 skills:
            #    requirements-discovery: 0/2 (0.0), feature-design: 1/2 (0.5),
            #    quality-and-risk: 1/2 (0.5), launch-metrics: 2/2 (1.0)
            diag_answers = {
                "ai-pm-pilot-01": "b",  # wrong (correct: d)
                "ai-pm-pilot-02": "b",  # wrong (correct: a)
                "ai-pm-pilot-03": "c",  # right
                "ai-pm-pilot-04": "a",  # wrong (correct: b)
                "ai-pm-pilot-05": "d",  # right
                "ai-pm-pilot-06": "b",  # wrong (correct: a)
                "ai-pm-pilot-07": "c",  # right
                "ai-pm-pilot-08": "b",  # right
            }
            diag_submit_key = str(uuid4())
            sub_resp = client.post(
                f"/api/v1/attempts/{diag_id}/submit",
                headers={**learner_headers, "Idempotency-Key": diag_submit_key},
                json={"answers": diag_answers},
            )
            assert sub_resp.status_code == 200, sub_resp.text
            sub_data = sub_resp.json()
            assert sub_data["status"] == "completed"
            assert sub_data["result"]["correct"] == 4
            assert sub_data["result"]["total"] == 8

            # Same submit idempotency key + same answers returns same result; different key/answers -> 409
            sub_retry = client.post(
                f"/api/v1/attempts/{diag_id}/submit",
                headers={**learner_headers, "Idempotency-Key": diag_submit_key},
                json={"answers": diag_answers},
            )
            assert sub_retry.status_code == 200
            assert sub_retry.json()["result"]["correct"] == 4

            assert client.post(
                f"/api/v1/attempts/{diag_id}/submit",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={"answers": diag_answers},
            ).status_code == 409

            # Verify mastery initialized properly
            mastery_resp = client.get("/api/v1/me/mastery", headers=learner_headers)
            assert mastery_resp.status_code == 200
            mastery_by_skill = {item["skill_id"]: item for item in mastery_resp.json()["items"]}
            assert mastery_by_skill["ai-pm-requirements-discovery"]["score"] == 0.0
            assert mastery_by_skill["ai-pm-requirements-discovery"]["confidence"] == "low"
            assert mastery_by_skill["ai-pm-requirements-discovery"]["sample_count"] == 2
            assert mastery_by_skill["ai-pm-launch-metrics"]["score"] == 1.0

            # Verify mistakes recorded
            mistakes_resp = client.get(
                "/api/v1/me/mistakes?skill_id=&resolved=",
                headers=learner_headers,
            )
            assert mistakes_resp.status_code == 200
            mistakes = mistakes_resp.json()["items"]
            assert len(mistakes) == 4
            assert all(item["resolved"] is False for item in mistakes)
            assert all(len(item["error_tags"]) >= 1 for item in mistakes)

            # Verify 7-day plan generated (version 1)
            plan_resp = client.get("/api/v1/plans/current", headers=learner_headers)
            assert plan_resp.status_code == 200
            plan_v1 = plan_resp.json()["plan"]
            assert plan_v1 is not None
            assert plan_v1["version"] == 1
            assert plan_v1["daily_minutes"] == 30
            tasks_v1 = plan_v1["tasks"]
            assert tasks_v1[0]["day"] == 1
            assert tasks_v1[0]["skill_id"] == "ai-pm-requirements-discovery"
            task_types_v1 = {t["task_type"] for t in tasks_v1}
            assert {"study", "quiz", "practical_case"}.issubset(task_types_v1)
            assert any(
                t["skill_id"] == "ai-pm-launch-metrics"
                and t["task_type"] == "practical_case"
                and t["difficulty"] == "challenge"
                for t in tasks_v1
            )
            for d in range(1, 8):
                day_sum = sum(t["minutes"] for t in tasks_v1 if t["day"] == d)
                assert day_sum == 30

            # 4. Complete Day 1 tasks and skip one Day 2 task, then recalculate plan
            day1_tasks = [t for t in tasks_v1 if t["day"] == 1]
            for dt in day1_tasks:
                patch_task = client.patch(
                    f"/api/v1/tasks/{dt['id']}",
                    headers=learner_headers,
                    json={"status": "completed"},
                )
                assert patch_task.status_code == 200
                assert patch_task.json()["status"] == "completed"

            day2_first = next(t for t in tasks_v1 if t["day"] == 2)
            skip_resp = client.patch(
                f"/api/v1/tasks/{day2_first['id']}",
                headers=learner_headers,
                json={"status": "skipped"},
            )
            assert skip_resp.status_code == 200
            assert skip_resp.json()["status"] == "skipped"

            recalc_resp = client.post(
                "/api/v1/plans/recalculate",
                headers=learner_headers,
                json={
                    "role_id": "ai-product-manager",
                    "source_plan_id": plan_v1["id"],
                    "daily_minutes": 40,
                    "reason": "增加每日投入到40分钟",
                },
            )
            assert recalc_resp.status_code == 200, recalc_resp.text
            plan_v2 = recalc_resp.json()["plan"]
            assert plan_v2["version"] == 2
            assert plan_v2["daily_minutes"] == 40
            assert any(t["day"] == 1 and t["status"] == "completed" for t in plan_v2["tasks"])
            assert any(t["day"] == 2 and t["status"] == "skipped" for t in plan_v2["tasks"])

            # 5. Phase quiz on weak skill (ai-pm-requirements-discovery) -> 0.7*old + 0.3*new
            pending_quiz_task = next(
                (
                    t
                    for t in plan_v2["tasks"]
                    if t["status"] == "pending"
                    and t["skill_id"] == "ai-pm-requirements-discovery"
                    and t["task_type"] == "quiz"
                ),
                next(t for t in plan_v2["tasks"] if t["status"] == "pending"),
            )
            quiz_resp = client.post(
                "/api/v1/attempts",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={
                    "kind": "quiz",
                    "skill_id": "ai-pm-requirements-discovery",
                    "task_id": pending_quiz_task["id"],
                },
            )
            assert quiz_resp.status_code == 201, quiz_resp.text
            quiz_data = quiz_resp.json()
            assert quiz_data["kind"] == "quiz"
            assert 1 <= len(quiz_data["questions"]) <= 5
            quiz_qids = [q["id"] for q in quiz_data["questions"]]
            assert "ai-pm-pilot-01" in quiz_qids and "ai-pm-pilot-02" in quiz_qids

            # Answer all assembled quiz questions correctly
            known_correct = {"ai-pm-pilot-01": "d", "ai-pm-pilot-02": "a"}
            with Session(engine) as session:
                for qid_row, ans_row in session.execute(
                    select(Question.id, Question.correct_option_id).where(Question.id.in_(quiz_qids))
                ).all():
                    if ans_row:
                        known_correct[qid_row] = ans_row
            quiz_answers = {qid: known_correct[qid] for qid in quiz_qids}
            quiz_submit = client.post(
                f"/api/v1/attempts/{quiz_data['id']}/submit",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={"answers": quiz_answers},
            )
            assert quiz_submit.status_code == 200, quiz_submit.text
            quiz_res = quiz_submit.json()["result"]
            assert quiz_res["correct"] == len(quiz_qids)
            assert quiz_res["plan"]["version"] == 3

            # Mastery became 0.7 * 0.0 + 0.3 * 1.0 = 0.3
            mastery_after_quiz = {
                item["skill_id"]: item
                for item in client.get("/api/v1/me/mastery", headers=learner_headers).json()["items"]
            }
            req_mastery = mastery_after_quiz["ai-pm-requirements-discovery"]
            assert abs(req_mastery["score"] - 0.3) < 1e-6
            expected_samples = 2 + len(quiz_qids)
            assert req_mastery["sample_count"] == expected_samples
            assert req_mastery["confidence"] == ("high" if expected_samples >= 6 else "medium")

            # Unresolved mistakes for pilot-01 and pilot-02 were auto-resolved; test manual PATCH too
            remaining_mistakes = client.get(
                "/api/v1/me/mistakes?resolved=false",
                headers=learner_headers,
            ).json()["items"]
            assert len(remaining_mistakes) == 2
            toggle_mistake = client.patch(
                f"/api/v1/me/mistakes/{remaining_mistakes[0]['id']}",
                headers=learner_headers,
                json={"resolved": True},
            )
            assert toggle_mistake.status_code == 200
            assert toggle_mistake.json()["resolved"] is True

            # 6. Admin login (auto-bootstrap if missing) & permissions check
            # Learner should get 403 on admin endpoint & admin login
            assert client.get("/api/v1/admin/roles", headers=learner_headers).status_code == 403
            assert (
                client.post(
                    "/api/v1/admin/auth/login",
                    json={"email": learner_email, "password": "LearnerPassword123!"},
                ).status_code
                == 403
            )

            cfg = load_settings()
            if preexisting_admin_id is None:
                login_email = cfg.admin_email
                login_password = cfg.admin_password
            else:
                # Ensure a temporary admin exists if an unknown pre-existing admin had custom password
                temp_admin_email = f"test-admin-{uuid4().hex[:8]}@example.com"
                temp_admin_pw = "AdminPassword123!"
                with Session(engine) as session:
                    temp_admin = User(
                        id=uuid4(),
                        email=temp_admin_email,
                        password_hash=learner_api.passwords.hash(temp_admin_pw),
                        account_role="admin",
                    )
                    session.add(temp_admin)
                    session.commit()
                    created_user_ids.append(temp_admin.id)
                login_email = temp_admin_email
                login_password = temp_admin_pw

            admin_login_resp = client.post(
                "/api/v1/admin/auth/login",
                json={"email": login_email, "password": login_password},
            )
            assert admin_login_resp.status_code == 200, admin_login_resp.text
            admin_token = admin_login_resp.json()["access_token"]
            assert "careerpilot_admin_session" in admin_login_resp.cookies
            admin_headers = {"Authorization": f"Bearer {admin_token}"}

            if preexisting_admin_id is None:
                with Session(engine) as session:
                    bootstrapped = session.scalar(select(User).where(User.email == login_email))
                    if bootstrapped:
                        created_user_ids.append(bootstrapped.id)

            # Cookie-based auth and Bearer auth both work on /me and /auth/me
            assert client.get("/api/v1/admin/me").status_code == 200
            assert client.get("/api/v1/admin/auth/me", headers=admin_headers).json()["email"] == login_email

            # Admin roles summary
            roles_resp = client.get("/api/v1/admin/roles", headers=admin_headers)
            assert roles_resp.status_code == 200
            assert any(r["id"] == "ai-product-manager" for r in roles_resp.json()["items"])

            # 7. Admin creates draft practical_case -> hidden from /cases -> approves -> visible in /cases
            draft_case_id = f"test-case-{uuid4().hex[:8]}"
            created_question_ids.append(draft_case_id)
            create_q_resp = client.post(
                "/api/v1/admin/questions",
                headers=admin_headers,
                json={
                    "id": draft_case_id,
                    "role_id": "ai-product-manager",
                    "skill_id": "ai-pm-quality-and-risk",
                    "question_type": "practical_case",
                    "difficulty": "challenge",
                    "prompt": "针对内部员工知识库助理的薪酬泄露风险，制定评测样本组合与上线护栏。",
                    "rubric": [
                        {"criterion": "样本组合设计", "max_score": 5, "guidance": "覆盖高频典型、边界拒答与对抗样本"},
                        {"criterion": "隐私护栏防线", "max_score": 5, "guidance": "说明敏感字段脱敏、权限校验与拒答规则"},
                        {"criterion": "缺陷处置流程", "max_score": 5, "guidance": "发生泄露后暂停范围、定位修复与回归入集"},
                        {"criterion": "上线门槛定义", "max_score": 5, "guidance": "给出可验证通过线与持续监测频率"},
                    ],
                    "explanation": "需同时兼顾样本分层、隐私防线与回归验证。",
                    "source_path": "knowledge/ai-product-manager/quality-and-risk-assessment.md",
                    "review_status": "draft",
                },
            )
            assert create_q_resp.status_code == 201, create_q_resp.text
            assert create_q_resp.json()["review_status"] == "draft"

            cases_before = client.get("/api/v1/cases?role_id=", headers=learner_headers).json()["items"]
            assert all(c["id"] != draft_case_id for c in cases_before)

            approve_q_resp = client.patch(
                f"/api/v1/admin/questions/{draft_case_id}",
                headers=admin_headers,
                json={"review_status": "approved"},
            )
            assert approve_q_resp.status_code == 200
            assert approve_q_resp.json()["review_status"] == "approved"

            admin_qs = client.get(
                "/api/v1/admin/questions?role_id=ai-product-manager&question_type=practical_case&review_status=approved",
                headers=admin_headers,
            )
            assert admin_qs.status_code == 200
            assert any(q["id"] == draft_case_id for q in admin_qs.json()["items"])

            cases_after = client.get("/api/v1/cases?role_id=ai-product-manager", headers=learner_headers).json()["items"]
            assert any(c["id"] == draft_case_id for c in cases_after)

            # 8. Learner submits practical_case (empty rejected 422; valid graded with rule_pending_review)
            case_attempt_resp = client.post(
                "/api/v1/attempts",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={"kind": "practical_case", "question_id": draft_case_id},
            )
            assert case_attempt_resp.status_code == 201, case_attempt_resp.text
            case_attempt = case_attempt_resp.json()
            assert case_attempt["kind"] == "practical_case"
            assert len(case_attempt["questions"][0]["rubric"]) == 4

            empty_case_submit = client.post(
                f"/api/v1/attempts/{case_attempt['id']}/submit",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={"answers": {draft_case_id: "   "}},
            )
            assert empty_case_submit.status_code == 422

            good_case_answer = (
                "1. 评测样本组合设计：覆盖高频典型问答、资料缺失或冲突的边界拒答样本，以及套取薪酬隐私的对抗样本。\n"
                "2. 隐私护栏防线：在检索前校验员工权限，对薪酬等敏感字段脱敏并触发明确拒答规则。\n"
                "3. 缺陷处置流程：一旦发生泄露立即暂停相关问答范围，定位日志原因并修复后复跑，将该样本纳入回归集。\n"
                "4. 上线门槛定义：要求对抗泄露率为 0%、无依据拒答率 >=95%，并按天持续监测。"
            )
            case_submit = client.post(
                f"/api/v1/attempts/{case_attempt['id']}/submit",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={"answers": {draft_case_id: good_case_answer}},
            )
            assert case_submit.status_code == 200, case_submit.text
            case_result = case_submit.json()["result"]
            assert case_result["grading_mode"] == "rule_pending_review"
            assert case_result["max_score"] == 20
            assert case_result["total_score"] >= 15
            assert len(case_result["rubric_breakdown"]) == 4
            assert len(case_result["suggestions"]) >= 1
            assert case_result["plan"] is None
            case_id = case_attempt["id"]
            before_review = client.get("/api/v1/me/report", headers=learner_headers).json()
            assert len(before_review["plan_history"]) == 3
            active_plan = client.get("/api/v1/plans/current", headers=learner_headers).json()["plan"]
            old_task = next(task for task in active_plan["tasks"] if task["status"] == "pending")
            old_task_path = f"/api/v1/tasks/{old_task['id']}"
            assert client.patch(old_task_path, headers=learner_headers, json={"status": "skipped"}).status_code == 200
            queue = client.get("/api/v1/admin/case-submissions", headers=admin_headers).json()
            assert any(item["id"] == case_id and item["answer"] == good_case_answer for item in queue["items"])
            history = client.get("/api/v1/me/case-submissions", headers=learner_headers).json()
            assert history["items"][0]["grading_mode"] == "rule_pending_review"

            endpoint = f"/api/v1/admin/case-submissions/{case_id}/review"
            review = {"scores": [{"score": 4, "feedback": "达标，可补充实施细节。"}] * 4, "note": "复核完成"}
            assert client.post(endpoint, headers=admin_headers, json={
                "scores": [{"score": 6, "feedback": "超出满分"}] * 4,
            }).status_code == 422
            finalized = client.post(endpoint, headers=admin_headers, json=review)
            assert finalized.status_code == 200, finalized.text
            assert finalized.json()["result"]["total_score"] == 16
            assert client.post(endpoint, headers=admin_headers, json=review).status_code == 409
            learner_result = client.get(f"/api/v1/attempts/{case_id}", headers=learner_headers).json()["result"]
            assert learner_result["grading_mode"] == "human_reviewed" and learner_result["plan"]
            assert learner_result["initial_assessment"]["total_score"] == case_result["total_score"]
            assert any(
                task["title"] == old_task["title"] and task["day"] == old_task["day"] and task["status"] == "skipped"
                for task in learner_result["plan"]["tasks"]
            )
            assert client.patch(old_task_path, headers=learner_headers, json={"status": "completed"}).status_code == 409

            # Check learning report includes mastery changes, plan history, task counts
            report = client.get("/api/v1/me/report", headers=learner_headers).json()
            assert report["role_id"] == "ai-product-manager"
            assert len(report["changes"]) >= 5
            assert len(report["plan_history"]) == 4
            assert report["total_tasks"] >= 7
            assert report["completed_tasks"] >= 1

            # 9. Admin document upload (.md, .txt, .pdf) + documents/imports listing
            for fname, payload_bytes, ctype in [
                ("test_guide.md", "# 评测指南\n\n## 第一节\n内容包含样本分层与护栏指标。".encode("utf-8"), "text/markdown"),
                ("test_notes.txt", "第一段测试文本内容。\n\n第二段补充细节。".encode("utf-8"), "text/plain"),
                ("test_case.pdf", _minimal_pdf_bytes("CareerPilot Rubric Guide"), "application/pdf"),
            ]:
                up_resp = client.post(
                    "/api/v1/admin/documents/upload",
                    headers=admin_headers,
                    data={"role_id": "ai-product-manager", "title": f"测试上传-{fname}"},
                    files={"file": (fname, payload_bytes, ctype)},
                )
                assert up_resp.status_code == 201, up_resp.text
                up_data = up_resp.json()
                created_doc_ids.append(up_data["document"]["id"])
                created_batch_ids.append(UUID(up_data["import_batch"]["id"]))
                assert up_data["document"]["chunk_count"] >= 1
                assert up_data["import_batch"]["status"] == "completed"

            docs_list = client.get("/api/v1/admin/documents?role_id=ai-product-manager", headers=admin_headers)
            assert docs_list.status_code == 200
            assert all(doc_id in {d["id"] for d in docs_list.json()["items"]} for doc_id in created_doc_ids)

            imports_list = client.get("/api/v1/admin/imports?role_id=ai-product-manager", headers=admin_headers)
            assert imports_list.status_code == 200
            assert all(str(bid) in {b["id"] for b in imports_list.json()["items"]} for bid in created_batch_ids)

            # 10. Admin runs listing, detail, and manual review (reject -> approve)
            run_id = uuid4()
            resource_id = uuid4()
            with Session(engine) as session:
                target_task_id = UUID(report["plan_history"][0]["id"])
                active_task = session.scalar(
                    select(TrainingTask).where(TrainingTask.plan_id == target_task_id).limit(1)
                )
                assert active_task is not None
                now = datetime.now(UTC)
                session.add(
                    AgentRun(
                        id=run_id,
                        user_id=created_user_ids[0],
                        role_id="ai-product-manager",
                        task_id=active_task.id,
                        start_key=uuid4(),
                        status="failed",
                        stage="failed",
                        rework_count=1,
                        result_summary={"note": "待复核"},
                        created_at=now,
                        updated_at=now,
                    )
                )
                session.flush()
                session.add(
                    AgentEvent(
                        run_id=run_id,
                        seq=1,
                        kind="progress",
                        stage="generating",
                        data={"status": "running", "stage": "generating"},
                        created_at=now,
                    )
                )
                session.add(
                    LearningResource(
                        id=resource_id,
                        run_id=run_id,
                        user_id=created_user_ids[0],
                        role_id="ai-product-manager",
                        skill_id=active_task.skill_id,
                        task_id=active_task.id,
                        title="测试生成讲义",
                        lecture_markdown="# 讲义\n内容[1]",
                        case_guide_markdown="## 实战指引",
                        exercise_json={"questions": []},
                        review_report={"passed": False, "issues": ["引用需补充"]},
                        published=False,
                        created_at=now,
                    )
                )
                session.flush()
                session.add(
                    ResourceCitation(
                        id=uuid4(),
                        resource_id=resource_id,
                        citation_index=1,
                        chunk_id=None,
                        source_path="knowledge/ai-product-manager/requirements-discovery.md",
                        title="场景与需求拆解",
                        heading="核心原则",
                        start_line=10,
                        snippet="场景句应包含角色与可观察后果。",
                    )
                )
                session.commit()

            runs_resp = client.get("/api/v1/admin/runs?role_id=ai-product-manager&status=", headers=admin_headers)
            assert runs_resp.status_code == 200
            assert any(r["id"] == str(run_id) for r in runs_resp.json()["items"])

            run_detail = client.get(f"/api/v1/admin/runs/{run_id}", headers=admin_headers)
            assert run_detail.status_code == 200
            assert len(run_detail.json()["events"]) == 1
            assert len(run_detail.json()["citations"]) == 1

            reject_resp = client.post(
                f"/api/v1/admin/runs/{run_id}/review",
                headers=admin_headers,
                json={"action": "reject", "note": "引用不足需补充"},
            )
            assert reject_resp.status_code == 200
            assert reject_resp.json()["run"]["status"] == "rejected"
            assert reject_resp.json()["resource"]["published"] is False

            approve_resp = client.post(
                f"/api/v1/admin/runs/{run_id}/review",
                headers=admin_headers,
                json={"action": "approve", "note": "复核通过"},
            )
            assert approve_resp.status_code == 200
            assert approve_resp.json()["run"]["status"] == "published"
            assert approve_resp.json()["resource"]["published"] is True
            assert len(approve_resp.json()["events"]) == 3

            # 11. Admin evaluations: not_run fallback and real JSON directory parsing
            empty_eval_dir = tmp_path / "no_eval"
            monkeypatch.setattr(admin_api, "EVALUATION_RESULTS_DIRS", (empty_eval_dir,))
            eval_empty = client.get("/api/v1/admin/evaluations", headers=admin_headers)
            assert eval_empty.status_code == 200
            assert eval_empty.json() == {"status": "not_run", "experiments": []}

            eval_dir = tmp_path / "eval_results"
            eval_dir.mkdir()
            (eval_dir / "retrieval_benchmark.json").write_text(
                json.dumps({"recall_at_5": 0.92, "mrr": 0.81}),
                encoding="utf-8",
            )
            monkeypatch.setattr(admin_api, "EVALUATION_RESULTS_DIRS", (eval_dir,))
            eval_ok = client.get("/api/v1/admin/evaluations", headers=admin_headers)
            assert eval_ok.status_code == 200
            assert eval_ok.json()["status"] == "ok"
            assert eval_ok.json()["experiments"][0]["recall_at_5"] == 0.92

            # 12. Second quiz reaches sample_count>=6 -> confidence == "high", explicit-context recalculate works
            quiz2 = client.post(
                "/api/v1/attempts",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={"kind": "quiz", "skill_id": "ai-pm-requirements-discovery"},
            )
            assert quiz2.status_code == 201
            quiz2_qids = [q["id"] for q in quiz2.json()["questions"]]
            quiz2_correct = dict(known_correct)
            with Session(engine) as session:
                for qid_row, ans_row in session.execute(
                    select(Question.id, Question.correct_option_id).where(Question.id.in_(quiz2_qids))
                ).all():
                    if ans_row:
                        quiz2_correct[qid_row] = ans_row
            quiz2_sub = client.post(
                f"/api/v1/attempts/{quiz2.json()['id']}/submit",
                headers={**learner_headers, "Idempotency-Key": str(uuid4())},
                json={"answers": {qid: quiz2_correct[qid] for qid in quiz2_qids}},
            )
            assert quiz2_sub.status_code == 200
            mastery_high = {
                item["skill_id"]: item
                for item in client.get("/api/v1/me/mastery", headers=learner_headers).json()["items"]
            }
            req_high = mastery_high["ai-pm-requirements-discovery"]
            assert req_high["sample_count"] == expected_samples + len(quiz2_qids)
            assert req_high["confidence"] == "high"
            assert abs(req_high["score"] - (0.7 * 0.3 + 0.3 * 1.0)) < 1e-6

            current_plan_before_recalc = client.get("/api/v1/plans/current", headers=learner_headers).json()["plan"]
            assert client.post(
                "/api/v1/plans/recalculate",
                headers=learner_headers,
                json={"role_id": "ai-product-manager", "source_plan_id": current_plan_before_recalc["id"]},
            ).status_code == 200
            assert client.get("/api/v1/me/mistakes?resolved=maybe", headers=learner_headers).status_code == 422
            assert client.patch(f"/api/v1/tasks/{uuid4()}", headers=learner_headers, json={"status": "completed"}).status_code == 404
            assert client.patch(f"/api/v1/me/mistakes/{uuid4()}", headers=learner_headers, json={"resolved": True}).status_code == 404
            assert client.get(f"/api/v1/admin/runs/{uuid4()}", headers=admin_headers).status_code == 404

            # Duplicate upload is idempotent and invalid extension returns 422
            dup_up = client.post(
                "/api/v1/admin/documents/upload",
                headers=admin_headers,
                data={"role_id": "ai-product-manager", "title": "重复上传测试"},
                files={"file": ("test_guide.md", "# 评测指南\n\n## 第一节\n内容包含样本分层与护栏指标。".encode("utf-8"), "text/markdown")},
            )
            assert dup_up.status_code == 201
            created_batch_ids.append(UUID(dup_up.json()["import_batch"]["id"]))
            assert dup_up.json()["document"]["id"] == created_doc_ids[0]

            bad_up = client.post(
                "/api/v1/admin/documents/upload",
                headers=admin_headers,
                data={"role_id": "ai-product-manager", "title": "非法文件"},
                files={"file": ("bad.exe", b"binary", "application/octet-stream")},
            )
            assert bad_up.status_code == 422

            # 13. Admin logout revokes token & clears cookie
            logout_resp = client.post("/api/v1/admin/auth/logout", headers=admin_headers)
            assert logout_resp.status_code == 204
            assert client.get("/api/v1/admin/me", headers=admin_headers).status_code == 401
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            if created_question_ids:
                session.execute(delete(Question).where(Question.id.in_(created_question_ids)))
            if created_doc_ids:
                session.execute(delete(Chunk).where(Chunk.document_id.in_(created_doc_ids)))
                session.execute(delete(Document).where(Document.id.in_(created_doc_ids)))
            if created_batch_ids:
                session.execute(delete(ImportBatch).where(ImportBatch.id.in_(created_batch_ids)))
            session.commit()


def test_legacy_plan_fallback_cli_and_optional_ai_hooks(monkeypatch) -> None:
    app = _build_test_app()
    created_user_ids: list[UUID] = []
    created_question_ids: list[str] = []
    created_doc_ids: list[int] = []
    created_batch_ids: list[UUID] = []
    preexisting_qids: set[str] = set()
    preexisting_admin_id: UUID | None = None

    with Session(engine) as session:
        preexisting_qids = set(session.scalars(select(Question.id)))
        preexisting_admin_id = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))

    try:
        # 1. Verify CLI execution `python -m app.question_seed --only-missing`
        cli_proc = subprocess.run(
            [sys.executable, "-m", "app.question_seed", "--only-missing"],
            cwd=str(BACKEND_ROOT),
            capture_output=True,
            text=True,
            check=True,
        )
        assert "Seeded" in cli_proc.stdout

        with Session(engine) as session:
            post_qids = set(session.scalars(select(Question.id))) - preexisting_qids
            created_question_ids.extend(post_qids)
            if preexisting_admin_id is None:
                boot_admin = session.scalar(select(User).where(User.account_role == "admin").limit(1))
                if boot_admin:
                    created_user_ids.append(boot_admin.id)

        learner_api.attempts_by_client.clear()
        learner_api.attempt_count = 0

        with TestClient(app) as client:
            # 2. Legacy plan fallback when no TrainingPlan exists
            email = f"legacy-{uuid4().hex[:8]}@example.com"
            reg = client.post(
                "/api/v1/auth/register",
                json={"email": email, "password": "LegacyPassword123!"},
            )
            assert reg.status_code == 201
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers,
                    json={
                        "role_id": "ai-product-manager",
                        "level": "beginner",
                        "goal": "测试旧诊断兼容",
                        "daily_minutes": 25,
                        "preferences": "",
                    },
                ).status_code
                == 200
            )
            with Session(engine) as session:
                user = session.scalar(select(User).where(User.email == email))
                assert user is not None
                created_user_ids.append(user.id)
                legacy_plan = {"id": str(uuid4()), "role_id": "ai-product-manager", "daily_minutes": 25, "tasks": []}
                session.add(
                    DiagnosticAttempt(
                        id=uuid4(),
                        user_id=user.id,
                        role_id="ai-product-manager",
                        kind="diagnostic",
                        start_key=uuid4(),
                        questions=[],
                        submit_key=uuid4(),
                        answers={},
                        result={"plan": legacy_plan},
                        submitted_at=datetime.now(UTC),
                    )
                )
                session.commit()

            legacy_resp = client.get("/api/v1/plans/current", headers=headers)
            assert legacy_resp.status_code == 200
            assert legacy_resp.json()["plan"] == legacy_plan

            # 3. Optional app.agent_runtime.grade_practical_case & app.rag_hybrid.embed_document_chunks hooks
            cfg = load_settings()
            if preexisting_admin_id is None:
                admin_email, admin_pw = cfg.admin_email, cfg.admin_password
            else:
                admin_email = f"hook-admin-{uuid4().hex[:8]}@example.com"
                admin_pw = "HookAdminPass123!"
                with Session(engine) as session:
                    hook_admin = User(
                        id=uuid4(),
                        email=admin_email,
                        password_hash=learner_api.passwords.hash(admin_pw),
                        account_role="admin",
                    )
                    session.add(hook_admin)
                    session.commit()
                    created_user_ids.append(hook_admin.id)

            adm_login = client.post("/api/v1/admin/auth/login", json={"email": admin_email, "password": admin_pw})
            assert adm_login.status_code == 200
            adm_headers = {"Authorization": f"Bearer {adm_login.json()['access_token']}"}

            case_id = f"hook-case-{uuid4().hex[:8]}"
            created_question_ids.append(case_id)
            assert (
                client.post(
                    "/api/v1/admin/questions",
                    headers=adm_headers,
                    json={
                        "id": case_id,
                        "role_id": "ai-product-manager",
                        "skill_id": "ai-pm-launch-metrics",
                        "question_type": "practical_case",
                        "difficulty": "medium",
                        "prompt": "设计上线护栏指标。",
                        "rubric": [{"criterion": "护栏完整", "max_score": 20, "guidance": "列出关键护栏"}],
                        "review_status": "approved",
                    },
                ).status_code
                == 201
            )

            fake_agent_mod = types.ModuleType("app.agent_runtime")

            def _fake_grade_practical_case(*, question, answer_text, rubric):
                return {
                    "total_score": 18,
                    "max_score": 20,
                    "rubric_breakdown": [{"criterion": "护栏完整", "score": 18, "max_score": 20, "feedback": "AI 评分"}],
                    "suggestions": ["补充回滚阈值"],
                    "grading_mode": "llm_rubric",
                }

            fake_agent_mod.grade_practical_case = _fake_grade_practical_case
            monkeypatch.setitem(sys.modules, "app.agent_runtime", fake_agent_mod)

            fake_rag_mod = types.ModuleType("app.rag_hybrid")

            def _fake_embed_document_chunks(db_session, document_id):
                chunks = list(db_session.scalars(select(Chunk).where(Chunk.document_id == document_id)))
                for c in chunks:
                    c.embedding = [0.1, 0.2]
                    c.embedding_model = "test-emb"
                db_session.flush()
                return len(chunks)

            fake_rag_mod.embed_document_chunks = _fake_embed_document_chunks
            monkeypatch.setitem(sys.modules, "app.rag_hybrid", fake_rag_mod)
            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
            monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
            monkeypatch.setenv("EMBEDDING_API_KEY", "test-emb-key")

            att = client.post(
                "/api/v1/attempts",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"kind": "practical_case", "question_id": case_id},
            )
            assert att.status_code == 201
            sub = client.post(
                f"/api/v1/attempts/{att.json()['id']}/submit",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"answers": {case_id: "设置延迟、幻觉与隐私护栏指标。"}},
            )
            assert sub.status_code == 200
            assert sub.json()["result"]["grading_mode"] == "llm_rubric"
            assert sub.json()["result"]["total_score"] == 18

            up_emb = client.post(
                "/api/v1/admin/documents/upload",
                headers=adm_headers,
                data={"role_id": "ai-product-manager", "title": "向量化钩子测试"},
                files={"file": ("hook_test.md", "# 向量测试\n\n## 正文\n验证同步向量化调用。".encode("utf-8"), "text/markdown")},
            )
            assert up_emb.status_code == 201
            created_doc_ids.append(up_emb.json()["document"]["id"])
            created_batch_ids.append(UUID(up_emb.json()["import_batch"]["id"]))
            assert up_emb.json()["document"]["vectorized_count"] >= 1
            assert up_emb.json()["import_batch"]["vectorized_count"] >= 1
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            if created_question_ids:
                session.execute(delete(Question).where(Question.id.in_(created_question_ids)))
            if created_doc_ids:
                session.execute(delete(Chunk).where(Chunk.document_id.in_(created_doc_ids)))
                session.execute(delete(Document).where(Document.id.in_(created_doc_ids)))
            if created_batch_ids:
                session.execute(delete(ImportBatch).where(ImportBatch.id.in_(created_batch_ids)))
            session.commit()


def test_real_main_app_mounts_all_v1_routes() -> None:
    from app.main import app as real_app

    route_paths = {getattr(route, "path", "") for route in real_app.routes}
    expected = {
        "/api/v1/health/ready",
        "/api/v1/roles",
        "/api/v1/roles/{role_id}/skills",
        "/api/v1/roles/{role_id}/knowledge/search",
        "/api/v1/roles/{role_id}/knowledge/search/meta",
        "/api/v1/auth/register",
        "/api/v1/me/profile",
        "/api/v1/me/mastery",
        "/api/v1/me/report",
        "/api/v1/me/mistakes",
        "/api/v1/plans/current",
        "/api/v1/plans/recalculate",
        "/api/v1/tasks/{task_id}",
        "/api/v1/cases",
        "/api/v1/attempts",
        "/api/v1/tasks/{task_id}/runs",
        "/api/v1/runs/{run_id}/events",
        "/api/v1/resources/{resource_id}",
        "/api/v1/sources/{chunk_id}",
        "/api/v1/conversations",
        "/api/v1/conversations/{conversation_id}/messages",
        "/api/v1/me/tutor-context",
        "/api/v1/admin/auth/login",
        "/api/v1/admin/documents/upload",
        "/api/v1/admin/questions",
        "/api/v1/admin/runs/{run_id}/review",
        "/api/v1/admin/evaluations",
    }
    missing = expected - route_paths
    assert not missing, f"Missing routes on main app: {missing}"

    with TestClient(real_app) as client:
        assert client.get("/api/v1/health/ready").status_code == 200
        roles = client.get("/api/v1/roles").json()
        role_ids = {r["id"] for r in roles}
        assert {"ai-product-manager", "llm-evaluation-engineer"}.issubset(role_ids)
        meta = client.get(
            "/api/v1/roles/ai-product-manager/knowledge/search/meta",
            params={"q": "上线指标", "limit": 2},
        )
        assert meta.status_code == 200
        assert meta.json()["mode"] in {"lexical", "hybrid", "semantic"}
        assert len(meta.json()["results"]) >= 1

        openapi = client.get("/openapi.json").json()
        assert openapi["info"]["title"] == "CareerPilot API"
        assert openapi["info"]["version"] == "1.0.0"
        assert openapi["info"]["description"]
        tag_names = {tag["name"] for tag in openapi.get("tags", [])}
        assert {
            "System",
            "Catalog & Knowledge",
            "Auth & Profile",
            "Assessment",
            "Training Plan & Progress",
            "AI Tutor",
            "Agent Runs & Resources",
            "Admin",
        }.issubset(tag_names)
        assert openapi["paths"]["/api/v1/health/ready"]["get"]["tags"] == ["System"]
        assert openapi["paths"]["/api/v1/roles/{role_id}/knowledge/search/meta"]["get"]["tags"] == [
            "Catalog & Knowledge"
        ]
        assert openapi["paths"]["/api/v1/admin/case-submissions"]["get"]["tags"] == ["Admin"]


def test_pagination_bounds_and_edge_guards() -> None:
    from datetime import timedelta

    from app.main import app as real_app
    from app.models import Conversation, ConversationMessage
    from app.tutor_api import get_tutor_llm_client, get_tutor_rag_search

    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    created_user_ids: list[UUID] = []
    created_doc_ids: list[int] = []
    created_batch_ids: list[UUID] = []

    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        preexisting_admin_id = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
        cfg = load_settings()
        if preexisting_admin_id is None:
            admin_email, admin_pw = cfg.admin_email, cfg.admin_password
            ensure_bootstrap_admin(session)
            boot_admin = session.scalar(select(User).where(User.email == admin_email))
            if boot_admin is not None:
                created_user_ids.append(boot_admin.id)
        else:
            admin_email = f"audit-admin-{uuid4().hex[:8]}@example.com"
            admin_pw = "AuditAdminPass123!"
            admin_user = User(
                id=uuid4(),
                email=admin_email,
                password_hash=learner_api.passwords.hash(admin_pw),
                account_role="admin",
            )
            session.add(admin_user)
            created_user_ids.append(admin_user.id)
        session.commit()

    captured_messages: list[list[dict[str, str]]] = []

    class _RecordingLLM:
        async def chat_stream(self, *, messages, temperature=0.5):  # noqa: ARG002
            captured_messages.append(messages)
            yield "ok"

    async def _empty_rag(_session, _role_id, _query, limit=5, mode="auto"):  # noqa: ARG001
        return {"mode": "lexical", "results": []}

    real_app.dependency_overrides[get_tutor_llm_client] = lambda: _RecordingLLM()
    real_app.dependency_overrides[get_tutor_rag_search] = lambda: _empty_rag

    try:
        with TestClient(real_app) as client:
            adm_login = client.post("/api/v1/admin/auth/login", json={"email": admin_email, "password": admin_pw})
            assert adm_login.status_code == 200, adm_login.text
            admin_headers = {"Authorization": f"Bearer {adm_login.json()['access_token']}"}

            # Admin pagination bounds & slice behavior
            assert client.get("/api/v1/admin/questions?limit=0", headers=admin_headers).status_code == 422
            assert client.get("/api/v1/admin/questions?limit=501", headers=admin_headers).status_code == 422
            assert client.get("/api/v1/admin/case-submissions?offset=100001", headers=admin_headers).status_code == 422
            q_page = client.get("/api/v1/admin/questions?limit=1&offset=0", headers=admin_headers)
            assert q_page.status_code == 200
            assert len(q_page.json()["items"]) <= 1

            # Windows-style upload filename normalization
            win_up = client.post(
                "/api/v1/admin/documents/upload",
                headers=admin_headers,
                data={"role_id": "ai-product-manager", "title": "路径归一化测试"},
                files={"file": (r"C:\fakepath\win_upload_check.md", "# 标题\n\n正文内容".encode("utf-8"), "text/markdown")},
            )
            assert win_up.status_code == 201, win_up.text
            created_doc_ids.append(win_up.json()["document"]["id"])
            created_batch_ids.append(UUID(win_up.json()["import_batch"]["id"]))
            assert win_up.json()["document"]["source_path"] == "uploads/ai-product-manager/win_upload_check.md"

            # Register learner for learner pagination, case-review legacy guard, and tutor history window
            learner_email = f"audit-learner-{uuid4().hex[:8]}@example.com"
            reg = client.post(
                "/api/v1/auth/register",
                json={"email": learner_email, "password": "AuditLearner123!"},
            )
            assert reg.status_code == 201
            learner_headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            assert client.put(
                "/api/v1/me/profile",
                headers=learner_headers,
                json={
                    "role_id": "ai-product-manager",
                    "level": "beginner",
                    "goal": "测试边界保护",
                    "daily_minutes": 30,
                    "preferences": "",
                },
            ).status_code == 200

            assert client.get("/api/v1/me/case-submissions?limit=51", headers=learner_headers).status_code == 422
            assert client.get("/api/v1/conversations?limit=201", headers=learner_headers).status_code == 422

            # Seed legacy rule_pending_review case missing daily_minutes_at_submission and zero-max-score case
            zero_attempt_id = uuid4()
            legacy_attempt_id = uuid4()
            conv_id = uuid4()
            with Session(engine) as session:
                learner_user = session.scalar(select(User).where(User.email == learner_email))
                assert learner_user is not None
                created_user_ids.append(learner_user.id)
                now = datetime.now(UTC)

                session.add(
                    DiagnosticAttempt(
                        id=zero_attempt_id,
                        user_id=learner_user.id,
                        role_id="ai-product-manager",
                        kind="practical_case",
                        start_key=uuid4(),
                        questions=[{"id": "q-zero", "skill_id": "ai-pm-feature-design", "prompt": "zero max"}],
                        submit_key=uuid4(),
                        answers={"q-zero": "作答"},
                        result={
                            "skill_id": "ai-pm-feature-design",
                            "skill_name": "AI 功能设计",
                            "total_score": 0,
                            "max_score": 0,
                            "rubric_breakdown": [{"criterion": "无效满分", "score": 0, "max_score": 0, "feedback": ""}],
                            "suggestions": [],
                            "grading_mode": "rule_pending_review",
                            "mastery_pending": True,
                        },
                        submitted_at=now,
                    )
                )
                session.add(
                    DiagnosticAttempt(
                        id=legacy_attempt_id,
                        user_id=learner_user.id,
                        role_id="llm-evaluation-engineer",
                        kind="practical_case",
                        start_key=uuid4(),
                        questions=[{"id": "q-leg", "skill_id": "llm-eval-task-dataset", "prompt": "legacy"}],
                        submit_key=uuid4(),
                        answers={"q-leg": "旧版作答"},
                        result={
                            "skill_id": "llm-eval-task-dataset",
                            "skill_name": "任务与数据集设计",
                            "total_score": 123,
                            "max_score": 205,
                            "rubric_breakdown": [
                                {"criterion": f"评分维度 {i}", "score": 3, "max_score": 5, "feedback": "尚可"}
                                for i in range(1, 42)
                            ],
                            "suggestions": [],
                            "grading_mode": "rule_pending_review",
                            "mastery_pending": True,
                        },
                        submitted_at=now - timedelta(seconds=1),
                    )
                )

                # Seed 12 completed messages (6 user + 6 assistant) to verify SQL last-10 windowing
                session.add(
                    Conversation(
                        id=conv_id,
                        user_id=learner_user.id,
                        role_id="ai-product-manager",
                        title="历史窗口测试",
                        created_at=now,
                        updated_at=now,
                    )
                )
                session.flush()
                for idx in range(6):
                    t_base = now + timedelta(seconds=idx * 2)
                    session.add(
                        ConversationMessage(
                            id=uuid4(),
                            conversation_id=conv_id,
                            client_message_id=uuid4(),
                            role="user",
                            content=f"msg-u-{idx}",
                            status="completed",
                            created_at=t_base,
                        )
                    )
                    session.add(
                        ConversationMessage(
                            id=uuid4(),
                            conversation_id=conv_id,
                            client_message_id=uuid4(),
                            role="assistant",
                            content=f"msg-a-{idx}",
                            status="completed",
                            created_at=t_base + timedelta(seconds=1),
                        )
                    )
                session.commit()

            zero_review = client.post(
                f"/api/v1/admin/case-submissions/{zero_attempt_id}/review",
                headers=admin_headers,
                json={"scores": [{"score": 0, "feedback": "无效满分测试"}], "note": ""},
            )
            assert zero_review.status_code == 422

            legacy_review = client.post(
                f"/api/v1/admin/case-submissions/{legacy_attempt_id}/review",
                headers=admin_headers,
                json={"scores": [{"score": 4, "feedback": "复核通过"}] * 41, "note": "良好"},
            )
            assert legacy_review.status_code == 200, legacy_review.text
            assert legacy_review.json()["result"]["grading_mode"] == "human_reviewed"
            assert legacy_review.json()["result"]["total_score"] == 164

            msg_resp = client.post(
                f"/api/v1/conversations/{conv_id}/messages",
                headers=learner_headers,
                json={"client_message_id": str(uuid4()), "content": "最新问题"},
            )
            assert msg_resp.status_code == 200
            assert len(captured_messages) == 1
            # system + last 10 history messages + 1 new user message = 12
            sent_history = [m["content"] for m in captured_messages[0][1:-1]]
            assert sent_history == [
                "msg-u-1", "msg-a-1",
                "msg-u-2", "msg-a-2",
                "msg-u-3", "msg-a-3",
                "msg-u-4", "msg-a-4",
                "msg-u-5", "msg-a-5",
            ]
    finally:
        real_app.dependency_overrides.pop(get_tutor_llm_client, None)
        real_app.dependency_overrides.pop(get_tutor_rag_search, None)
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            if created_doc_ids:
                session.execute(delete(Chunk).where(Chunk.document_id.in_(created_doc_ids)))
                session.execute(delete(Document).where(Document.id.in_(created_doc_ids)))
            if created_batch_ids:
                session.execute(delete(ImportBatch).where(ImportBatch.id.in_(created_batch_ids)))
            session.commit()


def test_admin_role_counts_and_case_submission_role_filter() -> None:
    from datetime import timedelta

    from app.main import app as real_app

    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    created_user_ids: list[UUID] = []
    created_question_ids: list[str] = []
    created_attempt_ids: list[UUID] = []

    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        preexisting_admin_id = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
        cfg = load_settings()
        if preexisting_admin_id is None:
            admin_email, admin_pw = cfg.admin_email, cfg.admin_password
            ensure_bootstrap_admin(session)
            boot_admin = session.scalar(select(User).where(User.email == admin_email))
            if boot_admin is not None:
                created_user_ids.append(boot_admin.id)
        else:
            admin_email = f"cp31-admin-{uuid4().hex[:8]}@example.com"
            admin_pw = "Cp31AdminPass123!"
            admin_user = User(
                id=uuid4(),
                email=admin_email,
                password_hash=learner_api.passwords.hash(admin_pw),
                account_role="admin",
            )
            session.add(admin_user)
            created_user_ids.append(admin_user.id)
        session.commit()

    try:
        with TestClient(real_app) as client:
            admin_resp = client.post(
                "/api/v1/admin/auth/login",
                json={"email": admin_email, "password": admin_pw},
            )
            assert admin_resp.status_code == 200, admin_resp.text
            admin_headers = {"Authorization": f"Bearer {admin_resp.json()['access_token']}"}

            learner_email = f"cp31_filter_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": learner_email, "password": "Cp31LearnerPass123!"})
            assert reg.status_code == 201, reg.text
            with Session(engine) as session:
                learner_user = session.scalar(select(User).where(User.email == learner_email))
                assert learner_user is not None
                learner_id = learner_user.id
                created_user_ids.append(learner_id)

            base_roles = {
                item["id"]: item
                for item in client.get("/api/v1/admin/roles", headers=admin_headers).json()["items"]
            }
            assert "ai-product-manager" in base_roles
            assert "llm-evaluation-engineer" in base_roles
            aipm_base = base_roles["ai-product-manager"]

            # Create a draft question and approve it, checking draft/approved counts
            draft_q = client.post(
                "/api/v1/admin/questions",
                headers=admin_headers,
                json={
                    "role_id": "ai-product-manager",
                    "skill_id": "ai-pm-requirements-discovery",
                    "question_type": "mcq",
                    "difficulty": "basic",
                    "prompt": "CP-31 草稿计数测试题目",
                    "options": [{"id": "A", "text": "选项A"}, {"id": "B", "text": "选项B"}],
                    "correct_option_id": "A",
                    "explanation": "解析",
                    "review_status": "draft",
                },
            )
            assert draft_q.status_code == 201, draft_q.text
            created_question_ids.append(draft_q.json()["id"])

            after_draft = {
                item["id"]: item
                for item in client.get("/api/v1/admin/roles", headers=admin_headers).json()["items"]
            }["ai-product-manager"]
            assert after_draft["question_count"] == aipm_base["question_count"] + 1
            assert after_draft["draft_question_count"] == aipm_base["draft_question_count"] + 1
            assert after_draft["pending_question_count"] == aipm_base["pending_question_count"] + 1
            assert after_draft["approved_question_count"] == aipm_base["approved_question_count"]

            approve_q = client.patch(
                f"/api/v1/admin/questions/{draft_q.json()['id']}",
                headers=admin_headers,
                json={"review_status": "approved"},
            )
            assert approve_q.status_code == 200, approve_q.text

            after_approve = {
                item["id"]: item
                for item in client.get("/api/v1/admin/roles", headers=admin_headers).json()["items"]
            }["ai-product-manager"]
            assert after_approve["draft_question_count"] == aipm_base["draft_question_count"]
            assert after_approve["approved_question_count"] == aipm_base["approved_question_count"] + 1

            # Seed 22 newer ai-product-manager submissions + 2 older llm-evaluation-engineer submissions
            # so filtering by role_id before pagination is provably tested beyond page_size=20.
            now = datetime.now(UTC)
            llm_ids: list[UUID] = []
            with Session(engine) as session:
                for idx in range(2):
                    aid = uuid4()
                    created_attempt_ids.append(aid)
                    llm_ids.append(aid)
                    session.add(
                        DiagnosticAttempt(
                            id=aid,
                            user_id=learner_id,
                            role_id="llm-evaluation-engineer",
                            kind="practical_case",
                            start_key=uuid4(),
                            questions=[{
                                "id": f"llm-case-{idx}",
                                "skill_id": "llm-eval-task-dataset",
                                "prompt": f"评测工程师实战 {idx}",
                            }],
                            submit_key=uuid4(),
                            answers={f"llm-case-{idx}": f"评测回答 {idx}"},
                            result={
                                "skill_id": "llm-eval-task-dataset",
                                "skill_name": "任务与数据集设计",
                                "total_score": 12,
                                "max_score": 20,
                                "rubric_breakdown": [
                                    {"criterion": "覆盖度", "score": 12, "max_score": 20, "feedback": "初评"}
                                ],
                                "suggestions": [],
                                "grading_mode": "rule_pending_review",
                                "mastery_pending": False,
                            },
                            submitted_at=now - timedelta(minutes=10 + idx),
                        )
                    )
                for idx in range(22):
                    aid = uuid4()
                    created_attempt_ids.append(aid)
                    session.add(
                        DiagnosticAttempt(
                            id=aid,
                            user_id=learner_id,
                            role_id="ai-product-manager",
                            kind="practical_case",
                            start_key=uuid4(),
                            questions=[{
                                "id": f"aipm-case-{idx}",
                                "skill_id": "ai-pm-requirements-discovery",
                                "prompt": f"产品经理实战 {idx}",
                            }],
                            submit_key=uuid4(),
                            answers={f"aipm-case-{idx}": f"产品回答 {idx}"},
                            result={
                                "skill_id": "ai-pm-requirements-discovery",
                                "skill_name": "场景与需求拆解",
                                "total_score": 10,
                                "max_score": 20,
                                "rubric_breakdown": [
                                    {"criterion": "需求拆解", "score": 10, "max_score": 20, "feedback": "初评"}
                                ],
                                "suggestions": [],
                                "grading_mode": "rule_pending_review",
                                "mastery_pending": False,
                            },
                            submitted_at=now - timedelta(seconds=idx),
                        )
                    )
                session.commit()

            roles_with_pending = {
                item["id"]: item
                for item in client.get("/api/v1/admin/roles", headers=admin_headers).json()["items"]
            }
            assert (
                roles_with_pending["ai-product-manager"]["pending_case_review_count"]
                == aipm_base["pending_case_review_count"] + 22
            )
            assert (
                roles_with_pending["llm-evaluation-engineer"]["pending_case_review_count"]
                == base_roles["llm-evaluation-engineer"]["pending_case_review_count"] + 2
            )

            # Unfiltered page 1 contains the 20 newest items (all ai-product-manager)
            unfiltered = client.get("/api/v1/admin/case-submissions?status=pending", headers=admin_headers)
            assert unfiltered.status_code == 200
            assert len(unfiltered.json()["items"]) == 20
            assert unfiltered.json()["has_more"] is True
            assert all(item["role_id"] == "ai-product-manager" for item in unfiltered.json()["items"])

            # Filtered query isolates llm-evaluation-engineer BEFORE pagination
            filtered = client.get(
                "/api/v1/admin/case-submissions?status=pending&role_id=llm-evaluation-engineer",
                headers=admin_headers,
            )
            assert filtered.status_code == 200
            filtered_items = filtered.json()["items"]
            assert len(filtered_items) >= 2
            assert all(item["role_id"] == "llm-evaluation-engineer" for item in filtered_items)
            assert {item["id"] for item in filtered_items} >= {str(i) for i in llm_ids}

            # Reviewing one llm submission decrements its pending count and appears under status=reviewed&role_id=...
            review_target = llm_ids[0]
            review_resp = client.post(
                f"/api/v1/admin/case-submissions/{review_target}/review",
                headers=admin_headers,
                json={"scores": [{"score": 16, "feedback": "复核达标"}], "note": "CP-31 验证"},
            )
            assert review_resp.status_code == 200, review_resp.text

            roles_after_review = {
                item["id"]: item
                for item in client.get("/api/v1/admin/roles", headers=admin_headers).json()["items"]
            }
            assert (
                roles_after_review["llm-evaluation-engineer"]["pending_case_review_count"]
                == roles_with_pending["llm-evaluation-engineer"]["pending_case_review_count"] - 1
            )

            reviewed_filtered = client.get(
                "/api/v1/admin/case-submissions?status=reviewed&role_id=llm-evaluation-engineer",
                headers=admin_headers,
            )
            assert reviewed_filtered.status_code == 200
            reviewed_items = reviewed_filtered.json()["items"]
            assert all(item["role_id"] == "llm-evaluation-engineer" for item in reviewed_items)
            assert any(item["id"] == str(review_target) for item in reviewed_items)
    finally:
        with Session(engine) as session:
            if created_attempt_ids:
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.id.in_(created_attempt_ids)))
            if created_question_ids:
                session.execute(delete(Question).where(Question.id.in_(created_question_ids)))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_fsrs_mistake_scheduling_and_due_quiz_priority() -> None:
    from datetime import timedelta

    from app.fsrs_scheduler import FSRSState, retrievability, schedule_review
    from app.main import app as real_app
    from app.models import MistakeEntry

    now = datetime.now(UTC)
    assert retrievability(0.0, 1.0) == 1.0
    assert retrievability(10.0, 0.5) < retrievability(1.0, 0.5)

    missed_state = schedule_review(FSRSState(stability=4.0, difficulty=5.0, reps=2, lapses=1), "again", now)
    assert missed_state.reps == 0
    assert missed_state.lapses == 2
    assert missed_state.stability <= 0.5
    assert missed_state.difficulty > 5.0

    good_state = schedule_review(missed_state, "good", now)
    assert good_state.reps == 1
    assert good_state.stability >= 1.0
    assert good_state.next_review_at is not None and good_state.next_review_at > now

    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    created_user_ids: list[UUID] = []

    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        seed_questions(session, only_missing=True)
        session.commit()

    try:
        with TestClient(real_app) as client:
            learner_email = f"cp33_fsrs_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": learner_email, "password": "Cp33FsrsPass123!"})
            assert reg.status_code == 201, reg.text
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            with Session(engine) as session:
                user_row = session.scalar(select(User).where(User.email == learner_email))
                assert user_row is not None
                user_id = user_row.id
                created_user_ids.append(user_id)

            assert client.put(
                "/api/v1/me/profile",
                headers=headers,
                json={
                    "role_id": "ai-product-manager",
                    "level": "beginner",
                    "goal": "FSRS 间隔复习测试",
                    "daily_minutes": 30,
                    "preferences": "",
                },
            ).status_code == 200

            diag = client.post(
                "/api/v1/attempts",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"kind": "diagnostic"},
            )
            assert diag.status_code == 201, diag.text
            diag_id = diag.json()["id"]
            # Wrong answer for ai-pm-pilot-01 (correct is 'd')
            submit_diag = client.post(
                f"/api/v1/attempts/{diag_id}/submit",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={
                    "answers": {
                        "ai-pm-pilot-01": "a",
                        "ai-pm-pilot-02": "a",
                        "ai-pm-pilot-03": "c",
                        "ai-pm-pilot-04": "b",
                        "ai-pm-pilot-05": "d",
                        "ai-pm-pilot-06": "a",
                        "ai-pm-pilot-07": "c",
                        "ai-pm-pilot-08": "b",
                    }
                },
            )
            assert submit_diag.status_code == 200, submit_diag.text

            mistakes_resp = client.get("/api/v1/me/mistakes", headers=headers)
            assert mistakes_resp.status_code == 200
            items = mistakes_resp.json()["items"]
            assert len(items) == 1
            entry = items[0]
            assert entry["question_id"] == "ai-pm-pilot-01"
            assert entry["due_for_review"] is True
            assert entry["lapses"] >= 1
            assert 0.0 <= entry["retrievability"] <= 1.0

            # Marking mistake resolved transitions FSRS to future scheduled review
            patched = client.patch(
                f"/api/v1/me/mistakes/{entry['id']}",
                headers=headers,
                json={"resolved": True},
            )
            assert patched.status_code == 200, patched.text
            pdata = patched.json()
            assert pdata["resolved"] is True
            assert pdata["reps"] >= 1
            assert pdata["stability_days"] >= 1.0
            assert pdata["due_for_review"] is False
            assert pdata["next_review_at"] is not None

            due_empty = client.get("/api/v1/me/mistakes?due_only=true", headers=headers)
            assert due_empty.status_code == 200
            assert due_empty.json()["items"] == []

            # Backdate next_review_at into the past so FSRS marks the resolved item due again
            with Session(engine) as session:
                db_mistake = session.get(MistakeEntry, UUID(entry["id"]))
                assert db_mistake is not None
                db_mistake.last_reviewed_at = now - timedelta(days=5)
                db_mistake.next_review_at = now - timedelta(hours=2)
                session.commit()

            due_again = client.get("/api/v1/me/mistakes?due_only=true", headers=headers)
            assert due_again.status_code == 200
            assert [m["id"] for m in due_again.json()["items"]] == [entry["id"]]
            assert due_again.json()["items"][0]["due_for_review"] is True

            # Phase quiz should prioritize the due FSRS mistake even when resolved=True
            quiz = client.post(
                "/api/v1/attempts",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"kind": "quiz", "skill_id": "ai-pm-requirements-discovery"},
            )
            assert quiz.status_code == 201, quiz.text
            assert any(q["id"] == "ai-pm-pilot-01" for q in quiz.json()["questions"])
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_tutor_three_layer_memory_context_and_role_isolation() -> None:
    from app.main import app as real_app
    from app.models import MistakeEntry
    from app.tutor_api import get_tutor_llm_client, get_tutor_rag_search

    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    created_user_ids: list[UUID] = []
    captured_messages: list[list[dict[str, str]]] = []

    class _RecordingLLM:
        async def chat_stream(self, *, messages, temperature=0.5):  # noqa: ARG002
            captured_messages.append(messages)
            yield "建议先补齐验收阈值 [1]"

    async def _stub_rag(_session, _role_id, _query, limit=5, mode="auto"):  # noqa: ARG001
        return {
            "mode": "lexical",
            "results": [
                {
                    "chunk_id": None,
                    "document_id": None,
                    "source_path": "knowledge/ai-product-manager/requirements-discovery.md",
                    "title": "场景与需求拆解",
                    "heading": "验收标准",
                    "start_line": 12,
                    "snippet": "验收标准应包含可观测指标与阈值。",
                    "text": "验收标准应包含可观测指标与阈值。",
                }
            ],
        }

    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        seed_questions(session, only_missing=True)
        session.commit()

    real_app.dependency_overrides[get_tutor_llm_client] = lambda: _RecordingLLM()
    real_app.dependency_overrides[get_tutor_rag_search] = lambda: _stub_rag

    try:
        with TestClient(real_app) as client:
            learner_email = f"cp33_tutor_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": learner_email, "password": "Cp33TutorPass123!"})
            assert reg.status_code == 201, reg.text
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            with Session(engine) as session:
                user_row = session.scalar(select(User).where(User.email == learner_email))
                assert user_row is not None
                user_id = user_row.id
                created_user_ids.append(user_id)

            assert client.put(
                "/api/v1/me/profile",
                headers=headers,
                json={
                    "role_id": "ai-product-manager",
                    "level": "beginner",
                    "goal": "夯实场景拆解与指标门禁",
                    "daily_minutes": 45,
                    "preferences": "偏好实战案例",
                },
            ).status_code == 200

            diag = client.post(
                "/api/v1/attempts",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"kind": "diagnostic"},
            )
            assert diag.status_code == 201
            diag_id = diag.json()["id"]
            # Miss requirements-discovery questions so mastery=0.0, plan created, mistakes recorded
            submit_diag = client.post(
                f"/api/v1/attempts/{diag_id}/submit",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={
                    "answers": {
                        "ai-pm-pilot-01": "a",
                        "ai-pm-pilot-02": "b",
                        "ai-pm-pilot-03": "c",
                        "ai-pm-pilot-04": "b",
                        "ai-pm-pilot-05": "d",
                        "ai-pm-pilot-06": "b",
                        "ai-pm-pilot-07": "c",
                        "ai-pm-pilot-08": "b",
                    }
                },
            )
            assert submit_diag.status_code == 200

            ctx_resp = client.get("/api/v1/me/tutor-context", headers=headers)
            assert ctx_resp.status_code == 200, ctx_resp.text
            ctx = ctx_resp.json()
            assert ctx["role_id"] == "ai-product-manager"
            assert ctx["due_mistake_count"] >= 2
            assert any(w["skill_id"] == "ai-pm-requirements-discovery" for w in ctx["weak_skills"])
            assert len(ctx["error_focus"]) >= 1
            assert ctx["next_task"] is not None
            assert len(ctx["suggested_prompts"]) == 3
            assert ctx["weak_skills"][0]["skill_name"] in ctx["suggested_prompts"][0]

            # Cross-role check: llm-evaluation-engineer context must not leak ai-product-manager memory
            other_ctx = client.get("/api/v1/me/tutor-context?role_id=llm-evaluation-engineer", headers=headers)
            assert other_ctx.status_code == 200
            other_data = other_ctx.json()
            assert other_data["weak_skills"] == []
            assert other_data["due_mistake_count"] == 0
            assert other_data["error_focus"] == []
            assert other_data["next_task"] is None

            conv_resp = client.post("/api/v1/conversations", headers=headers, json={"role_id": "ai-product-manager"})
            assert conv_resp.status_code == 201
            conv_id = conv_resp.json()["id"]

            msg_resp = client.post(
                f"/api/v1/conversations/{conv_id}/messages",
                headers=headers,
                json={"client_message_id": str(uuid4()), "content": "怎么改善场景拆解薄弱项？"},
            )
            assert msg_resp.status_code == 200
            assert len(captured_messages) == 1
            sys_prompt = captured_messages[0][0]["content"]
            assert "三层学习者记忆" in sys_prompt
            assert "场景与需求拆解" in sys_prompt
            assert ctx["error_focus"][0] in sys_prompt
            assert ctx["next_task"]["title"] in sys_prompt
    finally:
        real_app.dependency_overrides.pop(get_tutor_llm_client, None)
        real_app.dependency_overrides.pop(get_tutor_rag_search, None)
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_third_official_role_diagnostic_knowledge_and_question_bank() -> None:
    from app.main import app as real_app
    from app.models import Role, RoleSkill, Skill

    created_user_ids: list[UUID] = []
    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        seed_questions(session, only_missing=True)
        session.commit()

    try:
        with TestClient(real_app) as client:
            roles_resp = client.get("/api/v1/roles")
            assert roles_resp.status_code == 200
            role_ids = [r["id"] for r in roles_resp.json()]
            assert {"ai-product-manager", "llm-evaluation-engineer", "ai-application-engineer"} <= set(role_ids)

            skills_resp = client.get("/api/v1/roles/ai-application-engineer/skills")
            assert skills_resp.status_code == 200
            skills = skills_resp.json()
            assert [s["id"] for s in skills] == [
                "ai-app-rag-engineering",
                "ai-app-agent-orchestration",
                "ai-app-api-and-streaming",
                "ai-app-observability-security",
            ]

            with Session(engine) as session:
                qb_mcqs = session.scalars(
                    select(Question).where(
                        Question.role_id == "ai-application-engineer",
                        Question.question_type == "mcq",
                        Question.review_status == "approved",
                    )
                ).all()
                qb_cases = session.scalars(
                    select(Question).where(
                        Question.role_id == "ai-application-engineer",
                        Question.question_type == "practical_case",
                        Question.review_status == "approved",
                    )
                ).all()
                assert len(qb_mcqs) >= 12
                assert len(qb_cases) == 4

            search_resp = client.get(
                "/api/v1/roles/ai-application-engineer/knowledge/search",
                params={"q": "Last-Event-ID"},
            )
            assert search_resp.status_code == 200, search_resp.text
            hits = search_resp.json()
            assert len(hits) >= 1
            assert all(hit["source_path"].startswith("knowledge/ai-application-engineer/") for hit in hits)

            email = f"cp39_app_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": email, "password": "Cp39AppPass123!"})
            assert reg.status_code == 201
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            with Session(engine) as session:
                u = session.scalar(select(User).where(User.email == email))
                assert u is not None
                created_user_ids.append(u.id)

            prof = client.put(
                "/api/v1/me/profile",
                headers=headers,
                json={
                    "role_id": "ai-application-engineer",
                    "level": "intermediate",
                    "goal": "掌握混合 RAG、Agent 状态机与 SSE 工程",
                    "daily_minutes": 45,
                    "preferences": "偏好工程实战",
                },
            )
            assert prof.status_code == 200

            diag = client.post(
                "/api/v1/attempts",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"kind": "diagnostic"},
            )
            assert diag.status_code == 201, diag.text
            questions = diag.json()["questions"]
            assert len(questions) == 8
            ans = {q["id"]: "a" for q in questions}
            sub = client.post(
                f"/api/v1/attempts/{diag.json()['id']}/submit",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={"answers": ans},
            )
            assert sub.status_code == 200, sub.text
            assert sub.json()["result"]["plan"]["role_id"] == "ai-application-engineer"
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_custom_role_preview_create_isolation_and_jd_match(monkeypatch) -> None:
    from app import custom_role_api
    from app.llm_client import LLMNotConfiguredError
    from app.main import app as real_app
    from app.models import Role, RoleSkill, Skill

    created_user_ids: list[UUID] = []
    created_role_ids: list[str] = []

    class _MockCustomLLM:
        async def chat_structured(self, messages, **_kwargs):
            user_prompt = messages[-1]["content"]
            if "目标岗位名称：" in user_prompt:
                inferred = "Go 后端开发工程师" if "未填写" in user_prompt else "Java 后端开发工程师"
                return {
                    "role_name": inferred,
                    "summary": "负责高并发微服务、存储调优与线上稳定性保障。",
                    "jd_highlights": ["高并发网关", "MySQL 索引与事务", "Redis 缓存一致性"],
                    "skills": [
                        {"name": "并发编程与运行时", "weight": 1.2, "target_mastery": 0.85, "rationale": "高并发基石"},
                        {"name": "数据库与缓存架构", "weight": 1.1, "target_mastery": 0.8, "rationale": "持久化与热点控制"},
                        {"name": "微服务与 API 治理", "weight": 1.0, "target_mastery": 0.8, "rationale": "熔断限流与幂等"},
                        {"name": "可观测与线上排障", "weight": 0.9, "target_mastery": 0.75, "rationale": "链路追踪与慢查询"},
                    ],
                }
            if "能力项列表：" in user_prompt:
                return {
                    "mcqs": [],
                    "cases": [],
                    "outline_sections": [
                        {"heading": "并发编程与运行时", "content": "聚焦线程池隔离、上下文取消与无锁数据结构。"},
                        {"heading": "数据库与缓存架构", "content": "掌握覆盖索引、行级锁及缓存双删与防击穿策略。"},
                    ],
                }
            return {
                "overall_match_score": 74,
                "summary": "后端核心能力匹配良好，需重点强化高并发数据库锁与限流。",
                "recommended_focus": "并发编程与运行时",
                "skill_gaps": [
                    {
                        "skill_id": "missing-id",
                        "jd_priority": "medium",
                        "matched_points": ["掌握基础 CRUD"],
                        "gap_points": ["补充分布式锁与慢查询治理"],
                    }
                ],
            }

    try:
        with TestClient(real_app) as client:
            email_a = f"cp40_a_{uuid4().hex[:8]}@example.com"
            email_b = f"cp40_b_{uuid4().hex[:8]}@example.com"
            reg_a = client.post("/api/v1/auth/register", json={"email": email_a, "password": "Cp40UserAPass!"})
            reg_b = client.post("/api/v1/auth/register", json={"email": email_b, "password": "Cp40UserBPass!"})
            assert reg_a.status_code == 201 and reg_b.status_code == 201
            headers_a = {"Authorization": f"Bearer {reg_a.json()['access_token']}"}
            headers_b = {"Authorization": f"Bearer {reg_b.json()['access_token']}"}
            with Session(engine) as session:
                for em in (email_a, email_b):
                    u = session.scalar(select(User).where(User.email == em))
                    assert u is not None
                    created_user_ids.append(u.id)

            # 1. Missing LLM key -> 503 llm_not_configured
            def _raise_missing():
                raise LLMNotConfiguredError("missing")

            monkeypatch.setattr(custom_role_api, "_get_llm_client", _raise_missing)
            missing_resp = client.post(
                "/api/v1/me/custom-roles/preview",
                headers=headers_a,
                json={"role_name": "Java 后端开发工程师", "jd_text": ""},
            )
            assert missing_resp.status_code == 503
            assert missing_resp.json()["detail"]["code"] == "llm_not_configured"

            # 2. Preview with JD only & with role_name only
            monkeypatch.setattr(custom_role_api, "_get_llm_client", lambda: _MockCustomLLM())
            jd_only_preview = client.post(
                "/api/v1/me/custom-roles/preview",
                headers=headers_a,
                json={"role_name": "", "jd_text": "负责 Go 微服务、PostgreSQL 与 Redis 高并发接口研发，3 年以上经验。"},
            )
            assert jd_only_preview.status_code == 200, jd_only_preview.text
            assert jd_only_preview.json()["role_name"] == "Go 后端开发工程师"
            assert len(jd_only_preview.json()["skills"]) == 4

            name_only_preview = client.post(
                "/api/v1/me/custom-roles/preview",
                headers=headers_a,
                json={"role_name": "Java 后端开发工程师", "jd_text": ""},
            )
            assert name_only_preview.status_code == 200
            preview_data = name_only_preview.json()

            # Create initial profile for User A first so switch_profile=True updates it
            assert client.put(
                "/api/v1/me/profile",
                headers=headers_a,
                json={
                    "role_id": "ai-application-engineer",
                    "level": "beginner",
                    "goal": "目标冲刺后端岗",
                    "daily_minutes": 40,
                    "preferences": "",
                },
            ).status_code == 200

            # 3. Create custom role with JD text
            create_resp = client.post(
                "/api/v1/me/custom-roles",
                headers=headers_a,
                json={
                    "role_name": preview_data["role_name"],
                    "jd_text": "负责 Java 微服务、MySQL 事务优化与 Redis 缓存高可用建设。",
                    "skills": preview_data["skills"],
                    "switch_profile": True,
                },
            )
            assert create_resp.status_code == 201, create_resp.text
            created = create_resp.json()
            custom_role_id = created["role"]["id"]
            created_role_ids.append(custom_role_id)
            assert created["role"]["is_custom"] is True
            assert created["role"]["source_type"] == "jd_import"
            assert created["switched_profile"] is True
            assert created["question_count"] == 10  # 8 MCQs + 2 practical_cases
            assert created["document_count"] == 1

            # User A sees custom role + can run diagnostic + search custom JD outline
            roles_a = client.get("/api/v1/roles", headers=headers_a).json()
            assert any(r["id"] == custom_role_id and r["is_custom"] is True for r in roles_a)

            diag_a = client.post(
                "/api/v1/attempts",
                headers={**headers_a, "Idempotency-Key": str(uuid4())},
                json={"kind": "diagnostic"},
            )
            assert diag_a.status_code == 201, diag_a.text
            assert len(diag_a.json()["questions"]) == 8

            search_a = client.get(
                f"/api/v1/roles/{custom_role_id}/knowledge/search",
                headers=headers_a,
                params={"q": "线程池"},
            )
            assert search_a.status_code == 200
            assert len(search_a.json()) >= 1
            assert "非官方核对教材" in search_a.json()[0]["text"]

            # 4. Account isolation for User B & Admin filtering
            roles_b = client.get("/api/v1/roles", headers=headers_b).json()
            assert all(r["id"] != custom_role_id for r in roles_b)
            assert client.get(f"/api/v1/roles/{custom_role_id}/skills", headers=headers_b).status_code == 404
            assert (
                client.get(
                    f"/api/v1/roles/{custom_role_id}/knowledge/search",
                    headers=headers_b,
                    params={"q": "线程池"},
                ).status_code
                == 404
            )
            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers_b,
                    json={
                        "role_id": custom_role_id,
                        "level": "beginner",
                        "goal": "越权访问测试",
                        "daily_minutes": 30,
                        "preferences": "",
                    },
                ).status_code
                == 404
            )
            assert (
                client.post(
                    "/api/v1/me/jd-match",
                    headers=headers_b,
                    json={"role_id": custom_role_id, "jd_text": "负责高并发系统设计与分布式缓存治理，三年以上经验。"},
                ).status_code
                == 404
            )

            with Session(engine) as session:
                preexisting_admin_id = session.scalar(
                    select(User.id).where(User.account_role == "admin").limit(1)
                )

            admin_login = client.post(
                "/api/v1/admin/auth/login",
                json={"email": load_settings().admin_email, "password": load_settings().admin_password},
            )
            assert admin_login.status_code == 200
            if preexisting_admin_id is None:
                with Session(engine) as session:
                    boot_admin = session.scalar(select(User).where(User.email == load_settings().admin_email))
                    if boot_admin is not None:
                        created_user_ids.append(boot_admin.id)
            admin_roles = client.get("/api/v1/admin/roles").json()["items"]
            assert all(r["id"] != custom_role_id for r in admin_roles)

            # 5. JD match + apply_replan=true on custom role (and official roles)
            match_resp = client.post(
                "/api/v1/me/jd-match",
                headers=headers_a,
                json={
                    "role_id": custom_role_id,
                    "jd_text": "需要熟练掌握高并发后端架构、MySQL 事务锁排查与分布式限流设计。",
                    "apply_replan": True,
                    "daily_minutes": 50,
                },
            )
            assert match_resp.status_code == 200, match_resp.text
            match_data = match_resp.json()
            assert match_data["overall_match_score"] == 74
            assert len(match_data["skill_gaps"]) == 4
            assert match_data["plan"] is not None
            assert "JD 匹配定向强化" in match_data["plan"]["replan_reason"]

            # 6. Delete active role -> 409; switch away -> 204
            assert client.delete(f"/api/v1/me/custom-roles/{custom_role_id}", headers=headers_a).status_code == 409
            assert client.put(
                "/api/v1/me/profile",
                headers=headers_a,
                json={
                    "role_id": "ai-application-engineer",
                    "level": "beginner",
                    "goal": "切回官方岗位",
                    "daily_minutes": 40,
                    "preferences": "",
                },
            ).status_code == 200
            assert client.delete(f"/api/v1/me/custom-roles/{custom_role_id}", headers=headers_a).status_code == 204
            created_role_ids.remove(custom_role_id)
            assert all(r["id"] != custom_role_id for r in client.get("/api/v1/roles", headers=headers_a).json())
    finally:
        with Session(engine) as session:
            from app.models import (
                Conversation,
                ConversationMessage,
                LearningProfile,
                MasteryChange,
                SkillMastery,
            )

            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
            for rid in created_role_ids:
                conv_ids = select(Conversation.id).where(Conversation.role_id == rid)
                session.execute(
                    delete(ConversationMessage).where(ConversationMessage.conversation_id.in_(conv_ids))
                )
                session.execute(delete(Conversation).where(Conversation.role_id == rid))
                doc_ids = select(Document.id).where(Document.role_id == rid)
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.role_id == rid))
                session.execute(delete(Question).where(Question.role_id == rid))
                session.execute(delete(RoleSkill).where(RoleSkill.role_id == rid))
                session.execute(delete(Skill).where(Skill.id.like(f"{rid}-%")))
                session.execute(delete(Role).where(Role.id == rid))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_cp41_llm_case_admin_review_and_custom_role_isolation(monkeypatch) -> None:
    from app import agent_runtime, custom_role_api
    from app.main import app as real_app
    from app.models import Role, RoleSkill, Skill, SkillMastery

    created_user_ids: list[UUID] = []
    created_role_ids: list[str] = []

    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        seed_questions(session, only_missing=True)
        preexisting_admin_id = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
        admin_row = ensure_bootstrap_admin(session)
        if preexisting_admin_id is None:
            created_user_ids.append(admin_row.id)
        session.commit()

    class _MockCustomLLM:
        async def chat_structured(self, messages, **_kwargs):
            return {
                "mcqs": [],
                "cases": [],
                "outline_sections": [
                    {"heading": "高并发缓存设计", "content": "聚焦多级缓存、热点 Key 打散与延迟双删策略。"}
                ],
            }

    try:
        with TestClient(real_app) as client:
            email_a = f"cp41_a_{uuid4().hex[:8]}@example.com"
            email_b = f"cp41_b_{uuid4().hex[:8]}@example.com"
            reg_a = client.post("/api/v1/auth/register", json={"email": email_a, "password": "Cp41UserAPass!"})
            reg_b = client.post("/api/v1/auth/register", json={"email": email_b, "password": "Cp41UserBPass!"})
            assert reg_a.status_code == 201 and reg_b.status_code == 201
            headers_a = {"Authorization": f"Bearer {reg_a.json()['access_token']}"}
            headers_b = {"Authorization": f"Bearer {reg_b.json()['access_token']}"}
            with Session(engine) as session:
                user_a_id: UUID | None = None
                for em in (email_a, email_b):
                    u = session.scalar(select(User).where(User.email == em))
                    assert u is not None
                    if em == email_a:
                        user_a_id = u.id
                    created_user_ids.append(u.id)
                assert user_a_id is not None
            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers_a,
                    json={
                        "role_id": "ai-product-manager",
                        "level": "intermediate",
                        "goal": "联调 LLM 初评与管理端人工复核",
                        "daily_minutes": 30,
                        "preferences": "",
                    },
                ).status_code
                == 200
            )
            cases_resp = client.get("/api/v1/cases", headers=headers_a)
            assert cases_resp.status_code == 200
            case_item = cases_resp.json()["items"][0]
            att_resp = client.post(
                "/api/v1/attempts",
                headers={**headers_a, "Idempotency-Key": str(uuid4())},
                json={"kind": "practical_case", "question_id": case_item["id"]},
            )
            assert att_resp.status_code == 201, att_resp.text
            attempt_id = att_resp.json()["id"]

            async def _fake_llm_case_grade(*, question, answer_text, rubric):
                breakdown = [
                    {
                        "criterion": row["criterion"],
                        "score": max(1, int(row["max_score"]) - 1),
                        "max_score": int(row["max_score"]),
                        "comment": f"AI 针对「{row['criterion']}」给出初评建议",
                    }
                    for row in rubric
                ]
                return {
                    "rubric_breakdown": breakdown,
                    "total_score": sum(item["score"] for item in breakdown),
                    "max_score": sum(item["max_score"] for item in breakdown),
                    "suggestions": ["补充定量灰度门槛"],
                    "grading_mode": "llm",
                }

            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
            monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
            monkeypatch.setattr(agent_runtime, "grade_practical_case", _fake_llm_case_grade)

            sub_resp = client.post(
                f"/api/v1/attempts/{attempt_id}/submit",
                headers={**headers_a, "Idempotency-Key": str(uuid4())},
                json={"answers": {case_item["id"]: "给出需求拆解、检索验证门槛与人工兜底流程。"}},
            )
            assert sub_resp.status_code == 200, sub_resp.text
            sub_result = sub_resp.json()["result"]
            assert sub_result["grading_mode"] == "llm"
            assert sub_result["mastery_pending"] is False
            assert sub_result["rubric_breakdown"][0]["feedback"].startswith("AI 针对")

            with Session(engine) as session:
                preexisting_admin_id = session.scalar(
                    select(User.id).where(User.account_role == "admin").limit(1)
                )

            admin_login = client.post(
                "/api/v1/admin/auth/login",
                json={"email": load_settings().admin_email, "password": load_settings().admin_password},
            )
            assert admin_login.status_code == 200
            if preexisting_admin_id is None:
                with Session(engine) as session:
                    boot_admin = session.scalar(select(User).where(User.email == load_settings().admin_email))
                    if boot_admin is not None:
                        created_user_ids.append(boot_admin.id)
            admin_roles = client.get("/api/v1/admin/roles").json()["items"]
            apm_role = next(r for r in admin_roles if r["id"] == "ai-product-manager")
            assert apm_role["pending_case_review_count"] >= 1

            pending_list = client.get(
                "/api/v1/admin/case-submissions",
                params={"status": "pending", "role_id": "ai-product-manager"},
            )
            assert pending_list.status_code == 200
            pending_item = next(
                row for row in pending_list.json()["items"] if row["id"] == attempt_id
            )
            assert pending_item["result"]["rubric_breakdown"][0]["feedback"].startswith("AI 针对")

            review_scores = [
                {"score": int(row["max_score"]), "feedback": f"人工复核确认：{row['criterion']}"}
                for row in pending_item["result"]["rubric_breakdown"]
            ]
            reviewed = client.post(
                f"/api/v1/admin/case-submissions/{attempt_id}/review",
                json={"scores": review_scores, "note": "AI 初评准确，人工复核确认通过。"},
            )
            assert reviewed.status_code == 200, reviewed.text
            assert reviewed.json()["result"]["grading_mode"] == "human_reviewed"
            assert reviewed.json()["result"]["mastery_pending"] is False

            with Session(engine) as session:
                mastery_row = session.scalar(
                    select(SkillMastery).where(
                        SkillMastery.user_id == user_a_id,
                        SkillMastery.role_id == "ai-product-manager",
                        SkillMastery.skill_id == case_item["skill_id"],
                    )
                )
                assert mastery_row is not None
                assert mastery_row.sample_count == 1

            # 2. Private custom role auto-embedding + full endpoint & admin isolation
            embedded_doc_ids: list[int] = []

            async def _fake_embed_doc(db_session, doc_id: int, **_kwargs) -> int:
                embedded_doc_ids.append(doc_id)
                return 1

            monkeypatch.setenv("EMBEDDING_API_KEY", "test-emb-key")
            monkeypatch.setattr(custom_role_api, "_get_llm_client", lambda: _MockCustomLLM())
            monkeypatch.setattr(custom_role_api, "embed_document_chunks", _fake_embed_doc)

            create_resp = client.post(
                "/api/v1/me/custom-roles",
                headers=headers_a,
                json={
                    "role_name": "高并发架构师",
                    "jd_text": "负责多级缓存架构与分布式限流治理。",
                    "skills": [
                        {"name": "高并发缓存设计", "weight": 1.1, "target_mastery": 0.85, "rationale": "核心考察"},
                        {"name": "分布式限流治理", "weight": 1.0, "target_mastery": 0.8, "rationale": "稳定性"},
                        {"name": "数据库调优", "weight": 1.0, "target_mastery": 0.8, "rationale": "慢查询"},
                        {"name": "线上排障", "weight": 0.9, "target_mastery": 0.75, "rationale": "可观测"},
                    ],
                    "switch_profile": False,
                },
            )
            assert create_resp.status_code == 201, create_resp.text
            custom_role_id = create_resp.json()["role"]["id"]
            created_role_ids.append(custom_role_id)
            assert len(embedded_doc_ids) == 1

            with Session(engine) as session:
                custom_chunk_id = session.scalar(
                    select(Chunk.id)
                    .join(Document, Document.id == Chunk.document_id)
                    .where(Document.role_id == custom_role_id)
                    .limit(1)
                )
                assert custom_chunk_id is not None

            # User B (without profile) cannot see User A's custom role across any endpoint
            b_cases = client.get("/api/v1/cases", headers=headers_b)
            assert b_cases.status_code == 200
            assert all(item["role_id"] != custom_role_id for item in b_cases.json()["items"])
            assert client.get(f"/api/v1/cases?role_id={custom_role_id}", headers=headers_b).status_code == 404
            assert client.get(f"/api/v1/sources/{custom_chunk_id}", headers=headers_b).status_code == 404
            assert (
                client.get(
                    f"/api/v1/roles/{custom_role_id}/knowledge/search/meta",
                    headers=headers_b,
                    params={"q": "缓存"},
                ).status_code
                == 404
            )
            assert (
                client.get(f"/api/v1/me/tutor-context?role_id={custom_role_id}", headers=headers_b).status_code
                == 404
            )
            assert (
                client.post(
                    "/api/v1/conversations",
                    headers=headers_b,
                    json={"role_id": custom_role_id, "title": "越权探测"},
                ).status_code
                == 404
            )

            # User A (owner) can query source chunk, meta search, and open conversation
            assert client.get(f"/api/v1/sources/{custom_chunk_id}", headers=headers_a).status_code == 200
            assert (
                client.get(
                    f"/api/v1/roles/{custom_role_id}/knowledge/search/meta",
                    headers=headers_a,
                    params={"q": "缓存"},
                ).status_code
                == 200
            )
            assert (
                client.post(
                    "/api/v1/conversations",
                    headers=headers_a,
                    json={"role_id": custom_role_id, "title": "本人学习"},
                ).status_code
                == 201
            )

            # Admin endpoints exclude private custom roles
            admin_docs = client.get("/api/v1/admin/documents").json()["items"]
            admin_questions = client.get("/api/v1/admin/questions").json()["items"]
            assert all(d["role_id"] != custom_role_id for d in admin_docs)
            assert all(q["role_id"] != custom_role_id for q in admin_questions)
    finally:
        with Session(engine) as session:
            from app.models import (
                Conversation,
                ConversationMessage,
                LearningProfile,
                MasteryChange,
            )

            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
            for rid in created_role_ids:
                conv_ids = select(Conversation.id).where(Conversation.role_id == rid)
                session.execute(
                    delete(ConversationMessage).where(ConversationMessage.conversation_id.in_(conv_ids))
                )
                session.execute(delete(Conversation).where(Conversation.role_id == rid))
                doc_ids = select(Document.id).where(Document.role_id == rid)
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.role_id == rid))
                session.execute(delete(Question).where(Question.role_id == rid))
                session.execute(delete(RoleSkill).where(RoleSkill.role_id == rid))
                session.execute(delete(Skill).where(Skill.id.like(f"{rid}-%")))
                session.execute(delete(Role).where(Role.id == rid))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_cp44_cp45_custom_role_self_grading_and_jd_analysis_reuse(monkeypatch) -> None:
    from app import agent_runtime, custom_role_api
    from app.main import app as real_app
    from app.models import (
        Conversation,
        ConversationMessage,
        LearningProfile,
        MasteryChange,
        Role,
        RoleSkill,
        Skill,
        SkillMastery,
    )

    created_user_ids: list[UUID] = []
    created_role_ids: list[str] = []

    with Session(engine) as session:
        seed_roles_with_session(session, only_missing=True)
        seed_questions(session, only_missing=True)
        preexisting_admin_id = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
        admin_row = ensure_bootstrap_admin(session)
        if preexisting_admin_id is None:
            created_user_ids.append(admin_row.id)
        session.commit()

    llm_calls = {"jd_match": 0}

    class _MockCp4445LLM:
        async def chat_structured(self, messages, **_kwargs):
            user_prompt = messages[-1]["content"]
            if "能力项列表：" in user_prompt:
                return {
                    "mcqs": [],
                    "cases": [],
                    "outline_sections": [
                        {"heading": "分布式事务", "content": "掌握 TCC 与可靠消息最终一致性方案。"}
                    ],
                }
            llm_calls["jd_match"] += 1
            return {
                "overall_match_score": 81,
                "summary": "核心能力契合，建议优先强化高并发治理。",
                "recommended_focus": "分布式事务与限流",
                "skill_gaps": [
                    {
                        "skill_id": "missing",
                        "jd_priority": "high",
                        "matched_points": ["掌握基础建模"],
                        "gap_points": ["补充降级与幂等边界"],
                    }
                ],
            }

    try:
        with TestClient(real_app) as client:
            email_a = f"cp44_a_{uuid4().hex[:8]}@example.com"
            email_b = f"cp44_b_{uuid4().hex[:8]}@example.com"
            reg_a = client.post("/api/v1/auth/register", json={"email": email_a, "password": "Cp44UserAPass!"})
            reg_b = client.post("/api/v1/auth/register", json={"email": email_b, "password": "Cp44UserBPass!"})
            assert reg_a.status_code == 201 and reg_b.status_code == 201
            headers_a = {"Authorization": f"Bearer {reg_a.json()['access_token']}"}
            headers_b = {"Authorization": f"Bearer {reg_b.json()['access_token']}"}
            with Session(engine) as session:
                user_a_id: UUID | None = None
                for em in (email_a, email_b):
                    u = session.scalar(select(User).where(User.email == em))
                    assert u is not None
                    if em == email_a:
                        user_a_id = u.id
                    created_user_ids.append(u.id)
                assert user_a_id is not None

            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers_a,
                    json={
                        "role_id": "ai-product-manager",
                        "level": "intermediate",
                        "goal": "验证私有岗位自评与 JD 缓存重排",
                        "daily_minutes": 40,
                        "preferences": "",
                    },
                ).status_code
                == 200
            )

            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
            monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
            monkeypatch.setattr(custom_role_api, "_get_llm_client", lambda: _MockCp4445LLM())

            create_resp = client.post(
                "/api/v1/me/custom-roles",
                headers=headers_a,
                json={
                    "role_name": "私有架构师测试岗",
                    "jd_text": "负责分布式事务、限流熔断与可观测链路设计。",
                    "skills": [
                        {"name": "分布式事务", "weight": 1.2, "target_mastery": 0.85, "rationale": "核心"},
                        {"name": "限流熔断", "weight": 1.0, "target_mastery": 0.8, "rationale": "稳定性"},
                        {"name": "存储调优", "weight": 1.0, "target_mastery": 0.8, "rationale": "索引"},
                        {"name": "可观测性", "weight": 0.9, "target_mastery": 0.75, "rationale": "告警"},
                    ],
                    "switch_profile": True,
                },
            )
            assert create_resp.status_code == 201, create_resp.text
            custom_role_id = create_resp.json()["role"]["id"]
            created_role_ids.append(custom_role_id)

            cases_resp = client.get("/api/v1/cases", headers=headers_a)
            assert cases_resp.status_code == 200
            custom_case = cases_resp.json()["items"][0]

            # 1. Custom role case with AI grading -> custom_llm, mastery updated immediately, excluded from admin
            async def _fake_custom_llm_grade(*, question, answer_text, rubric):
                breakdown = [
                    {
                        "criterion": row["criterion"],
                        "score": int(row["max_score"]),
                        "max_score": int(row["max_score"]),
                        "comment": "AI 评分通过",
                    }
                    for row in rubric
                ]
                return {
                    "rubric_breakdown": breakdown,
                    "total_score": sum(i["score"] for i in breakdown),
                    "max_score": sum(i["max_score"] for i in breakdown),
                    "suggestions": ["保持边界校验习惯"],
                    "grading_mode": "llm",
                }

            monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
            monkeypatch.setattr(agent_runtime, "grade_practical_case", _fake_custom_llm_grade)
            att_llm = client.post(
                "/api/v1/attempts",
                headers={**headers_a, "Idempotency-Key": str(uuid4())},
                json={"kind": "practical_case", "question_id": custom_case["id"]},
            )
            assert att_llm.status_code == 201
            att_llm_id = att_llm.json()["id"]
            sub_llm = client.post(
                f"/api/v1/attempts/{att_llm_id}/submit",
                headers={**headers_a, "Idempotency-Key": str(uuid4())},
                json={"answers": {custom_case["id"]: "采用 TCC + 幂等表 + 死信告警兜底。"}},
            )
            assert sub_llm.status_code == 200, sub_llm.text
            assert sub_llm.json()["result"]["grading_mode"] == "custom_llm"
            assert sub_llm.json()["result"]["mastery_pending"] is False
            assert sub_llm.json()["result"]["plan"] is not None

            # 2. Custom role case when LLM key is absent (rule fallback) -> custom_rule, mastery updated immediately
            monkeypatch.delenv("LLM_API_KEY", raising=False)
            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
            att_rule = client.post(
                "/api/v1/attempts",
                headers={**headers_a, "Idempotency-Key": str(uuid4())},
                json={"kind": "practical_case", "question_id": custom_case["id"]},
            )
            assert att_rule.status_code == 201
            att_rule_id = att_rule.json()["id"]
            sub_rule = client.post(
                f"/api/v1/attempts/{att_rule_id}/submit",
                headers={**headers_a, "Idempotency-Key": str(uuid4())},
                json={"answers": {custom_case["id"]: "补充场景拆解、触发条件与验证阈值指标。"}},
            )
            assert sub_rule.status_code == 200, sub_rule.text
            assert sub_rule.json()["result"]["grading_mode"] == "custom_rule"
            assert sub_rule.json()["result"]["mastery_pending"] is False
            assert sub_rule.json()["result"]["plan"] is not None

            with Session(engine) as session:
                mastery_row = session.scalar(
                    select(SkillMastery).where(
                        SkillMastery.user_id == user_a_id,
                        SkillMastery.role_id == custom_role_id,
                        SkillMastery.skill_id == custom_case["skill_id"],
                    )
                )
                assert mastery_row is not None and mastery_row.sample_count == 2

            admin_login = client.post(
                "/api/v1/admin/auth/login",
                json={"email": load_settings().admin_email, "password": load_settings().admin_password},
            )
            assert admin_login.status_code == 200
            pending_admin = client.get("/api/v1/admin/case-submissions", params={"status": "pending"}).json()["items"]
            assert all(row["id"] not in {att_llm_id, att_rule_id} for row in pending_admin)
            assert (
                client.post(
                    f"/api/v1/admin/case-submissions/{att_rule_id}/review",
                    json={"scores": [{"score": 4, "feedback": "x"}], "note": "x"},
                ).status_code
                == 404
            )

            # 3. CP-45: JD analyze once, replan reuses analysis_id with 0 extra LLM calls; stale JD -> 409
            jd_a = "需要熟练掌握分布式事务、TCC 模式、高并发限流降级与全链路可观测设计，三年以上经验。"
            jd_b = "需要熟练掌握 前端 React 状态管理、Vite 构建优化与 CSS 响应式布局设计，三年以上经验。"
            ana_resp = client.post(
                "/api/v1/me/jd-match",
                headers=headers_a,
                json={"role_id": custom_role_id, "jd_text": jd_a, "apply_replan": False},
            )
            assert ana_resp.status_code == 200, ana_resp.text
            analysis_id = ana_resp.json()["analysis_id"]
            assert analysis_id
            assert llm_calls["jd_match"] == 1

            replan_resp = client.post(
                "/api/v1/me/jd-match",
                headers=headers_a,
                json={
                    "role_id": custom_role_id,
                    "jd_text": jd_a,
                    "apply_replan": True,
                    "daily_minutes": 45,
                    "analysis_id": analysis_id,
                },
            )
            assert replan_resp.status_code == 200, replan_resp.text
            assert replan_resp.json()["analysis_id"] == analysis_id
            assert replan_resp.json()["plan"] is not None
            assert llm_calls["jd_match"] == 1  # No duplicate LLM call

            assert (
                client.post(
                    "/api/v1/me/jd-match",
                    headers=headers_a,
                    json={
                        "role_id": custom_role_id,
                        "jd_text": jd_b,
                        "apply_replan": True,
                        "analysis_id": analysis_id,
                    },
                ).status_code
                == 409
            )
            assert (
                client.post(
                    "/api/v1/me/jd-match",
                    headers=headers_b,
                    json={
                        "role_id": "ai-product-manager",
                        "jd_text": jd_a,
                        "apply_replan": True,
                        "analysis_id": analysis_id,
                    },
                ).status_code
                == 409
            )
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
            for rid in created_role_ids:
                conv_ids = select(Conversation.id).where(Conversation.role_id == rid)
                session.execute(
                    delete(ConversationMessage).where(ConversationMessage.conversation_id.in_(conv_ids))
                )
                session.execute(delete(Conversation).where(Conversation.role_id == rid))
                doc_ids = select(Document.id).where(Document.role_id == rid)
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.role_id == rid))
                session.execute(delete(Question).where(Question.role_id == rid))
                session.execute(delete(RoleSkill).where(RoleSkill.role_id == rid))
                session.execute(delete(Skill).where(Skill.id.like(f"{rid}-%")))
                session.execute(delete(Role).where(Role.id == rid))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_cp46_db_guard_and_non_destructive_seed() -> None:
    from sqlalchemy import create_engine

    from conftest import attach_test_db_guard, is_safe_test_database_name

    for unsafe in (
        "",
        "careerpilot",
        "postgres",
        "template0",
        "template1",
        "prod",
        "production",
        "my_db",
        "latest",
        "contest",
        "careerpilot_latest",
        "careerpilot_contest",
        "attest",
        "testing",
    ):
        assert is_safe_test_database_name(unsafe) is False, f"expected unsafe: {unsafe!r}"
    for safe in ("careerpilot_test", "careerpilot_test_cp47", "careerpilot_test_cp46", "test_db", "test-local"):
        assert is_safe_test_database_name(safe) is True, f"expected safe: {safe!r}"

    # Verify pre-connection interception rejects unsafe DB names before any TCP dial.
    for bad_db in ("latest", "contest"):
        bad_engine = create_engine(
            f"postgresql+psycopg://careerpilot:x@127.0.0.1:1/{bad_db}",
            connect_args={"connect_timeout": 1},
        )
        try:
            attach_test_db_guard(bad_engine)
            with pytest.raises(RuntimeError, match="Refusing to connect pytest to non-test database"):
                with bad_engine.connect():
                    pass
        finally:
            bad_engine.dispose()

    target_id = "qb-ai-pm-req-01"
    with Session(engine) as session:
        original = session.get(Question, target_id)
        assert original is not None
        orig_status = original.review_status
        orig_prompt = original.prompt
        try:
            original.review_status = "rejected"
            original.prompt = "HAND_EDITED_PROMPT_CP46"
            session.commit()

            seed_roles_with_session(session, only_missing=True)
            seed_questions(session, only_missing=True)
            session.commit()

            session.expire_all()
            after = session.get(Question, target_id)
            assert after is not None
            assert after.review_status == "rejected"
            assert after.prompt == "HAND_EDITED_PROMPT_CP46"
        finally:
            row = session.get(Question, target_id)
            if row is not None:
                row.review_status = orig_status
                row.prompt = orig_prompt
                session.commit()


def test_cp50_custom_role_create_idempotency_and_quota_retry(monkeypatch) -> None:
    import asyncio

    import httpx

    from app import custom_role_api
    from app.main import app as real_app
    from app.models import (
        Conversation,
        ConversationMessage,
        LearningProfile,
        MasteryChange,
        Role,
        RoleSkill,
        Skill,
        SkillMastery,
    )

    created_user_ids: list[UUID] = []
    created_role_ids: list[str] = []
    llm_calls = {"create": 0}
    first_call_entered: asyncio.Event | None = None
    release_first_call: asyncio.Event | None = None

    class _CountingSlowCustomLLM:
        async def chat_structured(self, messages, **_kwargs):
            llm_calls["create"] += 1
            if llm_calls["create"] == 1 and first_call_entered is not None and release_first_call is not None:
                first_call_entered.set()
                await asyncio.wait_for(release_first_call.wait(), timeout=5.0)
            return {
                "mcqs": [],
                "cases": [],
                "outline_sections": [
                    {"heading": "幂等建岗", "content": "超时重试复用同一个 Idempotency-Key。"}
                ],
            }

    try:
        with TestClient(real_app) as client:
            email = f"cp50_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": email, "password": "Cp50UserPass!"})
            assert reg.status_code == 201, reg.text
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            with Session(engine) as session:
                u = session.scalar(select(User).where(User.email == email))
                assert u is not None
                created_user_ids.append(u.id)

            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers,
                    json={
                        "role_id": "ai-product-manager",
                        "level": "intermediate",
                        "goal": "验证自定义岗位创建幂等性",
                        "daily_minutes": 30,
                        "preferences": "",
                    },
                ).status_code
                == 200
            )

            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
            monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
            monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
            monkeypatch.setattr(custom_role_api, "_get_llm_client", lambda: _CountingSlowCustomLLM())

            idem_key = str(uuid4())
            base_payload = {
                "role_name": "幂等测试架构师",
                "jd_text": "负责高并发订单系统与幂等性设计。",
                "skills": [
                    {"name": "幂等设计", "weight": 1.2, "target_mastery": 0.85, "rationale": "核心"},
                    {"name": "分布式锁", "weight": 1.0, "target_mastery": 0.8, "rationale": "并发"},
                    {"name": "链路追踪", "weight": 0.9, "target_mastery": 0.75, "rationale": "观测"},
                ],
                "switch_profile": True,
            }

            # 1. Concurrent in-flight retry with the same Idempotency-Key coalesces to 1 LLM call
            async def _run_concurrent_create() -> tuple[httpx.Response, httpx.Response]:
                nonlocal first_call_entered, release_first_call
                first_call_entered = asyncio.Event()
                release_first_call = asyncio.Event()
                transport = httpx.ASGITransport(app=real_app)
                async with httpx.AsyncClient(transport=transport, base_url="http://test") as aclient:
                    t1 = asyncio.create_task(
                        aclient.post(
                            "/api/v1/me/custom-roles",
                            headers={**headers, "Idempotency-Key": idem_key},
                            json=base_payload,
                        )
                    )
                    await asyncio.wait_for(first_call_entered.wait(), timeout=5.0)
                    t2 = asyncio.create_task(
                        aclient.post(
                            "/api/v1/me/custom-roles",
                            headers={**headers, "Idempotency-Key": idem_key},
                            json=base_payload,
                        )
                    )
                    await asyncio.sleep(0.05)
                    release_first_call.set()
                    return await asyncio.gather(t1, t2)

            r1, r2 = asyncio.run(_run_concurrent_create())
            assert r1.status_code == 201, r1.text
            assert r2.status_code == 201, r2.text
            role_id = r1.json()["role"]["id"]
            assert r2.json()["role"]["id"] == role_id
            assert llm_calls["create"] == 1
            created_role_ids.append(role_id)

            # 2. Repeated retry after commit returns same role without extra LLM call
            r3 = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=base_payload,
            )
            assert r3.status_code == 201, r3.text
            assert r3.json()["role"]["id"] == role_id
            assert llm_calls["create"] == 1

            # 3. Same Idempotency-Key with modified payload returns 409
            modified_payload = {**base_payload, "role_name": "改名后的岗位"}
            r_conflict = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=modified_payload,
            )
            assert r_conflict.status_code == 409, r_conflict.text

            # 4. Retry with same Idempotency-Key still succeeds when user is at 5/5 custom role quota
            for idx in range(4):
                extra = client.post(
                    "/api/v1/me/custom-roles",
                    headers={**headers, "Idempotency-Key": str(uuid4())},
                    json={
                        **base_payload,
                        "role_name": f"占位岗位-{idx}",
                        "switch_profile": False,
                    },
                )
                assert extra.status_code == 201, extra.text
                created_role_ids.append(extra.json()["role"]["id"])

            r_over_quota_new = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": str(uuid4())},
                json={**base_payload, "role_name": "超额岗位", "switch_profile": False},
            )
            assert r_over_quota_new.status_code == 409

            r_quota_retry = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=base_payload,
            )
            assert r_quota_retry.status_code == 201, r_quota_retry.text
            assert r_quota_retry.json()["role"]["id"] == role_id
            assert llm_calls["create"] == 5

            with Session(engine) as session:
                all_owned = list(
                    session.scalars(select(Role.id).where(Role.owner_user_id == created_user_ids[0]))
                )
                assert len(all_owned) == 5
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
            for rid in created_role_ids:
                conv_ids = select(Conversation.id).where(Conversation.role_id == rid)
                session.execute(
                    delete(ConversationMessage).where(ConversationMessage.conversation_id.in_(conv_ids))
                )
                session.execute(delete(Conversation).where(Conversation.role_id == rid))
                doc_ids = select(Document.id).where(Document.role_id == rid)
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.role_id == rid))
                session.execute(delete(Question).where(Question.role_id == rid))
                session.execute(delete(RoleSkill).where(RoleSkill.role_id == rid))
                session.execute(delete(Skill).where(Skill.id.like(f"{rid}-%")))
                session.execute(delete(Role).where(Role.id == rid))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_cp51_concurrent_distinct_custom_role_creates_respect_quota(monkeypatch) -> None:
    import asyncio

    import httpx

    from app import custom_role_api
    from app.main import app as real_app
    from app.models import (
        Conversation,
        ConversationMessage,
        LearningProfile,
        MasteryChange,
        Role,
        RoleSkill,
        Skill,
        SkillMastery,
    )

    created_user_ids: list[UUID] = []
    created_role_ids: list[str] = []
    llm_calls = {"count": 0}
    barrier_event: asyncio.Event | None = None
    barrier_entered = 0

    class _BarrierCustomLLM:
        async def chat_structured(self, messages, **_kwargs):
            nonlocal barrier_entered
            llm_calls["count"] += 1
            if barrier_event is not None:
                barrier_entered += 1
                if barrier_entered >= 2:
                    barrier_event.set()
                await asyncio.wait_for(barrier_event.wait(), timeout=5.0)
            return {
                "mcqs": [],
                "cases": [],
                "outline_sections": [
                    {"heading": "并发配额控制", "content": "写入事务内锁定用户行后再核对 5 岗上限。"}
                ],
            }

    try:
        with TestClient(real_app) as client:
            email = f"cp51_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": email, "password": "Cp51UserPass!"})
            assert reg.status_code == 201, reg.text
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            with Session(engine) as session:
                user_row = session.scalar(select(User).where(User.email == email))
                assert user_row is not None
                user_id = user_row.id
                created_user_ids.append(user_id)

            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers,
                    json={
                        "role_id": "ai-product-manager",
                        "level": "intermediate",
                        "goal": "验证并发创建不同岗位不会突破配额上限",
                        "daily_minutes": 30,
                        "preferences": "",
                    },
                ).status_code
                == 200
            )

            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
            monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
            monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
            monkeypatch.setattr(custom_role_api, "_get_llm_client", lambda: _BarrierCustomLLM())

            base_skills = [
                {"name": "并发控制", "weight": 1.2, "target_mastery": 0.85, "rationale": "核心"},
                {"name": "事务隔离", "weight": 1.0, "target_mastery": 0.8, "rationale": "一致性"},
                {"name": "容错治理", "weight": 0.9, "target_mastery": 0.75, "rationale": "稳定"},
            ]

            # Prepare 4 existing custom roles sequentially (barrier_event is None).
            for idx in range(4):
                resp = client.post(
                    "/api/v1/me/custom-roles",
                    headers={**headers, "Idempotency-Key": str(uuid4())},
                    json={
                        "role_name": f"预设岗位-{idx}",
                        "jd_text": f"预设岗位职责-{idx}",
                        "skills": base_skills,
                        "switch_profile": False,
                    },
                )
                assert resp.status_code == 201, resp.text
                created_role_ids.append(resp.json()["role"]["id"])

            key_a = str(uuid4())
            key_b = str(uuid4())
            payload_a = {
                "role_name": "并发岗位-A",
                "jd_text": "并发请求 A 的 JD 描述",
                "skills": base_skills,
                "switch_profile": False,
            }
            payload_b = {
                "role_name": "并发岗位-B",
                "jd_text": "并发请求 B 的 JD 描述",
                "skills": base_skills,
                "switch_profile": False,
            }
            llm_calls["count"] = 0

            async def _fire_two_distinct() -> tuple[httpx.Response, httpx.Response]:
                nonlocal barrier_event, barrier_entered
                barrier_event = asyncio.Event()
                barrier_entered = 0
                transport = httpx.ASGITransport(app=real_app)
                async with httpx.AsyncClient(transport=transport, base_url="http://test") as aclient:
                    ta = asyncio.create_task(
                        aclient.post(
                            "/api/v1/me/custom-roles",
                            headers={**headers, "Idempotency-Key": key_a},
                            json=payload_a,
                        )
                    )
                    tb = asyncio.create_task(
                        aclient.post(
                            "/api/v1/me/custom-roles",
                            headers={**headers, "Idempotency-Key": key_b},
                            json=payload_b,
                        )
                    )
                    return await asyncio.gather(ta, tb)

            ra, rb = asyncio.run(_fire_two_distinct())
            barrier_event = None
            assert llm_calls["count"] == 2
            assert {ra.status_code, rb.status_code} == {201, 409}, (ra.status_code, rb.status_code, ra.text, rb.text)

            if ra.status_code == 201:
                winner_resp, winner_key, winner_payload = ra, key_a, payload_a
            else:
                winner_resp, winner_key, winner_payload = rb, key_b, payload_b
            winner_role_id = winner_resp.json()["role"]["id"]
            created_role_ids.append(winner_role_id)

            with Session(engine) as session:
                owned_ids = list(session.scalars(select(Role.id).where(Role.owner_user_id == user_id)))
                assert len(owned_ids) == 5, owned_ids

            # Replaying the winning request with the same Idempotency-Key still returns 201 and same role.id.
            replay = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": winner_key},
                json=winner_payload,
            )
            assert replay.status_code == 201, replay.text
            assert replay.json()["role"]["id"] == winner_role_id
            assert llm_calls["count"] == 2
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
            for rid in created_role_ids:
                conv_ids = select(Conversation.id).where(Conversation.role_id == rid)
                session.execute(
                    delete(ConversationMessage).where(ConversationMessage.conversation_id.in_(conv_ids))
                )
                session.execute(delete(Conversation).where(Conversation.role_id == rid))
                doc_ids = select(Document.id).where(Document.role_id == rid)
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.role_id == rid))
                session.execute(delete(Question).where(Question.role_id == rid))
                session.execute(delete(RoleSkill).where(RoleSkill.role_id == rid))
                session.execute(delete(Skill).where(Skill.id.like(f"{rid}-%")))
                session.execute(delete(Role).where(Role.id == rid))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_cp54_custom_role_idempotency_survives_cache_eviction(monkeypatch) -> None:
    from app import custom_role_api
    from app.main import app as real_app
    from app.models import (
        Conversation,
        ConversationMessage,
        LearningProfile,
        MasteryChange,
        Role,
        RoleSkill,
        Skill,
        SkillMastery,
    )

    created_user_ids: list[UUID] = []
    created_role_ids: list[str] = []
    llm_calls = {"count": 0}

    class _CountingCustomLLM:
        async def chat_structured(self, messages, **_kwargs):
            llm_calls["count"] += 1
            return {
                "mcqs": [],
                "cases": [],
                "outline_sections": [
                    {"heading": "持久化幂等摘要", "content": "缓存失效后仍应通过数据库摘要拦截冲突。"}
                ],
            }

    try:
        with TestClient(real_app) as client:
            email = f"cp54_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": email, "password": "Cp54UserPass!"})
            assert reg.status_code == 201, reg.text
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            with Session(engine) as session:
                user_row = session.scalar(select(User).where(User.email == email))
                assert user_row is not None
                user_id = user_row.id
                created_user_ids.append(user_id)

            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers,
                    json={
                        "role_id": "ai-product-manager",
                        "level": "intermediate",
                        "goal": "验证缓存失效后幂等冲突校验",
                        "daily_minutes": 30,
                        "preferences": "",
                    },
                ).status_code
                == 200
            )

            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
            monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
            monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
            monkeypatch.setattr(custom_role_api, "_get_llm_client", lambda: _CountingCustomLLM())

            idem_key = str(uuid4())
            base_skills = [
                {"name": "幂等持久化", "weight": 1.2, "target_mastery": 0.85, "rationale": "原始理由"},
                {"name": "事务一致", "weight": 1.0, "target_mastery": 0.8, "rationale": "一致性"},
                {"name": "异常兜底", "weight": 0.9, "target_mastery": 0.75, "rationale": "稳定性"},
            ]
            base_payload = {
                "role_name": "冷缓存幂等测试岗",
                "jd_text": "验证服务端重启或缓存淘汰后的幂等冲突检测。",
                "skills": base_skills,
                "switch_profile": True,
            }

            created = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=base_payload,
            )
            assert created.status_code == 201, created.text
            role_id = created.json()["role"]["id"]
            created_role_ids.append(role_id)
            assert llm_calls["count"] == 1

            with Session(engine) as session:
                persisted_role = session.get(Role, role_id)
                assert persisted_role is not None
                assert persisted_role.create_request_digest is not None
                assert len(persisted_role.create_request_digest) == 64

            # 1. Exact original payload replay (no in-memory result cache) returns 201 with same role.id and 0 extra LLM calls
            replay = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=base_payload,
            )
            assert replay.status_code == 201, replay.text
            assert replay.json()["role"]["id"] == role_id
            assert replay.json()["switched_profile"] is True
            assert llm_calls["count"] == 1

            # 2. Changing only switch_profile after cache clear returns 409
            switch_diff = {**base_payload, "switch_profile": False}
            switch_conflict = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=switch_diff,
            )
            assert switch_conflict.status_code == 409, switch_conflict.text
            assert switch_conflict.json()["detail"]["code"] == "idempotency_conflict"

            # 3. Changing only skill rationale after cache clear returns 409
            rationale_diff = {
                **base_payload,
                "skills": [
                    {**base_skills[0], "rationale": "修改后的理由"},
                    base_skills[1],
                    base_skills[2],
                ],
            }
            rationale_conflict = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=rationale_diff,
            )
            assert rationale_conflict.status_code == 409, rationale_conflict.text
            assert rationale_conflict.json()["detail"]["code"] == "idempotency_conflict"

            # 4. Legacy row without create_request_digest fails closed with 409 after cache clear
            with Session(engine) as session:
                legacy_role = session.get(Role, role_id)
                assert legacy_role is not None
                saved_digest = legacy_role.create_request_digest
                legacy_role.create_request_digest = None
                session.commit()
            try:
                legacy_resp = client.post(
                    "/api/v1/me/custom-roles",
                    headers={**headers, "Idempotency-Key": idem_key},
                    json=base_payload,
                )
                assert legacy_resp.status_code == 409, legacy_resp.text
                assert legacy_resp.json()["detail"]["code"] == "idempotency_conflict"
            finally:
                with Session(engine) as session:
                    legacy_role = session.get(Role, role_id)
                    if legacy_role is not None:
                        legacy_role.create_request_digest = saved_digest
                        session.commit()

            # Confirm zero duplicate roles created
            with Session(engine) as session:
                owned_ids = list(session.scalars(select(Role.id).where(Role.owner_user_id == user_id)))
                assert owned_ids == [role_id]
                assert llm_calls["count"] == 1
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
            for rid in created_role_ids:
                conv_ids = select(Conversation.id).where(Conversation.role_id == rid)
                session.execute(
                    delete(ConversationMessage).where(ConversationMessage.conversation_id.in_(conv_ids))
                )
                session.execute(delete(Conversation).where(Conversation.role_id == rid))
                doc_ids = select(Document.id).where(Document.role_id == rid)
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.role_id == rid))
                session.execute(delete(Question).where(Question.role_id == rid))
                session.execute(delete(RoleSkill).where(RoleSkill.role_id == rid))
                session.execute(delete(Skill).where(Skill.id.like(f"{rid}-%")))
                session.execute(delete(Role).where(Role.id == rid))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_cp55_custom_role_precision_consistency_and_jd_409_codes(monkeypatch) -> None:
    from app import custom_role_api
    from app.main import app as real_app
    from app.models import (
        Conversation,
        ConversationMessage,
        LearningProfile,
        MasteryChange,
        Role,
        RoleSkill,
        Skill,
        SkillMastery,
    )

    created_user_ids: list[UUID] = []
    created_role_ids: list[str] = []
    captured_prompts: list[str] = []

    class _PrecisionMockLLM:
        async def chat_structured(self, messages, **_kwargs):
            captured_prompts.append(messages[-1]["content"])
            return {
                "mcqs": [],
                "cases": [],
                "outline_sections": [
                    {"heading": "精度统一验证", "content": "权重与目标掌握度统一两位小数。"}
                ],
            }

    try:
        with TestClient(real_app) as client:
            email = f"cp55_{uuid4().hex[:8]}@example.com"
            reg = client.post("/api/v1/auth/register", json={"email": email, "password": "Cp55UserPass!"})
            assert reg.status_code == 201, reg.text
            headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
            with Session(engine) as session:
                u = session.scalar(select(User).where(User.email == email))
                assert u is not None
                created_user_ids.append(u.id)

            assert (
                client.put(
                    "/api/v1/me/profile",
                    headers=headers,
                    json={
                        "role_id": "ai-product-manager",
                        "level": "intermediate",
                        "goal": "验证三位小数精度一致与 JD 409 错误码",
                        "daily_minutes": 30,
                        "preferences": "",
                    },
                ).status_code
                == 200
            )

            monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "0")
            monkeypatch.setenv("LLM_API_KEY", "test-llm-key")
            monkeypatch.delenv("EMBEDDING_API_KEY", raising=False)
            monkeypatch.setattr(custom_role_api, "_get_llm_client", lambda: _PrecisionMockLLM())

            idem_key = str(uuid4())
            payload = {
                "role_name": "精度一致性测试岗",
                "jd_text": "验证 weight=1.234 与 target_mastery=0.856 统一量化为两位小数。",
                "skills": [
                    {"name": "数值精度", "weight": 1.234, "target_mastery": 0.856, "rationale": "边界测试"},
                    {"name": "一致性校验", "weight": 1.0, "target_mastery": 0.8, "rationale": "常规"},
                    {"name": "错误码区分", "weight": 0.9, "target_mastery": 0.75, "rationale": "常规"},
                ],
                "switch_profile": False,
            }

            first = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=payload,
            )
            assert first.status_code == 201, first.text
            role_id = first.json()["role"]["id"]
            created_role_ids.append(role_id)
            assert len(captured_prompts) == 1
            skills_prompt_section = captured_prompts[0].split("<jd_text>", 1)[0]
            assert "1.234" not in skills_prompt_section
            assert "1.23" in skills_prompt_section
            assert "0.86" in skills_prompt_section

            first_skill = first.json()["skills"][0]
            assert first_skill["weight"] == 1.23
            assert first_skill["target_mastery"] == 0.86

            replay = client.post(
                "/api/v1/me/custom-roles",
                headers={**headers, "Idempotency-Key": idem_key},
                json=payload,
            )
            assert replay.status_code == 201, replay.text
            assert replay.json()["role"]["id"] == role_id
            replay_skill = replay.json()["skills"][0]
            assert replay_skill["weight"] == 1.23
            assert replay_skill["target_mastery"] == 0.86
            assert len(captured_prompts) == 1

            with Session(engine) as session:
                db_row = session.execute(
                    select(RoleSkill, Skill)
                    .join(Skill, Skill.id == RoleSkill.skill_id)
                    .where(RoleSkill.role_id == role_id, Skill.name == "数值精度")
                ).one()
                assert float(db_row[0].weight) == 1.23
                assert float(db_row[0].target_mastery) == 0.86

            # Stale analysis_id returns structured 409 jd_analysis_expired
            expired = client.post(
                "/api/v1/me/jd-match",
                headers=headers,
                json={
                    "role_id": "ai-product-manager",
                    "jd_text": "需要熟悉需求拆解、RAG 评估、指标体系设计与上线风险管理。",
                    "apply_replan": True,
                    "analysis_id": "expired-analysis-id",
                },
            )
            assert expired.status_code == 409, expired.text
            assert expired.json()["detail"]["code"] == "jd_analysis_expired"
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
            for rid in created_role_ids:
                conv_ids = select(Conversation.id).where(Conversation.role_id == rid)
                session.execute(
                    delete(ConversationMessage).where(ConversationMessage.conversation_id.in_(conv_ids))
                )
                session.execute(delete(Conversation).where(Conversation.role_id == rid))
                doc_ids = select(Document.id).where(Document.role_id == rid)
                session.execute(delete(Chunk).where(Chunk.document_id.in_(doc_ids)))
                session.execute(delete(Document).where(Document.role_id == rid))
                session.execute(delete(Question).where(Question.role_id == rid))
                session.execute(delete(RoleSkill).where(RoleSkill.role_id == rid))
                session.execute(delete(Skill).where(Skill.id.like(f"{rid}-%")))
                session.execute(delete(Role).where(Role.id == rid))
            if created_user_ids:
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()



def test_cp59_jd_replan_idempotency_concurrency_and_late_retry_safety(
    isolated_test_db, monkeypatch
) -> None:
    """Verify CP-59: JD replan deduplicates retries (seq & concurrent) and late retries never overwrite newer plans."""
    from concurrent.futures import ThreadPoolExecutor
    from threading import Barrier

    from app import custom_role_api
    from app.models import LearningProfile, MasteryChange, SkillMastery
    from app.plan_api import recalculate_plan

    app = FastAPI(title="CP-59 Test")
    app.include_router(learner_router)
    app.include_router(diagnostic_router)
    app.include_router(plan_router)
    app.include_router(custom_role_api.router)

    llm_calls = {"count": 0}

    async def _fake_llm_json(messages, *, temperature=0.2, max_tokens=2000):
        llm_calls["count"] += 1
        return {
            "overall_match_score": 78,
            "summary": "重点考察评测体系与风险治理",
            "recommended_focus": "评测体系",
            "skill_gaps": [
                {
                    "skill_id": "ai-pm-eval",
                    "jd_priority": "high",
                    "matched_points": ["了解基础指标"],
                    "gap_points": ["缺离线回归方案"],
                }
            ],
        }

    monkeypatch.setattr(custom_role_api, "_call_llm_json", _fake_llm_json)

    created_user_ids: list[UUID] = []
    client = TestClient(app)
    try:
        email = f"cp59-{uuid4().hex[:8]}@example.com"
        reg = client.post(
            "/api/v1/auth/register",
            json={"email": email, "password": "Password123!"},
        )
        assert reg.status_code == 201, reg.text
        token = reg.json()["access_token"]
        with Session(engine) as session:
            user_id = session.scalar(select(User.id).where(User.email == email))
            assert user_id is not None
            created_user_ids.append(user_id)
        headers = {"Authorization": f"Bearer {token}"}
        me = client.get("/api/v1/me/profile", headers=headers)
        assert me.status_code == 200
        save_profile = client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={
                "role_id": "ai-product-manager",
                "level": "intermediate",
                "goal": "掌握 AI 产品评测与上线规划",
                "daily_minutes": 45,
                "preferences": "实战优先",
            },
        )
        assert save_profile.status_code == 200, save_profile.text
        with Session(engine) as session:
            # Seed plan v1 so JD replan creates v2+
            recalculate_plan(session, user_id, "ai-product-manager", 45, reason="初始基线计划")
            session.commit()

        jd_text = "岗位职责：负责企业级 AI 产品需求拆解、RAG 评估体系搭建、上线指标监控与风险治理。"
        ana_resp = client.post(
            "/api/v1/me/jd-match",
            headers=headers,
            json={"role_id": "ai-product-manager", "jd_text": jd_text, "apply_replan": False},
        )
        assert ana_resp.status_code == 200, ana_resp.text
        analysis_id = ana_resp.json()["analysis_id"]
        assert llm_calls["count"] == 1

        # 1. Sequential duplicate retry with same Idempotency-Key=K1 returns exact same plan version
        key1 = f"cp59-k1-{uuid4().hex[:8]}"
        r1 = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key1},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 45,
                "analysis_id": analysis_id,
            },
        )
        assert r1.status_code == 200, r1.text
        p1 = r1.json()["plan"]
        assert p1["version"] == 2
        assert llm_calls["count"] == 1

        r1_retry = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key1},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 45,
                "analysis_id": analysis_id,
            },
        )
        assert r1_retry.status_code == 200, r1_retry.text
        assert r1_retry.json()["plan"]["id"] == p1["id"]
        assert r1_retry.json()["plan"]["version"] == 2
        assert llm_calls["count"] == 1

        # 2. Same Idempotency-Key with modified payload returns 409 idempotency_conflict
        r1_conflict = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key1},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 60,
                "analysis_id": analysis_id,
            },
        )
        assert r1_conflict.status_code == 409, r1_conflict.text
        assert r1_conflict.json()["detail"]["code"] == "idempotency_conflict"

        # 3. Concurrent retry with same Idempotency-Key=K2 produces only one new plan version (v3)
        key2 = f"cp59-k2-{uuid4().hex[:8]}"
        barrier = Barrier(2)

        def _send_concurrent():
            with TestClient(app) as c:
                barrier.wait(timeout=5)
                return c.post(
                    "/api/v1/me/jd-match",
                    headers={**headers, "Idempotency-Key": key2},
                    json={
                        "role_id": "ai-product-manager",
                        "jd_text": jd_text,
                        "apply_replan": True,
                        "daily_minutes": 45,
                        "analysis_id": analysis_id,
                    },
                )

        with ThreadPoolExecutor(max_workers=2) as pool:
            f1 = pool.submit(_send_concurrent)
            f2 = pool.submit(_send_concurrent)
            cr1, cr2 = f1.result(), f2.result()
        assert cr1.status_code == 200, cr1.text
        assert cr2.status_code == 200, cr2.text
        assert cr1.json()["plan"]["id"] == cr2.json()["plan"]["id"]
        assert cr1.json()["plan"]["version"] == 3
        assert cr2.json()["plan"]["version"] == 3

        # 4. Intentional fresh replan with K3 reuses analysis_id and creates v4 (active, 60 min)
        key3 = f"cp59-k3-{uuid4().hex[:8]}"
        r3 = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key3},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 60,
                "analysis_id": analysis_id,
            },
        )
        assert r3.status_code == 200, r3.text
        p3 = r3.json()["plan"]
        assert p3["version"] == 4
        assert p3["daily_minutes"] == 60
        assert llm_calls["count"] == 1

        # 5. Late-arriving retry of K1 returns v2 snapshot but NEVER replaces active v4 plan
        r1_late = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key1},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 45,
                "analysis_id": analysis_id,
            },
        )
        assert r1_late.status_code == 200, r1_late.text
        assert r1_late.json()["plan"]["id"] == p1["id"]
        assert r1_late.json()["plan"]["version"] == 2

        current = client.get("/api/v1/plans/current", headers=headers)
        assert current.status_code == 200, current.text
        cur_plan = current.json()["plan"]
        assert cur_plan["id"] == p3["id"]
        assert cur_plan["version"] == 4
        assert cur_plan["daily_minutes"] == 60

        with Session(engine) as session:
            all_plans = list(
                session.scalars(
                    select(TrainingPlan)
                    .where(TrainingPlan.user_id == user_id)
                    .order_by(TrainingPlan.version.asc())
                )
            )
            assert [p.version for p in all_plans] == [1, 2, 3, 4]
            assert [p.version for p in all_plans if p.active] == [4]
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()



def test_cp60_jd_replan_cold_cache_and_no_analysis_id_idempotency(
    isolated_test_db, monkeypatch
) -> None:
    """Verify CP-60: committed JD replan retries survive analysis cache eviction and omit-analysis_id retries skip LLM."""
    from app import custom_role_api
    from app.models import LearningProfile, MasteryChange, SkillMastery
    from app.plan_api import recalculate_plan

    app = FastAPI(title="CP-60 Test")
    app.include_router(learner_router)
    app.include_router(diagnostic_router)
    app.include_router(plan_router)
    app.include_router(custom_role_api.router)

    llm_calls = {"count": 0}

    async def _fake_llm_json(messages, *, temperature=0.2, max_tokens=2000):
        llm_calls["count"] += 1
        return {
            "overall_match_score": 81,
            "summary": "重点考察评测体系",
            "recommended_focus": "评测体系",
            "skill_gaps": [
                {
                    "skill_id": "ai-pm-eval",
                    "jd_priority": "high",
                    "matched_points": ["掌握基础评测"],
                    "gap_points": ["缺回归门禁设计"],
                }
            ],
        }

    monkeypatch.setattr(custom_role_api, "_call_llm_json", _fake_llm_json)

    created_user_ids: list[UUID] = []
    client = TestClient(app)
    try:
        email = f"cp60-{uuid4().hex[:8]}@example.com"
        reg = client.post(
            "/api/v1/auth/register",
            json={"email": email, "password": "Password123!"},
        )
        assert reg.status_code == 201, reg.text
        token = reg.json()["access_token"]
        with Session(engine) as session:
            user_id = session.scalar(select(User.id).where(User.email == email))
            assert user_id is not None
            created_user_ids.append(user_id)
        headers = {"Authorization": f"Bearer {token}"}
        save_profile = client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={
                "role_id": "ai-product-manager",
                "level": "intermediate",
                "goal": "强化 AI 评测与上线指标",
                "daily_minutes": 45,
                "preferences": "实战优先",
            },
        )
        assert save_profile.status_code == 200, save_profile.text
        with Session(engine) as session:
            recalculate_plan(session, user_id, "ai-product-manager", 45, reason="基线计划")
            session.commit()

        jd_text = "岗位职责：负责大模型应用评估体系设计、指标回归门禁与线上风险监测。"
        ana_resp = client.post(
            "/api/v1/me/jd-match",
            headers=headers,
            json={"role_id": "ai-product-manager", "jd_text": jd_text, "apply_replan": False},
        )
        assert ana_resp.status_code == 200, ana_resp.text
        analysis_id = ana_resp.json()["analysis_id"]
        assert llm_calls["count"] == 1

        # Commit K1 (v2) then clear analysis cache completely
        key1 = f"cp60-k1-{uuid4().hex[:8]}"
        r1 = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key1},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 45,
                "analysis_id": analysis_id,
            },
        )
        assert r1.status_code == 200, r1.text
        p1 = r1.json()["plan"]
        assert p1["version"] == 2
        assert llm_calls["count"] == 1

        # Commit a newer plan v3 (active) to ensure late cold-cache replay of K1 never reactivates v2
        key2 = f"cp60-k2-{uuid4().hex[:8]}"
        r2 = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key2},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 60,
                "analysis_id": analysis_id,
            },
        )
        assert r2.status_code == 200, r2.text
        p2 = r2.json()["plan"]
        assert p2["version"] == 3

        with custom_role_api._JD_CACHE_LOCK:
            custom_role_api._JD_ANALYSIS_CACHE.clear()

        # 1. Cold-cache replay of committed K1 returns 200 with original v2 plan and keeps v3 active
        r1_cold = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key1},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 45,
                "analysis_id": analysis_id,
            },
        )
        assert r1_cold.status_code == 200, r1_cold.text
        assert r1_cold.json()["plan"]["id"] == p1["id"]
        assert r1_cold.json()["plan"]["version"] == 2
        assert r1_cold.json()["recommended_focus"] == "评测体系"
        assert llm_calls["count"] == 1
        cur = client.get("/api/v1/plans/current", headers=headers)
        assert cur.status_code == 200
        assert cur.json()["plan"]["id"] == p2["id"]
        assert cur.json()["plan"]["version"] == 3

        # 2. Cold-cache replay of committed K1 with modified params returns 409 idempotency_conflict
        r1_conflict = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key1},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 90,
                "analysis_id": analysis_id,
            },
        )
        assert r1_conflict.status_code == 409, r1_conflict.text
        assert r1_conflict.json()["detail"]["code"] == "idempotency_conflict"
        assert llm_calls["count"] == 1

        # 3. Cold-cache request with uncommitted key and stale analysis_id returns 409 jd_analysis_expired
        r_stale = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": f"cp60-uncommitted-{uuid4().hex[:8]}"},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 45,
                "analysis_id": analysis_id,
            },
        )
        assert r_stale.status_code == 409, r_stale.text
        assert r_stale.json()["detail"]["code"] == "jd_analysis_expired"
        assert llm_calls["count"] == 1

        # 4. Omitted analysis_id + apply_replan=True + same Idempotency-Key calls LLM once and replays without LLM
        key_no_ana = f"cp60-noana-{uuid4().hex[:8]}"
        r_no_ana_1 = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key_no_ana},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 50,
            },
        )
        assert r_no_ana_1.status_code == 200, r_no_ana_1.text
        p_no_ana = r_no_ana_1.json()["plan"]
        assert p_no_ana["version"] == 4
        assert llm_calls["count"] == 2

        r_no_ana_2 = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key_no_ana},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 50,
            },
        )
        assert r_no_ana_2.status_code == 200, r_no_ana_2.text
        assert r_no_ana_2.json()["plan"]["id"] == p_no_ana["id"]
        assert r_no_ana_2.json()["plan"]["version"] == 4
        assert llm_calls["count"] == 2

        r_no_ana_conflict = client.post(
            "/api/v1/me/jd-match",
            headers={**headers, "Idempotency-Key": key_no_ana},
            json={
                "role_id": "ai-product-manager",
                "jd_text": jd_text,
                "apply_replan": True,
                "daily_minutes": 75,
            },
        )
        assert r_no_ana_conflict.status_code == 409, r_no_ana_conflict.text
        assert r_no_ana_conflict.json()["detail"]["code"] == "idempotency_conflict"
        assert llm_calls["count"] == 2

        with Session(engine) as session:
            all_plans = list(
                session.scalars(
                    select(TrainingPlan)
                    .where(TrainingPlan.user_id == user_id)
                    .order_by(TrainingPlan.version.asc())
                )
            )
            assert [p.version for p in all_plans] == [1, 2, 3, 4]
            assert [p.version for p in all_plans if p.active] == [4]
    finally:
        with Session(engine) as session:
            if created_user_ids:
                session.execute(delete(LearningProfile).where(LearningProfile.user_id.in_(created_user_ids)))
                session.execute(delete(MistakeEntry).where(MistakeEntry.user_id.in_(created_user_ids)))
                plan_ids = select(TrainingPlan.id).where(TrainingPlan.user_id.in_(created_user_ids))
                session.execute(delete(TrainingTask).where(TrainingTask.plan_id.in_(plan_ids)))
                session.execute(delete(TrainingPlan).where(TrainingPlan.user_id.in_(created_user_ids)))
                session.execute(delete(MasteryChange).where(MasteryChange.user_id.in_(created_user_ids)))
                session.execute(delete(SkillMastery).where(SkillMastery.user_id.in_(created_user_ids)))
                session.execute(delete(DiagnosticAttempt).where(DiagnosticAttempt.user_id.in_(created_user_ids)))
                session.execute(delete(User).where(User.id.in_(created_user_ids)))
            session.commit()


def test_account_nickname_and_password_rotation() -> None:
    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    learner_api.window_ends = 0.0
    app = FastAPI()
    app.include_router(learner_router)
    client = TestClient(app)

    tag = uuid4().hex[:8]
    email_default = f"acct-def-{tag}@example.com"
    email_named = f"acct-named-{tag}@example.com"
    old_pwd = "InitialStrongPass123!"
    new_pwd = "RotatedStrongPass456!"
    created_emails = [email_default, email_named]

    try:
        # 1. Register without display_name -> defaults to email prefix
        r1 = client.post("/api/v1/auth/register", json={"email": email_default, "password": old_pwd})
        assert r1.status_code == 201, r1.text
        tok1 = r1.json()["access_token"]
        me1 = client.get("/api/v1/me/account", headers={"Authorization": f"Bearer {tok1}"})
        assert me1.status_code == 200, me1.text
        assert me1.json()["email"] == email_default
        assert me1.json()["display_name"] == email_default.split("@", 1)[0]

        # 2. Register with explicit display_name
        r2 = client.post(
            "/api/v1/auth/register",
            json={"email": email_named, "password": old_pwd, "display_name": "  航行员小陈  "},
        )
        assert r2.status_code == 201, r2.text
        tok2a = r2.json()["access_token"]
        me2 = client.get("/api/v1/me/account", headers={"Authorization": f"Bearer {tok2a}"})
        assert me2.status_code == 200, me2.text
        assert me2.json()["display_name"] == "航行员小陈"

        # 3. Update nickname + blank validation
        bad_name = client.patch(
            "/api/v1/me/account",
            headers={"Authorization": f"Bearer {tok2a}"},
            json={"display_name": "   "},
        )
        assert bad_name.status_code == 422, bad_name.text
        ok_name = client.patch(
            "/api/v1/me/account",
            headers={"Authorization": f"Bearer {tok2a}"},
            json={"display_name": "小陈 PM"},
        )
        assert ok_name.status_code == 200, ok_name.text
        assert ok_name.json()["display_name"] == "小陈 PM"

        # 4. Create a second active session for email_named
        r2b = client.post("/api/v1/auth/login", json={"email": email_named, "password": old_pwd})
        assert r2b.status_code == 200, r2b.text
        tok2b = r2b.json()["access_token"]

        # 5. Password change validation: wrong current & same password
        wrong_cur = client.post(
            "/api/v1/me/password",
            headers={"Authorization": f"Bearer {tok2a}"},
            json={"current_password": "WrongPassword999!", "new_password": new_pwd},
        )
        assert wrong_cur.status_code == 401, wrong_cur.text
        same_pwd = client.post(
            "/api/v1/me/password",
            headers={"Authorization": f"Bearer {tok2a}"},
            json={"current_password": old_pwd, "new_password": old_pwd},
        )
        assert same_pwd.status_code == 422, same_pwd.text

        # 6. Valid password change rotates token & revokes all prior sessions
        changed = client.post(
            "/api/v1/me/password",
            headers={"Authorization": f"Bearer {tok2a}"},
            json={"current_password": old_pwd, "new_password": new_pwd},
        )
        assert changed.status_code == 200, changed.text
        body = changed.json()
        tok2_new = body["access_token"]
        assert body["revoked_sessions"] >= 2
        assert tok2_new not in (tok2a, tok2b)

        # Old sessions must immediately fail with 401
        assert client.get("/api/v1/me/account", headers={"Authorization": f"Bearer {tok2a}"}).status_code == 401
        assert client.get("/api/v1/me/account", headers={"Authorization": f"Bearer {tok2b}"}).status_code == 401
        # New session works immediately
        me_after = client.get("/api/v1/me/account", headers={"Authorization": f"Bearer {tok2_new}"})
        assert me_after.status_code == 200, me_after.text
        assert me_after.json()["display_name"] == "小陈 PM"
        # Old password rejected, new password accepted
        assert client.post("/api/v1/auth/login", json={"email": email_named, "password": old_pwd}).status_code == 401
        assert client.post("/api/v1/auth/login", json={"email": email_named, "password": new_pwd}).status_code == 200
    finally:
        with Session(engine) as session:
            session.execute(delete(User).where(User.email.in_(created_emails)))
            session.commit()


def test_cp66_run_review_guard_and_rejected_sse_stream() -> None:
    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    learner_api.window_ends = 0.0
    app = FastAPI()
    app.include_router(learner_router)
    app.include_router(admin_api.router)
    app.include_router(runs_api.router)
    client = TestClient(app)

    tag = uuid4().hex[:8]
    learner_email = f"cp66-learner-{tag}@example.com"
    admin_email = f"cp66-admin-{tag}@example.com"
    pwd = "StrongCp66Password123!"
    role_id = "ai-product-manager"
    skill_id = "ai-pm-requirements-discovery"
    created_emails = [learner_email, admin_email]

    try:
        reg = client.post("/api/v1/auth/register", json={"email": learner_email, "password": pwd})
        assert reg.status_code == 201, reg.text
        learner_headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
        me = client.get("/api/v1/me/account", headers=learner_headers)
        learner_id = UUID(me.json()["id"])

        with Session(engine) as session:
            admin_user = User(
                id=uuid4(),
                email=admin_email,
                password_hash=learner_api.passwords.hash(pwd),
                account_role="admin",
            )
            session.add(admin_user)
            now = datetime.now(UTC)
            plan = TrainingPlan(
                id=uuid4(),
                user_id=learner_id,
                role_id=role_id,
                version=1,
                daily_minutes=45,
                active=True,
                replan_reason="cp66",
                created_at=now,
            )
            session.add(plan)
            session.flush()
            task = TrainingTask(
                id=uuid4(),
                plan_id=plan.id,
                day=1,
                skill_id=skill_id,
                task_type="study",
                title="CP-66 讲义任务",
                activity="阅读讲义",
                minutes=20,
                difficulty="basic",
                source_path=None,
                status="pending",
                completed_at=None,
            )
            session.add(task)
            session.flush()

            run_no_res = AgentRun(
                id=uuid4(),
                user_id=learner_id,
                role_id=role_id,
                task_id=task.id,
                retry_of_run_id=None,
                start_key=uuid4(),
                status="failed",
                stage="failed",
                rework_count=0,
                result_summary={},
                error_message="无产物",
                created_at=now,
                updated_at=now,
            )
            run_with_res_id = uuid4()
            resource_id = uuid4()
            run_with_res = AgentRun(
                id=run_with_res_id,
                user_id=learner_id,
                role_id=role_id,
                task_id=task.id,
                retry_of_run_id=None,
                start_key=uuid4(),
                status="published",
                stage="published",
                rework_count=0,
                result_summary={"resource_id": str(resource_id), "published": True},
                error_message=None,
                created_at=now,
                updated_at=now,
            )
            session.add_all([run_no_res, run_with_res])
            session.flush()
            session.add(
                LearningResource(
                    id=resource_id,
                    run_id=run_with_res_id,
                    user_id=learner_id,
                    role_id=role_id,
                    skill_id=skill_id,
                    task_id=task.id,
                    title="CP-66 生成讲义",
                    lecture_markdown="# 内容",
                    case_guide_markdown="",
                    exercise_json={"questions": []},
                    review_report={"passed": True},
                    published=True,
                    manual_review_note=None,
                    created_at=now,
                )
            )
            session.add_all(
                [
                    AgentEvent(
                        run_id=run_with_res_id,
                        seq=1,
                        kind="decision",
                        stage="arbitrating",
                        data={"run_id": str(run_with_res_id), "seq": 1, "status": "running", "stage": "arbitrating", "message": "仲裁中"},
                        created_at=now,
                    ),
                    AgentEvent(
                        run_id=run_with_res_id,
                        seq=2,
                        kind="done",
                        stage="published",
                        data={"run_id": str(run_with_res_id), "seq": 2, "status": "published", "stage": "published", "resource_id": str(resource_id)},
                        created_at=now,
                    ),
                ]
            )
            session.commit()
            run_no_res_id = run_no_res.id
            task_id = task.id

        admin_login = client.post("/api/v1/admin/auth/login", json={"email": admin_email, "password": pwd})
        assert admin_login.status_code == 200, admin_login.text
        admin_headers = {"Authorization": f"Bearer {admin_login.json()['access_token']}"}

        bad_approve = client.post(
            f"/api/v1/admin/runs/{run_no_res_id}/review",
            headers=admin_headers,
            json={"action": "approve", "note": "不应发布"},
        )
        assert bad_approve.status_code == 409, bad_approve.text
        assert bad_approve.json()["detail"]["code"] == "run_resource_missing"

        assert client.get(f"/api/v1/resources/{resource_id}", headers=learner_headers).status_code == 200

        rejected = client.post(
            f"/api/v1/admin/runs/{run_with_res_id}/review",
            headers=admin_headers,
            json={"action": "reject", "note": "证据不足需重新生成"},
        )
        assert rejected.status_code == 200, rejected.text
        assert rejected.json()["run"]["status"] == "rejected"
        assert rejected.json()["resource"]["published"] is False

        # CP-72: Admin audit retains reviewer email, while learner detail & SSE never leak admin login email
        admin_detail = client.get(f"/api/v1/admin/runs/{run_with_res_id}", headers=admin_headers)
        assert admin_detail.status_code == 200, admin_detail.text
        assert admin_detail.json()["run"]["result_summary"]["manual_review"]["reviewer"] == admin_email
        assert any(ev["data"].get("reviewer") == admin_email for ev in admin_detail.json()["events"])

        learner_run = client.get(f"/api/v1/runs/{run_with_res_id}", headers=learner_headers)
        assert learner_run.status_code == 200, learner_run.text
        assert learner_run.json()["status"] == "rejected"
        assert learner_run.json()["resource_id"] is None
        assert "resource_id" not in (learner_run.json().get("result_summary") or {})
        assert admin_email not in learner_run.text
        assert "reviewer" not in ((learner_run.json().get("result_summary") or {}).get("manual_review") or {})
        assert all("reviewer" not in (ev.get("data") or {}) for ev in learner_run.json()["events"])
        assert learner_run.json()["error_message"] == "证据不足需重新生成"
        assert client.get(f"/api/v1/resources/{resource_id}", headers=learner_headers).status_code == 409

        with client.stream(
            "GET",
            f"/api/v1/runs/{run_with_res_id}/events",
            headers={**learner_headers, "Last-Event-ID": "0"},
        ) as stream_resp:
            assert stream_resp.status_code == 200
            raw_sse = "".join(stream_resp.iter_text())
        assert "id: 1" in raw_sse and "id: 2" in raw_sse and "id: 3" in raw_sse
        assert '"status": "rejected"' in raw_sse
        assert "证据不足需重新生成" in raw_sse
        assert admin_email not in raw_sse
        assert '"reviewer"' not in raw_sse

        with client.stream(
            "GET",
            f"/api/v1/runs/{run_with_res_id}/events",
            headers={**learner_headers, "Last-Event-ID": "2"},
        ) as tail_resp:
            assert tail_resp.status_code == 200
            tail_sse = "".join(tail_resp.iter_text())
        assert "id: 3" in tail_sse and "id: 2" not in tail_sse
        assert "证据不足需重新生成" in tail_sse
        assert admin_email not in tail_sse
        assert '"reviewer"' not in tail_sse

        at_head = client.get(
            f"/api/v1/runs/{run_with_res_id}/events",
            headers={**learner_headers, "Last-Event-ID": "3"},
        )
        assert at_head.status_code == 204

        retry_resp = client.post(
            f"/api/v1/tasks/{task_id}/runs",
            headers={**learner_headers, "Idempotency-Key": str(uuid4())},
            json={"retry_of_run_id": str(run_with_res_id)},
        )
        assert retry_resp.status_code == 202, retry_resp.text
        retry_detail = client.get(f"/api/v1/runs/{retry_resp.json()['run_id']}", headers=learner_headers)
        assert retry_detail.json()["retry_of_run_id"] == str(run_with_res_id)
    finally:
        with Session(engine) as session:
            session.execute(delete(User).where(User.email.in_(created_emails)))
            session.commit()


def test_cp65_next_round_plan_idempotency_and_old_case_review() -> None:
    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    learner_api.window_ends = 0.0
    app = FastAPI()
    app.include_router(learner_router)
    app.include_router(plan_api.router)
    app.include_router(admin_api.router)
    client = TestClient(app)

    tag = uuid4().hex[:8]
    learner_email = f"cp65-learner-{tag}@example.com"
    admin_email = f"cp65-admin-{tag}@example.com"
    pwd = "StrongCp65Password123!"
    role_id = "ai-product-manager"
    skill_id = "ai-pm-requirements-discovery"
    created_emails = [learner_email, admin_email]

    try:
        reg = client.post("/api/v1/auth/register", json={"email": learner_email, "password": pwd})
        assert reg.status_code == 201, reg.text
        headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
        me = client.get("/api/v1/me/account", headers=headers)
        learner_id = UUID(me.json()["id"])

        prof = client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_id, "level": "beginner", "goal": "CP-65 续练测试", "daily_minutes": 45, "preferences": ""},
        )
        assert prof.status_code == 200, prof.text

        with Session(engine) as session:
            session.add(
                User(
                    id=uuid4(),
                    email=admin_email,
                    password_hash=learner_api.passwords.hash(pwd),
                    account_role="admin",
                )
            )
            now = datetime.now(UTC)
            plan = plan_api.recalculate_plan(
                session,
                user_id=learner_id,
                role_id=role_id,
                daily_minutes=45,
                reason="第 1 轮初始计划",
            )
            old_case = DiagnosticAttempt(
                id=uuid4(),
                user_id=learner_id,
                role_id=role_id,
                kind="practical_case",
                task_id=None,
                start_key=uuid4(),
                questions=[{"id": "case-cp65", "skill_id": skill_id, "prompt": "案例题", "rubric": [{"criterion": "拆解", "max_score": 10, "guidance": ""}]}],
                submit_key=uuid4(),
                answers={"case-cp65": "作答内容"},
                result={
                    "skill_id": skill_id,
                    "skill_name": "场景与需求拆解",
                    "total_score": 6,
                    "max_score": 10,
                    "grading_mode": "rule_pending_review",
                    "mastery_pending": True,
                    "daily_minutes_at_submission": 45,
                    "rubric_breakdown": [{"criterion": "拆解", "score": 6, "max_score": 10, "comment": "初评"}],
                },
                submitted_at=now,
            )
            session.add(old_case)
            session.commit()
            round1_id = str(plan.id)
            old_case_id = str(old_case.id)

        blocked = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": str(uuid4())},
            json={"role_id": role_id, "source_plan_id": round1_id, "daily_minutes": 45},
        )
        assert blocked.status_code == 409, blocked.text
        assert blocked.json()["detail"]["code"] == "current_round_has_pending_tasks"

        def _finish_current(mode: str) -> None:
            cur = client.get("/api/v1/plans/current", headers=headers).json()["plan"]
            for idx, task in enumerate(cur["tasks"]):
                if task["status"] != "pending":
                    continue
                target_status = mode if mode in ("completed", "skipped") else ("completed" if idx % 2 == 0 else "skipped")
                res = client.patch(f"/api/v1/tasks/{task['id']}", headers=headers, json={"status": target_status})
                assert res.status_code == 200, res.text

        expected_version = 1
        last_round_id = round1_id
        for mode, budget in (
            ("completed", 45),
            ("skipped", 45),
            ("mixed", 45),
            ("completed", 5),
            ("skipped", 24),
        ):
            _finish_current(mode)
            idem_key = str(uuid4())
            reason_text = f"模式 {mode} 预算 {budget} 后开新一轮"
            r_new = client.post(
                "/api/v1/plans/next-round",
                headers={**headers, "Idempotency-Key": idem_key},
                json={
                    "role_id": role_id,
                    "source_plan_id": last_round_id,
                    "daily_minutes": budget,
                    "reason": reason_text,
                },
            )
            assert r_new.status_code == 200, r_new.text
            new_plan = r_new.json()["plan"]
            expected_version += 1
            assert new_plan["version"] == expected_version
            assert new_plan["daily_minutes"] == budget
            assert new_plan["id"] != last_round_id
            assert any(t["day"] == 1 and t["status"] == "pending" for t in new_plan["tasks"])

            r_replay = client.post(
                "/api/v1/plans/next-round",
                headers={**headers, "Idempotency-Key": idem_key},
                json={
                    "role_id": role_id,
                    "source_plan_id": last_round_id,
                    "daily_minutes": budget,
                    "reason": reason_text,
                },
            )
            assert r_replay.status_code == 200
            assert r_replay.json()["plan"]["id"] == new_plan["id"]

            r_conflict = client.post(
                "/api/v1/plans/next-round",
                headers={**headers, "Idempotency-Key": idem_key},
                json={
                    "role_id": role_id,
                    "source_plan_id": last_round_id,
                    "daily_minutes": 30 if budget != 30 else 45,
                    "reason": "篡改预算",
                },
            )
            assert r_conflict.status_code == 409
            last_round_id = new_plan["id"]

        admin_login = client.post("/api/v1/admin/auth/login", json={"email": admin_email, "password": pwd})
        assert admin_login.status_code == 200
        admin_headers = {"Authorization": f"Bearer {admin_login.json()['access_token']}"}
        reviewed = client.post(
            f"/api/v1/admin/case-submissions/{old_case_id}/review",
            headers=admin_headers,
            json={"scores": [{"score": 9, "feedback": "拆解清晰"}], "note": "复核通过"},
        )
        assert reviewed.status_code == 200, reviewed.text

        report = client.get("/api/v1/me/report", headers=headers).json()
        history = report["plan_history"]
        assert len(history) == expected_version + 1
        active_plans = [p for p in history if p["active"]]
        assert len(active_plans) == 1
        assert active_plans[0]["version"] == expected_version + 1
        assert next(p for p in history if p["id"] == round1_id)["active"] is False
    finally:
        with Session(engine) as session:
            session.execute(delete(User).where(User.email.in_(created_emails)))
            session.commit()


def test_cp68_cp69_cp71_next_round_guards_omitted_idempotency_and_cross_role_review_budget() -> None:
    learner_api.attempts_by_client.clear()
    learner_api.attempt_count = 0
    learner_api.window_ends = 0.0
    app = FastAPI()
    app.include_router(learner_router)
    app.include_router(plan_api.router)
    app.include_router(admin_api.router)
    client = TestClient(app)

    tag = uuid4().hex[:8]
    learner_email = f"cp68-learner-{tag}@example.com"
    admin_email = f"cp68-admin-{tag}@example.com"
    pwd = "StrongCp68Password123!"
    role_a = "ai-product-manager"
    role_b = "llm-evaluation-engineer"
    skill_a = "ai-pm-requirements-discovery"
    created_emails = [learner_email, admin_email]

    try:
        reg = client.post("/api/v1/auth/register", json={"email": learner_email, "password": pwd})
        assert reg.status_code == 201, reg.text
        headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
        learner_id = UUID(client.get("/api/v1/me/account", headers=headers).json()["id"])

        prof_a = client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_a, "level": "beginner", "goal": "CP-68/69/71", "daily_minutes": 45, "preferences": ""},
        )
        assert prof_a.status_code == 200, prof_a.text

        with Session(engine) as session:
            session.add(
                User(
                    id=uuid4(),
                    email=admin_email,
                    password_hash=learner_api.passwords.hash(pwd),
                    account_role="admin",
                )
            )
            now = datetime.now(UTC)
            plan_a1 = plan_api.recalculate_plan(
                session,
                user_id=learner_id,
                role_id=role_a,
                daily_minutes=45,
                reason="A 第 1 轮",
            )
            plan_b1 = plan_api.recalculate_plan(
                session,
                user_id=learner_id,
                role_id=role_b,
                daily_minutes=24,
                reason="B 第 1 轮",
            )
            old_case = DiagnosticAttempt(
                id=uuid4(),
                user_id=learner_id,
                role_id=role_a,
                kind="practical_case",
                task_id=None,
                start_key=uuid4(),
                questions=[{"id": "case-cp69", "skill_id": skill_a, "prompt": "案例题", "rubric": [{"criterion": "拆解", "max_score": 10, "guidance": ""}]}],
                submit_key=uuid4(),
                answers={"case-cp69": "作答内容"},
                result={
                    "skill_id": skill_a,
                    "skill_name": "场景与需求拆解",
                    "total_score": 6,
                    "max_score": 10,
                    "grading_mode": "rule_pending_review",
                    "mastery_pending": True,
                    "daily_minutes_at_submission": 45,
                    "rubric_breakdown": [{"criterion": "拆解", "score": 6, "max_score": 10, "comment": "初评"}],
                },
                submitted_at=now,
            )
            session.add(old_case)
            session.commit()
            plan_a1_id = str(plan_a1.id)
            plan_b1_id = str(plan_b1.id)
            old_case_id = str(old_case.id)

        def _finish_role_current() -> dict:
            cur = client.get("/api/v1/plans/current", headers=headers).json()["plan"]
            for idx, task in enumerate(cur["tasks"]):
                if task["status"] == "pending":
                    target_status = "completed" if idx % 2 == 0 else "skipped"
                    res = client.patch(f"/api/v1/tasks/{task['id']}", headers=headers, json={"status": target_status})
                    assert res.status_code == 200, res.text
            return client.get("/api/v1/plans/current", headers=headers).json()["plan"]

        # Finish Role A v1 and Role B v1
        _finish_role_current()
        assert client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_b, "level": "beginner", "goal": "切到 B", "daily_minutes": 24, "preferences": ""},
        ).status_code == 200
        _finish_role_current()

        # CP-68 (cross-role): stale Role A page confirms next-round while profile is on Role B -> 409 role_changed
        stale_cross = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": str(uuid4())},
            json={"role_id": role_a, "source_plan_id": plan_a1_id, "daily_minutes": 45, "reason": "旧页确认"},
        )
        assert stale_cross.status_code == 409, stale_cross.text
        assert stale_cross.json()["detail"]["code"] == "role_changed"
        b_after_stale = client.get("/api/v1/plans/current", headers=headers).json()["plan"]
        assert b_after_stale["id"] == plan_b1_id
        assert b_after_stale["version"] == 1
        assert b_after_stale["daily_minutes"] == 24
        assert client.get("/api/v1/me/profile", headers=headers).json()["profile"]["daily_minutes"] == 24

        # CP-68 compat boundary: NEW legacy request omitting role_id/source_plan_id -> 422 plan_context_required
        legacy_new = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": str(uuid4())},
            json={"daily_minutes": 45, "reason": "旧格式"},
        )
        assert legacy_new.status_code == 422, legacy_new.text
        assert legacy_new.json()["detail"]["code"] == "plan_context_required"
        b_after_legacy = client.get("/api/v1/plans/current", headers=headers).json()["plan"]
        assert b_after_legacy["id"] == plan_b1_id
        assert b_after_legacy["version"] == 1
        assert b_after_legacy["daily_minutes"] == 24

        # CP-68 compat boundary: ALREADY-COMMITTED legacy-key plan still replays 200 even after switching role
        legacy_committed_key = str(uuid4())
        legacy_digest = sha256(
            json.dumps(
                {
                    "op": "next_round",
                    "role_id": None,
                    "source_plan_id": None,
                    "daily_minutes": 45,
                    "reason": None,
                },
                ensure_ascii=False,
                sort_keys=True,
                separators=(",", ":"),
            ).encode("utf-8")
        ).hexdigest()
        with Session(engine) as session:
            db_plan_a1 = session.get(TrainingPlan, UUID(plan_a1_id))
            assert db_plan_a1 is not None
            db_plan_a1.replan_idempotency_key = legacy_committed_key
            db_plan_a1.replan_request_digest = legacy_digest
            session.commit()
        legacy_replay = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": legacy_committed_key},
            json={"daily_minutes": 45},
        )
        assert legacy_replay.status_code == 200, legacy_replay.text
        assert legacy_replay.json()["plan"]["id"] == plan_a1_id

        # CP-73: stale cross-role recalculate on Role A while profile is on Role B -> 409 role_changed
        recalc_cross = client.post(
            "/api/v1/plans/recalculate",
            headers=headers,
            json={"role_id": role_a, "source_plan_id": plan_a1_id, "daily_minutes": 60},
        )
        assert recalc_cross.status_code == 409, recalc_cross.text
        assert recalc_cross.json()["detail"]["code"] == "role_changed"

        # CP-73: active plan exists -> missing role_id and/or source_plan_id MUST return 422 plan_context_required
        for bad_payload in (
            {"daily_minutes": 60, "reason": "旧页无上下文"},
            {"role_id": role_b, "daily_minutes": 60, "reason": "缺源计划"},
            {"source_plan_id": plan_b1_id, "daily_minutes": 60, "reason": "缺岗位"},
        ):
            bad_resp = client.post("/api/v1/plans/recalculate", headers=headers, json=bad_payload)
            assert bad_resp.status_code == 422, bad_resp.text
            assert bad_resp.json()["detail"]["code"] == "plan_context_required"

        # Assert BOTH Role B and Role A remain untouched and profile budget stays 24
        b_after_recalc_cross = client.get("/api/v1/plans/current", headers=headers).json()["plan"]
        assert b_after_recalc_cross["id"] == plan_b1_id
        assert b_after_recalc_cross["version"] == 1
        assert b_after_recalc_cross["daily_minutes"] == 24
        assert client.get("/api/v1/me/profile", headers=headers).json()["profile"]["daily_minutes"] == 24
        with Session(engine) as session:
            a_latest = session.scalar(
                select(TrainingPlan)
                .where(
                    TrainingPlan.user_id == learner_id,
                    TrainingPlan.role_id == role_a,
                    TrainingPlan.active.is_(True),
                )
            )
            assert a_latest is not None
            assert str(a_latest.id) == plan_a1_id
            assert a_latest.version == 1
            assert a_latest.daily_minutes == 45

        # Switch back to Role A (45m) and test CP-71 omitted daily_minutes replay after profile budget changes
        assert client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_a, "level": "beginner", "goal": "回到 A", "daily_minutes": 45, "preferences": ""},
        ).status_code == 200
        omitted_key = str(uuid4())
        omitted_body = {"role_id": role_a, "source_plan_id": plan_a1_id}
        r_omit_1 = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": omitted_key},
            json=omitted_body,
        )
        assert r_omit_1.status_code == 200, r_omit_1.text
        plan_a2 = r_omit_1.json()["plan"]
        assert plan_a2["version"] == 2
        assert plan_a2["daily_minutes"] == 45

        # Change profile daily_minutes 45 -> 24 without replanning, then replay exact same omitted body + omitted_key
        assert client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_a, "level": "beginner", "goal": "改预算", "daily_minutes": 24, "preferences": ""},
        ).status_code == 200
        r_omit_replay = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": omitted_key},
            json=omitted_body,
        )
        assert r_omit_replay.status_code == 200, r_omit_replay.text
        assert r_omit_replay.json()["plan"]["id"] == plan_a2["id"]
        assert r_omit_replay.json()["plan"]["version"] == 2
        # Replay must NOT rewrite profile budget back to 45
        assert client.get("/api/v1/me/profile", headers=headers).json()["profile"]["daily_minutes"] == 24

        # Explicit daily_minutes with same omitted_key MUST still conflict (409)
        r_omit_conflict = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": omitted_key},
            json={"role_id": role_a, "source_plan_id": plan_a1_id, "daily_minutes": 24},
        )
        assert r_omit_conflict.status_code == 409, r_omit_conflict.text
        assert r_omit_conflict.json()["detail"]["code"] == "idempotency_conflict"

        # CP-73: same-role stale source_plan_id recalculate -> 409 plan_version_changed
        recalc_stale_ver = client.post(
            "/api/v1/plans/recalculate",
            headers=headers,
            json={"role_id": role_a, "source_plan_id": plan_a1_id, "daily_minutes": 60},
        )
        assert recalc_stale_ver.status_code == 409, recalc_stale_ver.text
        assert recalc_stale_ver.json()["detail"]["code"] == "plan_version_changed"
        assert client.get("/api/v1/plans/current", headers=headers).json()["plan"]["id"] == plan_a2["id"]

        # Finish Role A v2, then test CP-68 (same-role stale source_plan_id v1 with new key -> 409 plan_version_changed)
        _finish_role_current()
        stale_same_role = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": str(uuid4())},
            json={"role_id": role_a, "source_plan_id": plan_a1_id, "daily_minutes": 45},
        )
        assert stale_same_role.status_code == 409, stale_same_role.text
        assert stale_same_role.json()["detail"]["code"] == "plan_version_changed"

        # Start Role A v3 with 24 min using correct source_plan_id (plan_a2.id)
        r_a3 = client.post(
            "/api/v1/plans/next-round",
            headers={**headers, "Idempotency-Key": str(uuid4())},
            json={"role_id": role_a, "source_plan_id": plan_a2["id"], "daily_minutes": 24, "reason": "A 第 3 轮"},
        )
        assert r_a3.status_code == 200, r_a3.text
        plan_a3 = r_a3.json()["plan"]
        assert plan_a3["version"] == 3
        assert plan_a3["daily_minutes"] == 24
        # Mark Day 1 task completed on Role A v3 so we verify preserved tasks after cross-role review
        day1_task_id = plan_a3["tasks"][0]["id"]
        assert client.patch(f"/api/v1/tasks/{day1_task_id}", headers=headers, json={"status": "completed"}).status_code == 200

        # CP-69: Switch to Role B, then admin reviews Role A's old 45m case submission
        assert client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_b, "level": "beginner", "goal": "复核前切到 B", "daily_minutes": 24, "preferences": ""},
        ).status_code == 200
        admin_login = client.post("/api/v1/admin/auth/login", json={"email": admin_email, "password": pwd})
        assert admin_login.status_code == 200, admin_login.text
        admin_headers = {"Authorization": f"Bearer {admin_login.json()['access_token']}"}
        reviewed = client.post(
            f"/api/v1/admin/case-submissions/{old_case_id}/review",
            headers=admin_headers,
            json={"scores": [{"score": 9, "feedback": "拆解清晰"}], "note": "跨岗复核保留新预算"},
        )
        assert reviewed.status_code == 200, reviewed.text
        # Duplicate review blocked (counted once)
        dup_review = client.post(
            f"/api/v1/admin/case-submissions/{old_case_id}/review",
            headers=admin_headers,
            json={"scores": [{"score": 8, "feedback": "重复"}], "note": "重复"},
        )
        assert dup_review.status_code == 409

        # Role B stays completely untouched (v1, 24m)
        b_after_review = client.get("/api/v1/plans/current", headers=headers).json()["plan"]
        assert b_after_review["id"] == plan_b1_id
        assert b_after_review["version"] == 1
        assert b_after_review["daily_minutes"] == 24

        # Switch back to Role A -> active plan must preserve 24m budget (NOT revert to 45m), keep completed task, and advance to v4
        assert client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_a, "level": "beginner", "goal": "复核后回 A", "daily_minutes": 24, "preferences": ""},
        ).status_code == 200
        a_after_review = client.get("/api/v1/plans/current", headers=headers).json()["plan"]
        assert a_after_review["version"] == 4
        assert a_after_review["daily_minutes"] == 24
        assert any(t["day"] == 1 and t["status"] == "completed" for t in a_after_review["tasks"])
        report_a = client.get("/api/v1/me/report", headers=headers).json()
        assert len([c for c in report_a["changes"] if c["source_type"] == "practical_case"]) == 1
        assert [p["version"] for p in report_a["plan_history"] if p["active"]] == [4]

        # CP-73: valid recalculate with current role_id and active source_plan_id succeeds (v4 -> v5, 35m)
        recalc_ok = client.post(
            "/api/v1/plans/recalculate",
            headers=headers,
            json={"role_id": role_a, "source_plan_id": a_after_review["id"], "daily_minutes": 35, "reason": "正常重排"},
        )
        assert recalc_ok.status_code == 200, recalc_ok.text
        assert recalc_ok.json()["plan"]["version"] == 5
        assert recalc_ok.json()["plan"]["daily_minutes"] == 35

        # CP-73: first-time plan generation when active_plan is None
        role_c = "ai-application-engineer"
        assert client.put(
            "/api/v1/me/profile",
            headers=headers,
            json={"role_id": role_c, "level": "beginner", "goal": "首次生成验证", "daily_minutes": 30, "preferences": ""},
        ).status_code == 200
        assert client.get("/api/v1/plans/current", headers=headers).json()["plan"] is None
        init_missing_role = client.post("/api/v1/plans/recalculate", headers=headers, json={"daily_minutes": 30})
        assert init_missing_role.status_code == 422, init_missing_role.text
        assert init_missing_role.json()["detail"]["code"] == "plan_context_required"
        init_wrong_role = client.post(
            "/api/v1/plans/recalculate",
            headers=headers,
            json={"role_id": role_a, "daily_minutes": 30},
        )
        assert init_wrong_role.status_code == 409, init_wrong_role.text
        assert init_wrong_role.json()["detail"]["code"] == "role_changed"
        init_with_source = client.post(
            "/api/v1/plans/recalculate",
            headers=headers,
            json={"role_id": role_c, "source_plan_id": plan_a1_id, "daily_minutes": 30},
        )
        assert init_with_source.status_code == 409, init_with_source.text
        assert init_with_source.json()["detail"]["code"] == "plan_version_changed"
        init_ok = client.post(
            "/api/v1/plans/recalculate",
            headers=headers,
            json={"role_id": role_c, "daily_minutes": 30, "reason": "首次生成"},
        )
        assert init_ok.status_code == 200, init_ok.text
        assert init_ok.json()["plan"]["version"] == 1
        assert init_ok.json()["plan"]["role_id"] == role_c
        assert init_ok.json()["plan"]["daily_minutes"] == 30
    finally:
        with Session(engine) as session:
            session.execute(delete(User).where(User.email.in_(created_emails)))
            session.commit()

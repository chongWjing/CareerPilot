"""Phase quizzes, approved practical cases, and deterministic/AI case grading."""

import asyncio
import inspect
from datetime import UTC, datetime
from uuid import UUID, uuid4

from fastapi import APIRouter, HTTPException
from sqlalchemy import or_, select
from sqlalchemy.orm import Session

from app.config import has_llm_key
from app.diagnostic_feedback import effective_error_tags, summarize_error_focus
from app.fsrs_scheduler import FSRSState, review_urgency_bonus, schedule_review
from app.knowledge_search import _tokenize
from app.learner_api import CurrentSession, DatabaseSession
from app.models import (
    DiagnosticAttempt,
    LearningProfile,
    MistakeEntry,
    Question,
    Role,
    RoleSkill,
    Skill,
    SkillMastery,
    TrainingPlan,
    TrainingTask,
)
from app.plan_api import serialize_plan, sync_mastery_and_plan

router = APIRouter(prefix="/api/v1", tags=["Assessment"])

_DEFAULT_PRACTICAL_RUBRIC = [
    {"criterion": "问题与场景拆解", "max_score": 5, "guidance": "明确角色、触发条件、核心阻碍与可验证目标"},
    {"criterion": "方案与边界设计", "max_score": 5, "guidance": "说明功能形态、自动化边界及异常或人工接管路径"},
    {"criterion": "质量评估与风险控制", "max_score": 5, "guidance": "设计评测样本、护栏指标与隐私安全防线"},
    {"criterion": "上线指标与灰度策略", "max_score": 5, "guidance": "明确核心指标、灰度比例、观测窗口与回滚条件"},
]


def public_rubric(rubric: list[dict] | None) -> list[dict]:
    """Expose only learner-facing rubric fields, hiding internal reference hints."""
    items = rubric or _DEFAULT_PRACTICAL_RUBRIC
    out = []
    for item in items:
        if not isinstance(item, dict):
            continue
        out.append({
            "criterion": str(item.get("criterion") or "评分维度"),
            "max_score": int(item.get("max_score") or 5),
            "guidance": str(item.get("guidance") or ""),
        })
    return out or [dict(item) for item in _DEFAULT_PRACTICAL_RUBRIC]


def extract_option_error_tags(question: dict, selected: str) -> list[str]:
    raw_tags = question.get("error_tags")
    if isinstance(raw_tags, dict):
        tag = raw_tags.get(selected)
        return effective_error_tags([str(tag)] if tag else None)
    if isinstance(raw_tags, list):
        return effective_error_tags([str(t) for t in raw_tags])
    return effective_error_tags(None)


def option_display_text(question: dict, option_id: str) -> str:
    for opt in question.get("options") or []:
        if opt.get("id") == option_id:
            text = str(opt.get("text") or "").strip()
            return f"{option_id}. {text}" if text else option_id
    return option_id


def record_mcq_mistakes(
    session: Session,
    *,
    user_id: UUID,
    role_id: str,
    attempt_id: UUID,
    questions: list[dict],
    feedback_items: list[dict],
    now: datetime,
) -> None:
    """Upsert MistakeEntry rows with FSRS spaced-repetition state for incorrect MCQs."""
    by_id = {q["id"]: q for q in questions}
    incorrect_qids = [
        fb["question_id"]
        for fb in feedback_items
        if not fb.get("correct") and fb.get("question_id") in by_id
    ]
    if not incorrect_qids:
        return

    existing_rows = list(
        session.scalars(
            select(MistakeEntry)
            .where(
                MistakeEntry.user_id == user_id,
                MistakeEntry.role_id == role_id,
                MistakeEntry.question_id.in_(incorrect_qids),
            )
            .order_by(MistakeEntry.created_at.desc(), MistakeEntry.id.desc())
        )
    )
    existing_by_qid: dict[str, MistakeEntry] = {}
    for row in existing_rows:
        existing_by_qid.setdefault(row.question_id, row)

    for fb in feedback_items:
        if fb.get("correct"):
            continue
        qid = fb["question_id"]
        question = by_id[qid]
        selected_id = fb["selected_option_id"]
        correct_id = fb["correct_option_id"]
        tags = fb.get("error_tags") or ["概念辨析"]
        existing = existing_by_qid.get(qid)
        if existing is not None:
            next_state = schedule_review(
                FSRSState(
                    stability=existing.stability,
                    difficulty=existing.difficulty,
                    reps=existing.reps,
                    lapses=existing.lapses,
                    last_reviewed_at=existing.last_reviewed_at or existing.created_at,
                    next_review_at=existing.next_review_at,
                ),
                "again",
                now,
            )
            existing.attempt_id = attempt_id
            existing.prompt = question["prompt"]
            existing.selected_answer = option_display_text(question, selected_id)
            existing.correct_answer = option_display_text(question, correct_id)
            existing.explanation = question.get("explanation") or ""
            existing.error_tags = tags
            existing.resolved = False
            existing.stability = next_state.stability
            existing.difficulty = next_state.difficulty
            existing.reps = next_state.reps
            existing.lapses = next_state.lapses
            existing.last_reviewed_at = next_state.last_reviewed_at
            existing.next_review_at = next_state.next_review_at
        else:
            initial_state = schedule_review(FSRSState(), "again", now)
            created = MistakeEntry(
                id=uuid4(),
                user_id=user_id,
                role_id=role_id,
                skill_id=question["skill_id"],
                question_id=question["id"],
                attempt_id=attempt_id,
                prompt=question["prompt"],
                selected_answer=option_display_text(question, selected_id),
                correct_answer=option_display_text(question, correct_id),
                explanation=question.get("explanation") or "",
                error_tags=tags,
                resolved=False,
                stability=initial_state.stability,
                difficulty=initial_state.difficulty,
                reps=initial_state.reps,
                lapses=initial_state.lapses,
                last_reviewed_at=initial_state.last_reviewed_at,
                next_review_at=initial_state.next_review_at,
                created_at=now,
            )
            session.add(created)
            existing_by_qid[qid] = created


def _validate_owned_task(
    session: Session,
    *,
    user_id: UUID,
    role_id: str,
    task_id: UUID,
) -> TrainingTask:
    task = session.scalar(
        select(TrainingTask)
        .join(TrainingPlan, TrainingPlan.id == TrainingTask.plan_id)
        .where(
            TrainingTask.id == task_id,
            TrainingPlan.user_id == user_id,
            TrainingPlan.role_id == role_id,
        )
    )
    if task is None:
        raise HTTPException(404, "训练任务不存在")
    return task


def _mark_task_completed_if_active(
    session: Session,
    *,
    user_id: UUID,
    task_id: UUID | None,
    now: datetime,
) -> None:
    if task_id is None:
        return
    task = session.scalar(
        select(TrainingTask)
        .join(TrainingPlan, TrainingPlan.id == TrainingTask.plan_id)
        .where(TrainingTask.id == task_id, TrainingPlan.user_id == user_id)
        .with_for_update()
    )
    if task is not None and task.status != "completed":
        task.status = "completed"
        task.completed_at = now
        session.flush()


@router.get("/cases")
def list_cases(
    session: DatabaseSession,
    login: CurrentSession,
    role_id: str | None = None,
) -> dict:
    clean_role = (role_id or "").strip()
    if clean_role:
        role = session.get(Role, clean_role)
        if role is None or (role.owner_user_id is not None and role.owner_user_id != login.user_id):
            raise HTTPException(404, "岗位不存在")
    else:
        profile = session.get(LearningProfile, login.user_id)
        clean_role = profile.role_id if profile else ""

    query = (
        select(Question, Skill.name)
        .join(Skill, Skill.id == Question.skill_id)
        .join(Role, Role.id == Question.role_id)
        .where(
            Question.question_type == "practical_case",
            Question.review_status == "approved",
            or_(Role.owner_user_id.is_(None), Role.owner_user_id == login.user_id),
        )
    )
    if clean_role:
        query = query.where(Question.role_id == clean_role)

    rows = session.execute(query.order_by(Question.created_at.desc(), Question.id.asc())).all()
    return {
        "items": [
            {
                "id": question.id,
                "role_id": question.role_id,
                "skill_id": question.skill_id,
                "skill_name": skill_name,
                "difficulty": question.difficulty,
                "prompt": question.prompt,
                "rubric": public_rubric(question.rubric),
                "source_path": question.source_path,
            }
            for question, skill_name in rows
        ]
    }


def _question_snapshot(question: Question, skill_name: str) -> dict:
    return {
        "id": question.id,
        "skill_id": question.skill_id,
        "skill_name": skill_name,
        "question_type": question.question_type,
        "difficulty": question.difficulty,
        "prompt": question.prompt,
        "options": question.options or [],
        "correct_option_id": question.correct_option_id,
        "rubric": question.rubric or [dict(item) for item in _DEFAULT_PRACTICAL_RUBRIC],
        "explanation": question.explanation or "",
        "source_path": question.source_path,
        "error_tags": question.error_tags or {},
    }


def _recent_attempted_ids(session: Session, user_id: UUID, role_id: str, kind: str) -> set[str]:
    attempts = list(
        session.scalars(
            select(DiagnosticAttempt.questions)
            .where(
                DiagnosticAttempt.user_id == user_id,
                DiagnosticAttempt.role_id == role_id,
                DiagnosticAttempt.kind == kind,
            )
            .order_by(DiagnosticAttempt.submitted_at.desc().nullslast(), DiagnosticAttempt.id.desc())
            .limit(5)
        )
    )
    seen: set[str] = set()
    for items in attempts:
        for item in items or []:
            if isinstance(item, dict) and item.get("id"):
                seen.add(str(item["id"]))
    return seen


def create_quiz_or_case_attempt(
    session: Session,
    *,
    user_id: UUID,
    profile: LearningProfile,
    idempotency_key: UUID,
    kind: str,
    skill_id: str | None,
    task_id: UUID | None,
    question_id: str | None,
) -> DiagnosticAttempt:
    """Assemble an adaptive phase quiz (<=5 MCQs) or a practical case attempt."""
    target_skill = (skill_id or "").strip() or None
    if task_id is not None:
        task = _validate_owned_task(session, user_id=user_id, role_id=profile.role_id, task_id=task_id)
        if target_skill is None:
            target_skill = task.skill_id

    role_skill_rows = session.execute(
        select(RoleSkill).where(RoleSkill.role_id == profile.role_id)
    ).scalars().all()
    role_skill_map = {row.skill_id: row for row in role_skill_rows}
    mastery_map = {
        row.skill_id: float(row.score)
        for row in session.scalars(
            select(SkillMastery).where(
                SkillMastery.user_id == user_id,
                SkillMastery.role_id == profile.role_id,
            )
        )
    }

    if kind == "quiz":
        query = (
            select(Question, Skill.name)
            .join(Skill, Skill.id == Question.skill_id)
            .where(
                Question.role_id == profile.role_id,
                Question.question_type == "mcq",
                Question.review_status == "approved",
            )
        )
        if target_skill:
            query = query.where(Question.skill_id == target_skill)
        candidates = session.execute(query.order_by(Question.id.asc())).all()
        if not candidates:
            raise HTTPException(409, "暂无可用的已审核测验题目")

        now = datetime.now(UTC)
        mistake_rows = list(
            session.scalars(
                select(MistakeEntry).where(
                    MistakeEntry.user_id == user_id,
                    MistakeEntry.role_id == profile.role_id,
                )
            )
        )
        urgency_by_qid: dict[str, float] = {}
        for row in mistake_rows:
            urgency = review_urgency_bonus(
                resolved=row.resolved,
                stability=row.stability,
                lapses=row.lapses,
                last_reviewed_at=row.last_reviewed_at or row.created_at,
                next_review_at=row.next_review_at,
                now=now,
            )
            if urgency > urgency_by_qid.get(row.question_id, 0.0):
                urgency_by_qid[row.question_id] = urgency
        due_qids = {qid for qid, score in urgency_by_qid.items() if score > 0.0}
        seen_qids = _recent_attempted_ids(session, user_id, profile.role_id, "quiz")

        candidate_ids = {q.id for q, _ in candidates}
        missing_mistake_qids = sorted(
            (qid for qid in due_qids if qid not in candidate_ids),
            key=lambda qid: (-urgency_by_qid.get(qid, 0.0), qid),
        )
        mistake_snapshots: list[dict] = []
        if missing_mistake_qids:
            past_attempts = list(
                session.scalars(
                    select(DiagnosticAttempt.questions)
                    .where(
                        DiagnosticAttempt.user_id == user_id,
                        DiagnosticAttempt.role_id == profile.role_id,
                    )
                    .order_by(DiagnosticAttempt.submitted_at.desc().nullslast(), DiagnosticAttempt.id.desc())
                    .limit(50)
                )
            )
            found_by_id: dict[str, dict] = {}
            for items in past_attempts:
                for item in items or []:
                    qid = str(item.get("id") or "")
                    if qid in missing_mistake_qids and qid not in found_by_id:
                        if target_skill is None or item.get("skill_id") == target_skill:
                            found_by_id[qid] = dict(item)
            mistake_snapshots = [
                found_by_id[qid]
                for qid in missing_mistake_qids
                if qid in found_by_id
            ][:2]

        def quiz_rank(pair: tuple[Question, str]) -> tuple[float, int, str]:
            q, _ = pair
            rs = role_skill_map.get(q.skill_id)
            score = mastery_map.get(q.skill_id, 0.0)
            gap = (float(rs.weight) * max(0.0, float(rs.target_mastery) - score)) if rs else 0.5
            mistake_bonus = urgency_by_qid.get(q.id, 0.0)
            unseen_bonus = 10.0 if q.id not in seen_qids else 0.0
            diff_match = 0.0
            if (score < 0.5 and q.difficulty in ("basic", "medium")) or (
                score >= 0.7 and q.difficulty in ("medium", "challenge")
            ):
                diff_match = 3.0
            total_priority = mistake_bonus + 20.0 * gap + unseen_bonus + diff_match
            return (-total_priority, 0 if q.id in due_qids else 1, q.id)

        remaining_slots = max(0, 5 - len(mistake_snapshots))
        selected = sorted(candidates, key=quiz_rank)[:remaining_slots]
        snapshots = mistake_snapshots + [_question_snapshot(q, skill_name) for q, skill_name in selected]
    elif kind == "practical_case":
        clean_qid = (question_id or "").strip() or None
        query = (
            select(Question, Skill.name)
            .join(Skill, Skill.id == Question.skill_id)
            .where(
                Question.role_id == profile.role_id,
                Question.question_type == "practical_case",
                Question.review_status == "approved",
            )
        )
        if clean_qid:
            row = session.execute(query.where(Question.id == clean_qid)).one_or_none()
            if row is None:
                raise HTTPException(404, "实战案例不存在或尚未审核通过")
            snapshots = [_question_snapshot(row[0], row[1])]
        else:
            if target_skill:
                query = query.where(Question.skill_id == target_skill)
            candidates = session.execute(query.order_by(Question.id.asc())).all()
            if not candidates:
                raise HTTPException(409, "暂无可用的已审核实战案例")
            seen_qids = _recent_attempted_ids(session, user_id, profile.role_id, "practical_case")

            def case_rank(pair: tuple[Question, str]) -> tuple[int, float, str]:
                q, _ = pair
                rs = role_skill_map.get(q.skill_id)
                score = mastery_map.get(q.skill_id, 0.0)
                gap = (float(rs.weight) * max(0.0, float(rs.target_mastery) - score)) if rs else 0.5
                return (1 if q.id in seen_qids else 0, -gap, q.id)

            chosen_q, chosen_skill_name = min(candidates, key=case_rank)
            snapshots = [_question_snapshot(chosen_q, chosen_skill_name)]
    else:
        raise HTTPException(422, "不支持的测验类型")

    attempt = DiagnosticAttempt(
        id=uuid4(),
        user_id=user_id,
        role_id=profile.role_id,
        kind=kind,
        task_id=task_id,
        start_key=idempotency_key,
        questions=snapshots,
    )
    session.add(attempt)
    session.flush()
    return attempt


def _grade_practical_case_by_rules(question: dict, submission_text: str) -> dict:
    """Deterministic rubric coverage evaluation when LLM key/runtime is unavailable."""
    raw_rubric = question.get("rubric") or _DEFAULT_PRACTICAL_RUBRIC
    answer_tokens = set(_tokenize(submission_text))
    answer_lower = submission_text.casefold()

    breakdown: list[dict] = []
    suggestions: list[str] = []
    for item in raw_rubric:
        if not isinstance(item, dict):
            continue
        criterion = str(item.get("criterion") or "评分维度")
        max_pts = max(1, int(item.get("max_score") or 5))
        guidance = str(item.get("guidance") or "")
        keywords = [str(kw) for kw in (item.get("keywords") or []) if str(kw).strip()]
        target_text = f"{criterion} {guidance} {' '.join(keywords)}"
        target_tokens = set(_tokenize(target_text))

        keyword_hits = sum(1 for kw in keywords if kw.casefold() in answer_lower)
        token_overlap = (
            len(target_tokens & answer_tokens) / len(target_tokens)
            if target_tokens
            else 0.0
        )
        if keywords:
            coverage = max(token_overlap, keyword_hits / len(keywords))
        else:
            coverage = token_overlap

        if coverage >= 0.38:
            pts = max_pts
        elif coverage >= 0.08:
            pts = max(1, min(max_pts, round(max_pts * (coverage / 0.38))))
        else:
            pts = 0

        if pts == max_pts:
            fb = f"已较完整覆盖「{criterion}」关键要求。"
        elif pts > 0:
            fb = f"部分涉及「{criterion}」，建议补充：{guidance or criterion}。"
            suggestions.append(f"补充「{criterion}」：{guidance or '结合岗位材料补齐依据与可执行细节'}")
        else:
            fb = f"未明显体现「{criterion}」要点：{guidance or criterion}。"
            suggestions.append(f"重点完善「{criterion}」：{guidance or '补充具体分析步骤与验收口径'}")

        breakdown.append({
            "criterion": criterion,
            "score": pts,
            "max_score": max_pts,
            "feedback": fb,
        })

    if not breakdown:
        return _grade_practical_case_by_rules({**question, "rubric": _DEFAULT_PRACTICAL_RUBRIC}, submission_text)

    total_score = sum(item["score"] for item in breakdown)
    max_score = sum(item["max_score"] for item in breakdown)
    if not suggestions:
        suggestions.append("作答已覆盖各评分维度核心要点，可提交至人工复核队列获取进阶点评。")
    else:
        suggestions.append("当前为规则初评（rule_pending_review），建议完善上述维度后申请人工复核。")

    return {
        "total_score": total_score,
        "max_score": max_score,
        "rubric_breakdown": breakdown,
        "suggestions": suggestions,
        "grading_mode": "rule_pending_review",
    }


def _try_llm_practical_case_grade(question: dict, submission_text: str) -> dict | None:
    if not has_llm_key():
        return None
    try:
        from app.agent_runtime import grade_practical_case
    except ImportError:
        return None
    if not callable(grade_practical_case):
        return None

    rubric = public_rubric(question.get("rubric"))
    try:
        res = grade_practical_case(
            question=question,
            answer_text=submission_text,
            rubric=rubric,
        )
        if inspect.isawaitable(res):
            res = asyncio.run(res)
    except Exception:
        return None

    if not isinstance(res, dict) or "total_score" not in res:
        return None

    raw_breakdown = res.get("rubric_breakdown") or []
    breakdown = []
    for item in raw_breakdown:
        if not isinstance(item, dict):
            continue
        text = str(item.get("feedback") or item.get("comment") or "").strip() or "已完成评分"
        breakdown.append({**item, "comment": text, "feedback": text})
    max_score = max(1, int(res.get("max_score") or sum(item["max_score"] for item in rubric) or 20))
    total_score = max(0, min(max_score, int(res["total_score"])))
    return {
        "total_score": total_score,
        "max_score": max_score,
        "rubric_breakdown": breakdown,
        "suggestions": [str(s) for s in (res.get("suggestions") or [])],
        "grading_mode": str(res.get("grading_mode") or "llm_rubric"),
    }


def submit_quiz_or_case_attempt(
    session: Session,
    *,
    attempt: DiagnosticAttempt,
    profile: LearningProfile,
    idempotency_key: UUID,
    answers: dict[str, str],
    precomputed_grade: dict | None = None,
) -> dict:
    """Validate, grade, persist mistakes/mastery, and recalculate future training tasks."""
    now = datetime.now(UTC)

    if attempt.kind == "quiz":
        options_by_qid = {
            item["id"]: {opt["id"] for opt in item.get("options") or []}
            for item in attempt.questions
        }
        if answers.keys() != options_by_qid.keys() or any(
            ans not in options_by_qid[qid] for qid, ans in answers.items()
        ):
            raise HTTPException(422, "请为每道题选择一个有效答案")

        skills: dict[str, dict] = {}
        feedback: list[dict] = []
        correct_qids: list[str] = []
        for question in attempt.questions:
            skill_id = question["skill_id"]
            skill_bucket = skills.setdefault(skill_id, {
                "skill_id": skill_id,
                "skill_name": question.get("skill_name") or skill_id,
                "source_path": question.get("source_path"),
                "correct": 0,
                "total": 0,
            })
            selected = answers[question["id"]]
            is_correct = selected == question.get("correct_option_id")
            skill_bucket["total"] += 1
            skill_bucket["correct"] += int(is_correct)
            if is_correct:
                correct_qids.append(question["id"])
            feedback.append({
                "question_id": question["id"],
                "skill_id": skill_id,
                "skill_name": question.get("skill_name") or skill_id,
                "selected_option_id": selected,
                "correct_option_id": question.get("correct_option_id"),
                "correct": is_correct,
                "explanation": question.get("explanation") or "",
                "source_path": question.get("source_path"),
                "error_tags": [] if is_correct else extract_option_error_tags(question, selected),
            })

        record_mcq_mistakes(
            session,
            user_id=attempt.user_id,
            role_id=attempt.role_id,
            attempt_id=attempt.id,
            questions=attempt.questions,
            feedback_items=feedback,
            now=now,
        )
        if correct_qids:
            prior_mistakes = list(
                session.scalars(
                    select(MistakeEntry).where(
                        MistakeEntry.user_id == attempt.user_id,
                        MistakeEntry.role_id == attempt.role_id,
                        MistakeEntry.question_id.in_(correct_qids),
                    )
                )
            )
            for item in prior_mistakes:
                next_state = schedule_review(
                    FSRSState(
                        stability=item.stability,
                        difficulty=item.difficulty,
                        reps=item.reps,
                        lapses=item.lapses,
                        last_reviewed_at=item.last_reviewed_at or item.created_at,
                        next_review_at=item.next_review_at,
                    ),
                    "good",
                    now,
                )
                item.resolved = True
                item.stability = next_state.stability
                item.difficulty = next_state.difficulty
                item.reps = next_state.reps
                item.lapses = next_state.lapses
                item.last_reviewed_at = next_state.last_reviewed_at
                item.next_review_at = next_state.next_review_at

        _mark_task_completed_if_active(session, user_id=attempt.user_id, task_id=attempt.task_id, now=now)

        total_correct = sum(item["correct"] for item in skills.values())
        total_questions = len(attempt.questions)
        skill_scores = {
            s_id: (bucket["correct"] / bucket["total"], bucket["total"])
            for s_id, bucket in skills.items()
        }
        plan = sync_mastery_and_plan(
            session,
            user_id=attempt.user_id,
            role_id=attempt.role_id,
            skill_scores=skill_scores,
            source_type="quiz",
            source_id=attempt.id,
            daily_minutes=profile.daily_minutes,
            reason=f"完成阶段测验（正确 {total_correct}/{total_questions}）",
            replan_reason=f"阶段测验后动态重排（正确 {total_correct}/{total_questions}）",
        )
        ordered = sorted(skills.values(), key=lambda item: item["correct"] / item["total"])
        result = {
            "correct": total_correct,
            "total": total_questions,
            "score_rate": round(total_correct / max(1, total_questions), 3),
            "skills": ordered,
            "feedback": feedback,
            "error_focus": summarize_error_focus(item["error_tags"] for item in feedback),
            "plan": serialize_plan(session, plan),
        }
    elif attempt.kind == "practical_case":
        if not attempt.questions:
            raise HTTPException(409, "实战案例题目缺失")
        question = attempt.questions[0]
        if set(answers.keys()) != {question["id"]}:
            raise HTTPException(422, "请提交对应实战案例的作答内容")
        submission_text = str(answers.get(question["id"]) or "").strip()
        if not submission_text:
            raise HTTPException(422, "请填写非空的实战案例作答内容")

        graded = (
            precomputed_grade
            if precomputed_grade is not None
            else _try_llm_practical_case_grade(question, submission_text)
        )
        if graded is None:
            graded = _grade_practical_case_by_rules(question, submission_text)

        total_score = int(graded["total_score"])
        max_score = max(1, int(graded["max_score"]))
        score_rate = total_score / max_score
        role = session.get(Role, attempt.role_id)
        is_custom_role = bool(role is not None and role.owner_user_id is not None)
        if is_custom_role:
            grading_mode = (
                "custom_rule" if graded["grading_mode"] == "rule_pending_review" else "custom_llm"
            )
            pending = False
            review_notice = (
                "私有自定义岗位已按规则完成自评并计入当前岗位掌握度（不进入公共人工复核队列）"
                if grading_mode == "custom_rule"
                else "私有自定义岗位已完成 AI 自评并计入当前岗位掌握度（不进入公共人工复核队列）"
            )
        else:
            grading_mode = graded["grading_mode"]
            pending = grading_mode == "rule_pending_review"
            review_notice = (
                "当前为确定性规则初评，已进入人工复核队列，复核完成后计入能力画像"
                if grading_mode == "rule_pending_review"
                else "已完成 AI 初评并计入能力画像，已同步至教研人工复核队列"
            )

        _mark_task_completed_if_active(session, user_id=attempt.user_id, task_id=attempt.task_id, now=now)

        plan = None
        if not pending:
            plan = sync_mastery_and_plan(
                session,
                user_id=attempt.user_id,
                role_id=attempt.role_id,
                skill_scores={question["skill_id"]: (score_rate, 1)},
                source_type="practical_case",
                source_id=attempt.id,
                daily_minutes=profile.daily_minutes,
                reason=f"完成实战案例评估（{total_score}/{max_score} 分，{grading_mode}）",
                replan_reason=f"实战案例评估后动态重排（{total_score}/{max_score} 分）",
            )
        result = {
            "question_id": question["id"],
            "skill_id": question["skill_id"],
            "skill_name": question.get("skill_name") or question["skill_id"],
            "total_score": total_score,
            "max_score": max_score,
            "score_rate": round(score_rate, 3),
            "rubric_breakdown": graded["rubric_breakdown"],
            "suggestions": graded["suggestions"],
            "grading_mode": grading_mode,
            "review_notice": review_notice,
            "mastery_pending": pending,
            "daily_minutes_at_submission": profile.daily_minutes,
            "plan": serialize_plan(session, plan) if plan is not None else None,
        }
    else:
        raise HTTPException(422, "不支持的测验类型")

    attempt.submit_key = idempotency_key
    attempt.answers = answers
    attempt.result = result
    attempt.submitted_at = now
    return result

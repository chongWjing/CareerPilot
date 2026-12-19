"""Idempotent seeding for the CareerPilot question bank and bootstrap admin."""

import json
from datetime import UTC, datetime
from pathlib import Path
from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from app.config import load_settings
from app.database import engine
from app.learner_api import passwords
from app.models import Question, Role, RoleSkill, Skill, User
from app.seed_roles import seed_roles_with_session

DATA_DIR = Path(__file__).resolve().parents[1] / "data"
QUESTION_BANK_PATH = DATA_DIR / "question_bank.json"
FALLBACK_BANK_PATHS = (
    DATA_DIR / "diagnostic_ai_product_manager.json",
    DATA_DIR / "diagnostic_llm_evaluation_engineer.json",
    DATA_DIR / "diagnostic_ai_application_engineer.json",
)


def _load_bank_items(path: Path) -> list[dict]:
    payload = json.loads(path.read_text(encoding="utf-8"))
    if isinstance(payload, list):
        return [item for item in payload if isinstance(item, dict)]
    if isinstance(payload, dict):
        items = payload.get("questions") or payload.get("items") or []
        return [item for item in items if isinstance(item, dict)]
    return []


def _infer_role_id(skill_id: str, skill_to_role: dict[str, str]) -> str | None:
    if skill_id in skill_to_role:
        return skill_to_role[skill_id]
    if skill_id.startswith("ai-pm-"):
        return "ai-product-manager"
    if skill_id.startswith("llm-eval-"):
        return "llm-evaluation-engineer"
    if skill_id.startswith("ai-app-"):
        return "ai-application-engineer"
    return None


def seed_questions(
    session: Session,
    seed_path: Path | None = None,
    *,
    only_missing: bool = False,
) -> int:
    """Idempotently upsert questions from question_bank.json or diagnostic fallback banks."""
    if seed_path is not None:
        sources = [seed_path] if seed_path.exists() else []
    elif QUESTION_BANK_PATH.exists():
        sources = [QUESTION_BANK_PATH]
    else:
        sources = [path for path in FALLBACK_BANK_PATHS if path.exists()]

    if not sources:
        return 0

    valid_roles = set(session.scalars(select(Role.id)))
    valid_skills = set(session.scalars(select(Skill.id)))
    skill_to_role = dict(
        session.execute(
            select(RoleSkill.skill_id, RoleSkill.role_id).order_by(RoleSkill.role_id, RoleSkill.position)
        ).all()
    )

    now = datetime.now(UTC)
    upserted = 0
    for source in sources:
        for item in _load_bank_items(source):
            question_id = str(item.get("id") or "").strip()
            skill_id = str(item.get("skill_id") or "").strip()
            role_id = str(item.get("role_id") or _infer_role_id(skill_id, skill_to_role) or "").strip()
            if not question_id or role_id not in valid_roles or skill_id not in valid_skills:
                continue

            options = item.get("options")
            rubric = item.get("rubric")
            question_type = str(
                item.get("question_type")
                or item.get("type")
                or ("practical_case" if rubric and not options else "mcq")
            ).strip()
            difficulty = str(item.get("difficulty") or "medium").strip()
            review_status = str(item.get("review_status") or "approved").strip()
            explanation = str(item.get("explanation") or "")

            stmt = insert(Question).values(
                id=question_id,
                role_id=role_id,
                skill_id=skill_id,
                question_type=question_type,
                difficulty=difficulty,
                prompt=str(item.get("prompt") or ""),
                options=options,
                correct_option_id=item.get("correct_option_id"),
                rubric=rubric,
                explanation=explanation,
                source_path=item.get("source_path"),
                error_tags=item.get("error_tags"),
                review_status=review_status,
                created_at=now,
            )
            if only_missing:
                session.execute(stmt.on_conflict_do_nothing(index_elements=[Question.id]))
            else:
                session.execute(
                    stmt.on_conflict_do_update(
                        index_elements=[Question.id],
                        set_={
                            "role_id": stmt.excluded.role_id,
                            "skill_id": stmt.excluded.skill_id,
                            "question_type": stmt.excluded.question_type,
                            "difficulty": stmt.excluded.difficulty,
                            "prompt": stmt.excluded.prompt,
                            "options": stmt.excluded.options,
                            "correct_option_id": stmt.excluded.correct_option_id,
                            "rubric": stmt.excluded.rubric,
                            "explanation": stmt.excluded.explanation,
                            "source_path": stmt.excluded.source_path,
                            "error_tags": stmt.excluded.error_tags,
                            "review_status": stmt.excluded.review_status,
                        },
                    )
                )
            upserted += 1

    session.flush()
    return upserted


def ensure_bootstrap_admin(session: Session) -> User:
    """Create the initial admin account from settings if no admin exists yet."""
    cfg = load_settings()
    existing_by_email = session.scalar(select(User).where(User.email == cfg.admin_email))
    if existing_by_email is not None:
        if existing_by_email.account_role != "admin":
            existing_by_email.account_role = "admin"
            session.flush()
        return existing_by_email

    any_admin = session.scalar(select(User).where(User.account_role == "admin").limit(1))
    if any_admin is not None:
        return any_admin

    admin = session.scalars(
        insert(User)
        .values(
            id=uuid4(),
            email=cfg.admin_email,
            password_hash=passwords.hash(cfg.admin_password),
            account_role="admin",
        )
        .on_conflict_do_nothing(index_elements=[User.email])
        .returning(User)
    ).one_or_none()
    if admin is None:
        admin = session.scalar(select(User).where(User.email == cfg.admin_email))
        assert admin is not None
    session.flush()
    return admin


if __name__ == "__main__":
    import sys

    only_missing = "--only-missing" in sys.argv[1:]
    with Session(engine) as db, db.begin():
        role_count = seed_roles_with_session(db, only_missing=only_missing)
        question_count = seed_questions(db, only_missing=only_missing)
        admin_email = ensure_bootstrap_admin(db).email
    print(
        f"Seeded {role_count} role(s), processed {question_count} question(s) "
        f"(only_missing={only_missing}), bootstrap admin={admin_email}."
    )

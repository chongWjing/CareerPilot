"""Shared pytest fixtures for offline-safe, isolated CareerPilot backend testing."""

from __future__ import annotations

import sys
from collections.abc import Iterator
from pathlib import Path
from typing import Any

import pytest
from sqlalchemy import delete, func, select, tuple_, update
from sqlalchemy.orm import Session

_BACKEND_ROOT = str(Path(__file__).resolve().parents[1])
if _BACKEND_ROOT not in sys.path:
    sys.path.insert(0, _BACKEND_ROOT)

from app import custom_role_api  # noqa: E402
from app.config import load_settings  # noqa: E402
from app.database import engine  # noqa: E402
from app.import_knowledge import import_knowledge, parse_document  # noqa: E402
from app.models import (  # noqa: E402
    Chunk,
    Document,
    Question,
    ResourceCitation,
    Role,
    RoleSkill,
    Skill,
    User,
)
from app.question_seed import seed_questions  # noqa: E402
from app.seed_roles import seed_roles_with_session  # noqa: E402

OFFICIAL_ROLE_IDS = (
    "ai-product-manager",
    "llm-evaluation-engineer",
    "ai-application-engineer",
)

_SENSITIVE_API_KEYS = (
    "LLM_API_KEY",
    "DEEPSEEK_API_KEY",
    "QWEN_API_KEY",
    "OPENAI_API_KEY",
    "EMBEDDING_API_KEY",
)


def resolve_knowledge_root() -> Path:
    """Locate checked-in Markdown knowledge directory across Docker and host layouts."""
    container_root = Path("/knowledge")
    if container_root.is_dir():
        return container_root
    repo_root = Path(__file__).resolve().parents[2] / "knowledge"
    if repo_root.is_dir():
        return repo_root
    raise FileNotFoundError("Checked-in knowledge directory not found at /knowledge or repo root.")


def _clear_jd_analysis_cache() -> None:
    with custom_role_api._JD_CACHE_LOCK:
        custom_role_api._JD_ANALYSIS_CACHE.clear()


@pytest.fixture(autouse=True, scope="function")
def force_offline_and_clean_env(monkeypatch: pytest.MonkeyPatch) -> Iterator[None]:
    """Force offline mode and strip real API keys for every test."""
    monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
    for env_name in _SENSITIVE_API_KEYS:
        monkeypatch.delenv(env_name, raising=False)
    _clear_jd_analysis_cache()
    try:
        yield
    finally:
        _clear_jd_analysis_cache()


def _seed_missing_official_docs(knowledge_root: Path, role_id: str) -> None:
    """Ensure checked-in docs exist for role_id without disabling pre-existing uploads."""
    role_dir = knowledge_root / role_id
    if not role_dir.is_dir():
        raise FileNotFoundError(f"Role knowledge directory is missing: {role_dir}")

    with Session(engine) as session, session.begin():
        existing_versions = set(
            session.execute(
                select(Document.source_path, Document.content_sha256).where(Document.role_id == role_id)
            ).all()
        )
        for path in sorted(role_dir.glob("*.md")):
            if path.is_symlink() or not path.is_file():
                continue
            parsed = parse_document(path, role_id)
            if (parsed.source_path, parsed.content_sha256) in existing_versions:
                continue
            document = Document(
                role_id=role_id,
                source_path=parsed.source_path,
                title=parsed.title,
                content_sha256=parsed.content_sha256,
                active=True,
            )
            session.add(document)
            session.flush()
            session.add_all(
                Chunk(
                    document_id=document.id,
                    heading=section.heading,
                    start_line=section.start_line,
                    text=section.text,
                )
                for section in parsed.sections
            )


@pytest.fixture(scope="session")
def official_corpus() -> Iterator[dict[str, Any]]:
    """Idempotently prepare 3-role catalog, question bank, and knowledge corpus, then clean added rows."""
    knowledge_root = resolve_knowledge_root()

    with Session(engine) as session:
        pre_role_ids = set(session.scalars(select(Role.id)))
        pre_skill_ids = set(session.scalars(select(Skill.id)))
        pre_role_skill_keys = set(session.execute(select(RoleSkill.role_id, RoleSkill.skill_id)).all())
        pre_question_ids = set(session.scalars(select(Question.id)))
        pre_doc_ids = set(session.scalars(select(Document.id)))
        pre_user_ids = set(session.scalars(select(User.id)))

        seed_roles_with_session(session)
        seed_questions(session)
        session.commit()

        active_counts = {
            role_id: (
                session.scalar(
                    select(func.count(Document.id)).where(
                        Document.role_id == role_id,
                        Document.active.is_(True),
                    )
                )
                or 0
            )
            for role_id in OFFICIAL_ROLE_IDS
        }

    for role_id in OFFICIAL_ROLE_IDS:
        if active_counts[role_id] == 0:
            import_knowledge(knowledge_root, role_id)
        else:
            _seed_missing_official_docs(knowledge_root, role_id)

    with Session(engine) as session:
        added_doc_ids = set(session.scalars(select(Document.id))) - pre_doc_ids
        added_question_ids = set(session.scalars(select(Question.id))) - pre_question_ids
        added_role_skill_keys = (
            set(session.execute(select(RoleSkill.role_id, RoleSkill.skill_id)).all()) - pre_role_skill_keys
        )
        added_skill_ids = set(session.scalars(select(Skill.id))) - pre_skill_ids
        added_role_ids = set(session.scalars(select(Role.id))) - pre_role_ids

    try:
        yield {
            "role_ids": list(OFFICIAL_ROLE_IDS),
            "added_doc_ids": sorted(added_doc_ids),
            "added_question_ids": sorted(added_question_ids),
            "added_role_ids": sorted(added_role_ids),
        }
    finally:
        cfg = load_settings()
        with Session(engine) as session, session.begin():
            extra_admin_ids = [
                uid
                for uid in session.scalars(select(User.id).where(User.email == cfg.admin_email))
                if uid not in pre_user_ids
            ]
            if extra_admin_ids:
                session.execute(delete(User).where(User.id.in_(extra_admin_ids)))

            if added_doc_ids:
                added_chunk_ids = select(Chunk.id).where(Chunk.document_id.in_(added_doc_ids))
                session.execute(
                    update(ResourceCitation)
                    .where(ResourceCitation.chunk_id.in_(added_chunk_ids))
                    .values(chunk_id=None)
                )
                session.execute(delete(Chunk).where(Chunk.document_id.in_(added_doc_ids)))
                session.execute(delete(Document).where(Document.id.in_(added_doc_ids)))

            if added_question_ids:
                session.execute(delete(Question).where(Question.id.in_(added_question_ids)))

            if added_role_skill_keys:
                session.execute(
                    delete(RoleSkill).where(
                        tuple_(RoleSkill.role_id, RoleSkill.skill_id).in_(list(added_role_skill_keys))
                    )
                )

            if added_skill_ids:
                session.execute(delete(Skill).where(Skill.id.in_(added_skill_ids)))

            if added_role_ids:
                session.execute(delete(Role).where(Role.id.in_(added_role_ids)))

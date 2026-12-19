"""Shared pytest fixtures for offline-safe, isolated CareerPilot backend testing."""

from __future__ import annotations

import os
import re
import sys
from collections.abc import Iterator
from pathlib import Path
from typing import Any

import pytest

# Resolve dedicated test database env vars BEFORE importing app.database.
_TEST_DATABASE_URL = (os.getenv("TEST_DATABASE_URL") or "").strip()
_TEST_POSTGRES_DB = (os.getenv("TEST_POSTGRES_DB") or "").strip()
if _TEST_DATABASE_URL:
    os.environ["DATABASE_URL"] = _TEST_DATABASE_URL
elif _TEST_POSTGRES_DB:
    os.environ.pop("DATABASE_URL", None)
    os.environ["POSTGRES_DB"] = _TEST_POSTGRES_DB

_BACKEND_ROOT = str(Path(__file__).resolve().parents[1])
if _BACKEND_ROOT not in sys.path:
    sys.path.insert(0, _BACKEND_ROOT)

from alembic import command as alembic_command  # noqa: E402
from alembic.config import Config as AlembicConfig  # noqa: E402
from sqlalchemy import create_engine, delete, event, func, select, text, tuple_, update  # noqa: E402
from sqlalchemy.exc import OperationalError  # noqa: E402
from sqlalchemy.orm import Session  # noqa: E402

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

_FORBIDDEN_TEST_DBS = frozenset(
    {"careerpilot", "postgres", "template0", "template1", "prod", "production"}
)
_SAFE_DB_NAME_RE = re.compile(r"^[a-z0-9_-]+$")
_CREATABLE_DB_NAME_RE = re.compile(r"^[A-Za-z0-9_]+$")


def is_safe_test_database_name(db_name: str | None) -> bool:
    """Allow pytest connections only to isolated DBs containing a standalone 'test' segment."""
    name = (db_name or "").strip().lower()
    if not name or not _SAFE_DB_NAME_RE.fullmatch(name):
        return False
    if name in _FORBIDDEN_TEST_DBS:
        return False
    segments = [seg for seg in re.split(r"[_-]+", name) if seg]
    return "test" in segments


def _assert_safe_test_database() -> str:
    db_name = engine.url.database or ""
    if not is_safe_test_database_name(db_name):
        raise pytest.UsageError(
            f"Refusing to run PostgreSQL tests against non-test database '{db_name}'. "
            "Set TEST_POSTGRES_DB=careerpilot_test (or POSTGRES_DB=careerpilot_test / "
            "TEST_DATABASE_URL=... with a standalone 'test' segment in the DB name)."
        )
    return db_name


def attach_test_db_guard(target_engine: Any) -> None:
    """Reject DB connections to non-test database names before opening a socket."""

    def _guard_do_connect(dialect: Any, conn_rec: Any, cargs: Any, cparams: Any) -> None:
        db_name = cparams.get("dbname") if isinstance(cparams, dict) else None
        resolved_name = db_name or target_engine.url.database
        if not is_safe_test_database_name(resolved_name):
            raise RuntimeError(
                f"Refusing to connect pytest to non-test database '{resolved_name}'. "
                "Set TEST_POSTGRES_DB=careerpilot_test or TEST_DATABASE_URL=..."
            )
        return None

    event.listen(target_engine, "do_connect", _guard_do_connect)


attach_test_db_guard(engine)


def resolve_knowledge_root() -> Path:
    """Locate checked-in Markdown knowledge directory across Docker and host layouts."""
    container_root = Path("/knowledge")
    if container_root.is_dir():
        return container_root
    repo_root = Path(__file__).resolve().parents[2] / "knowledge"
    if repo_root.is_dir():
        return repo_root
    raise FileNotFoundError("Checked-in knowledge directory not found at /knowledge or repo root.")


def _clear_custom_role_caches() -> None:
    with custom_role_api._JD_CACHE_LOCK:
        custom_role_api._JD_ANALYSIS_CACHE.clear()
    with custom_role_api._CUSTOM_ROLE_CREATE_LOCK:
        custom_role_api._CUSTOM_ROLE_CREATE_CACHE.clear()
        custom_role_api._INFLIGHT_CUSTOM_ROLE_CREATES.clear()


@pytest.fixture(autouse=True, scope="function")
def force_offline_and_clean_env(monkeypatch: pytest.MonkeyPatch) -> Iterator[None]:
    """Force offline mode and strip real API keys for every test."""
    monkeypatch.setenv("CAREERPILOT_OFFLINE_MODE", "1")
    for env_name in _SENSITIVE_API_KEYS:
        monkeypatch.delenv(env_name, raising=False)
    _clear_custom_role_caches()
    try:
        yield
    finally:
        _clear_custom_role_caches()


@pytest.fixture(scope="session")
def isolated_test_db() -> str:
    """Verify the target database is an isolated test DB, create it if missing, and migrate."""
    db_name = _assert_safe_test_database()
    try:
        with engine.connect():
            pass
    except OperationalError as exc:
        if "does not exist" not in str(exc).lower():
            raise
        if not _CREATABLE_DB_NAME_RE.fullmatch(db_name):
            raise pytest.UsageError(
                f"Test database '{db_name}' does not exist and contains characters not safe for auto-creation."
            ) from exc
        admin_engine = create_engine(
            engine.url.set(database="postgres"),
            isolation_level="AUTOCOMMIT",
            connect_args={"connect_timeout": 3},
        )
        try:
            with admin_engine.connect() as conn:
                exists = conn.execute(
                    text("SELECT 1 FROM pg_database WHERE datname = :name"),
                    {"name": db_name},
                ).scalar()
                if not exists:
                    conn.execute(text(f'CREATE DATABASE "{db_name}"'))
        finally:
            admin_engine.dispose()

    alembic_cfg = AlembicConfig(str(Path(_BACKEND_ROOT) / "alembic.ini"))
    alembic_command.upgrade(alembic_cfg, "head")
    return db_name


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
def official_corpus(isolated_test_db: str) -> Iterator[dict[str, Any]]:
    """Non-destructively prepare 3-role catalog, question bank, and knowledge corpus, then clean added rows."""
    knowledge_root = resolve_knowledge_root()

    with Session(engine) as session:
        pre_role_ids = set(session.scalars(select(Role.id)))
        pre_skill_ids = set(session.scalars(select(Skill.id)))
        pre_role_skill_keys = set(session.execute(select(RoleSkill.role_id, RoleSkill.skill_id)).all())
        pre_question_ids = set(session.scalars(select(Question.id)))
        pre_doc_ids = set(session.scalars(select(Document.id)))
        pre_user_ids = set(session.scalars(select(User.id)))

        seed_roles_with_session(session, only_missing=True)
        seed_questions(session, only_missing=True)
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
            "database": isolated_test_db,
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

from datetime import datetime
from decimal import Decimal
from uuid import UUID

from sqlalchemy import JSON, CheckConstraint, DateTime, ForeignKey, Numeric, String, Text, UniqueConstraint, Uuid
from sqlalchemy.orm import Mapped, mapped_column

from app.database import Base


class Role(Base):
    __tablename__ = "roles"

    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    name: Mapped[str] = mapped_column(String(120))


class Skill(Base):
    __tablename__ = "skills"

    id: Mapped[str] = mapped_column(String(96), primary_key=True)
    name: Mapped[str] = mapped_column(String(120))


class RoleSkill(Base):
    __tablename__ = "role_skills"
    __table_args__ = (
        CheckConstraint("weight > 0", name="ck_role_skills_positive_weight"),
        CheckConstraint(
            "target_mastery BETWEEN 0 AND 1",
            name="ck_role_skills_target_mastery_range",
        ),
        CheckConstraint("position > 0", name="ck_role_skills_positive_position"),
    )

    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"), primary_key=True)
    skill_id: Mapped[str] = mapped_column(ForeignKey("skills.id"), primary_key=True)
    weight: Mapped[Decimal] = mapped_column(Numeric(5, 2))
    target_mastery: Mapped[Decimal] = mapped_column(Numeric(3, 2))
    position: Mapped[int]


class CatalogCheckEvent(Base):
    __tablename__ = "catalog_check_events"

    run_id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    seq: Mapped[int] = mapped_column(primary_key=True)
    kind: Mapped[str] = mapped_column(String(16))
    data: Mapped[dict] = mapped_column(JSON)


class Document(Base):
    __tablename__ = "documents"
    __table_args__ = (
        UniqueConstraint("role_id", "source_path", "content_sha256", name="uq_documents_version"),
    )

    id: Mapped[int] = mapped_column(primary_key=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    source_path: Mapped[str] = mapped_column(Text)
    title: Mapped[str] = mapped_column(Text)
    content_sha256: Mapped[str] = mapped_column(String(64))
    active: Mapped[bool]


class Chunk(Base):
    __tablename__ = "chunks"

    id: Mapped[int] = mapped_column(primary_key=True)
    document_id: Mapped[int] = mapped_column(ForeignKey("documents.id"), index=True)
    heading: Mapped[str] = mapped_column(Text)
    start_line: Mapped[int]
    text: Mapped[str] = mapped_column(Text)


class User(Base):
    __tablename__ = "users"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    email: Mapped[str] = mapped_column(String(320), unique=True)
    password_hash: Mapped[str] = mapped_column(Text)
    account_role: Mapped[str] = mapped_column(String(16))


class LoginSession(Base):
    __tablename__ = "sessions"

    token_digest: Mapped[str] = mapped_column(String(64), primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class LearningProfile(Base):
    __tablename__ = "learning_profiles"
    __table_args__ = (
        CheckConstraint("daily_minutes BETWEEN 5 AND 480", name="ck_learning_profiles_daily_minutes"),
        CheckConstraint("level IN ('beginner', 'intermediate', 'advanced')", name="ck_learning_profiles_level"),
    )

    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    level: Mapped[str] = mapped_column(String(16))
    goal: Mapped[str] = mapped_column(String(500))
    daily_minutes: Mapped[int]
    preferences: Mapped[str] = mapped_column(String(500))


class DiagnosticAttempt(Base):
    __tablename__ = "diagnostic_attempts"
    __table_args__ = (
        UniqueConstraint("user_id", "start_key", name="uq_diagnostic_attempt_start"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    start_key: Mapped[UUID] = mapped_column(Uuid)
    questions: Mapped[list[dict]] = mapped_column(JSON)
    submit_key: Mapped[UUID | None] = mapped_column(Uuid)
    answers: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    result: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    submitted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))

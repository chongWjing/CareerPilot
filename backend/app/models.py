from datetime import datetime
from decimal import Decimal
from uuid import UUID

from sqlalchemy import (
    JSON,
    Boolean,
    CheckConstraint,
    DateTime,
    Float,
    ForeignKey,
    Integer,
    Numeric,
    String,
    Text,
    UniqueConstraint,
    Uuid,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.database import Base


class Role(Base):
    __tablename__ = "roles"

    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    name: Mapped[str] = mapped_column(String(120))
    owner_user_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=True, index=True
    )
    source_type: Mapped[str] = mapped_column(
        String(24), nullable=False, server_default="official", default="official"
    )
    jd_text: Mapped[str | None] = mapped_column(Text, nullable=True)
    create_request_digest: Mapped[str | None] = mapped_column(String(64), nullable=True)
    created_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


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
    embedding: Mapped[list[float] | None] = mapped_column(JSON, nullable=True)
    embedding_model: Mapped[str | None] = mapped_column(String(120), nullable=True)


class ImportBatch(Base):
    __tablename__ = "import_batches"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"), index=True)
    source_name: Mapped[str] = mapped_column(Text)
    source_type: Mapped[str] = mapped_column(String(24))
    status: Mapped[str] = mapped_column(String(24))
    doc_count: Mapped[int]
    chunk_count: Mapped[int]
    vectorized_count: Mapped[int]
    error_detail: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    finished_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class User(Base):
    __tablename__ = "users"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    email: Mapped[str] = mapped_column(String(320), unique=True)
    display_name: Mapped[str | None] = mapped_column(String(60), nullable=True)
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


class SkillMastery(Base):
    __tablename__ = "mastery"
    __table_args__ = (
        UniqueConstraint("user_id", "role_id", "skill_id", name="uq_mastery_user_role_skill"),
        CheckConstraint("score BETWEEN 0 AND 1", name="ck_mastery_score_range"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    skill_id: Mapped[str] = mapped_column(ForeignKey("skills.id"))
    score: Mapped[Decimal] = mapped_column(Numeric(4, 3))
    sample_count: Mapped[int]
    confidence: Mapped[str] = mapped_column(String(16))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class MasteryChange(Base):
    __tablename__ = "mastery_changes"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    skill_id: Mapped[str] = mapped_column(ForeignKey("skills.id"))
    source_type: Mapped[str] = mapped_column(String(24))
    source_id: Mapped[UUID] = mapped_column(Uuid)
    before_score: Mapped[Decimal] = mapped_column(Numeric(4, 3))
    after_score: Mapped[Decimal] = mapped_column(Numeric(4, 3))
    reason: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class TrainingPlan(Base):
    __tablename__ = "plans"
    __table_args__ = (
        UniqueConstraint("user_id", "replan_idempotency_key", name="uq_plans_user_replan_idempotency_key"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    version: Mapped[int]
    daily_minutes: Mapped[int]
    active: Mapped[bool] = mapped_column(Boolean)
    replan_reason: Mapped[str] = mapped_column(Text)
    replan_idempotency_key: Mapped[str | None] = mapped_column(String(128), nullable=True, default=None)
    replan_request_digest: Mapped[str | None] = mapped_column(String(64), nullable=True, default=None)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class TrainingTask(Base):
    __tablename__ = "tasks"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    plan_id: Mapped[UUID] = mapped_column(ForeignKey("plans.id", ondelete="CASCADE"), index=True)
    day: Mapped[int]
    skill_id: Mapped[str] = mapped_column(ForeignKey("skills.id"))
    task_type: Mapped[str] = mapped_column(String(24))
    title: Mapped[str] = mapped_column(String(200))
    activity: Mapped[str] = mapped_column(Text)
    minutes: Mapped[int]
    difficulty: Mapped[str] = mapped_column(String(16))
    source_path: Mapped[str | None] = mapped_column(Text, nullable=True)
    status: Mapped[str] = mapped_column(String(16))
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class Question(Base):
    __tablename__ = "questions"

    id: Mapped[str] = mapped_column(String(96), primary_key=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"), index=True)
    skill_id: Mapped[str] = mapped_column(ForeignKey("skills.id"), index=True)
    question_type: Mapped[str] = mapped_column(String(24))
    difficulty: Mapped[str] = mapped_column(String(16))
    prompt: Mapped[str] = mapped_column(Text)
    options: Mapped[list[dict] | None] = mapped_column(JSON, nullable=True)
    correct_option_id: Mapped[str | None] = mapped_column(String(16), nullable=True)
    rubric: Mapped[list[dict] | None] = mapped_column(JSON, nullable=True)
    explanation: Mapped[str] = mapped_column(Text)
    source_path: Mapped[str | None] = mapped_column(Text, nullable=True)
    error_tags: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    review_status: Mapped[str] = mapped_column(String(16))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class DiagnosticAttempt(Base):
    __tablename__ = "diagnostic_attempts"
    __table_args__ = (
        UniqueConstraint("user_id", "start_key", name="uq_diagnostic_attempt_start"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    kind: Mapped[str] = mapped_column(String(24), default="diagnostic")
    task_id: Mapped[UUID | None] = mapped_column(ForeignKey("tasks.id", ondelete="SET NULL"), nullable=True)
    start_key: Mapped[UUID] = mapped_column(Uuid)
    questions: Mapped[list[dict]] = mapped_column(JSON)
    submit_key: Mapped[UUID | None] = mapped_column(Uuid)
    answers: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    result: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    submitted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class MistakeEntry(Base):
    __tablename__ = "mistakes"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    skill_id: Mapped[str] = mapped_column(ForeignKey("skills.id"))
    question_id: Mapped[str] = mapped_column(String(96))
    attempt_id: Mapped[UUID] = mapped_column(ForeignKey("diagnostic_attempts.id", ondelete="CASCADE"))
    prompt: Mapped[str] = mapped_column(Text)
    selected_answer: Mapped[str] = mapped_column(Text)
    correct_answer: Mapped[str] = mapped_column(Text)
    explanation: Mapped[str] = mapped_column(Text)
    error_tags: Mapped[list[str]] = mapped_column(JSON)
    resolved: Mapped[bool] = mapped_column(Boolean)
    stability: Mapped[float] = mapped_column(Float, default=0.4)
    difficulty: Mapped[float] = mapped_column(Float, default=5.5)
    reps: Mapped[int] = mapped_column(Integer, default=0)
    lapses: Mapped[int] = mapped_column(Integer, default=1)
    last_reviewed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True, default=None)
    next_review_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True, default=None)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class AgentRun(Base):
    __tablename__ = "agent_runs"
    __table_args__ = (
        UniqueConstraint("user_id", "start_key", name="uq_agent_run_start"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    task_id: Mapped[UUID] = mapped_column(ForeignKey("tasks.id", ondelete="CASCADE"), index=True)
    retry_of_run_id: Mapped[UUID | None] = mapped_column(Uuid, nullable=True)
    start_key: Mapped[UUID] = mapped_column(Uuid)
    status: Mapped[str] = mapped_column(String(24))
    stage: Mapped[str] = mapped_column(String(32))
    rework_count: Mapped[int]
    result_summary: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    error_message: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class AgentEvent(Base):
    __tablename__ = "agent_events"

    run_id: Mapped[UUID] = mapped_column(ForeignKey("agent_runs.id", ondelete="CASCADE"), primary_key=True)
    seq: Mapped[int] = mapped_column(primary_key=True)
    kind: Mapped[str] = mapped_column(String(24))
    stage: Mapped[str] = mapped_column(String(32))
    data: Mapped[dict] = mapped_column(JSON)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class LearningResource(Base):
    __tablename__ = "resources"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    run_id: Mapped[UUID] = mapped_column(ForeignKey("agent_runs.id", ondelete="CASCADE"), unique=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    skill_id: Mapped[str] = mapped_column(ForeignKey("skills.id"))
    task_id: Mapped[UUID] = mapped_column(ForeignKey("tasks.id", ondelete="CASCADE"))
    title: Mapped[str] = mapped_column(String(240))
    lecture_markdown: Mapped[str] = mapped_column(Text)
    case_guide_markdown: Mapped[str] = mapped_column(Text)
    exercise_json: Mapped[dict] = mapped_column(JSON)
    review_report: Mapped[dict] = mapped_column(JSON)
    published: Mapped[bool] = mapped_column(Boolean)
    manual_review_note: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class ResourceCitation(Base):
    __tablename__ = "resource_citations"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    resource_id: Mapped[UUID] = mapped_column(ForeignKey("resources.id", ondelete="CASCADE"), index=True)
    citation_index: Mapped[int]
    chunk_id: Mapped[int | None] = mapped_column(ForeignKey("chunks.id", ondelete="SET NULL"), nullable=True)
    source_path: Mapped[str] = mapped_column(Text)
    title: Mapped[str] = mapped_column(Text)
    heading: Mapped[str] = mapped_column(Text)
    start_line: Mapped[int]
    snippet: Mapped[str] = mapped_column(Text)


class Conversation(Base):
    __tablename__ = "conversations"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    role_id: Mapped[str] = mapped_column(ForeignKey("roles.id"))
    title: Mapped[str] = mapped_column(String(200))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class ConversationMessage(Base):
    __tablename__ = "messages"
    __table_args__ = (
        UniqueConstraint("conversation_id", "client_message_id", "role", name="uq_conversation_client_msg_role"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    conversation_id: Mapped[UUID] = mapped_column(ForeignKey("conversations.id", ondelete="CASCADE"), index=True)
    client_message_id: Mapped[UUID] = mapped_column(Uuid)
    role: Mapped[str] = mapped_column(String(16))
    content: Mapped[str] = mapped_column(Text)
    citations: Mapped[list[dict] | None] = mapped_column(JSON, nullable=True)
    retrieval_mode: Mapped[str | None] = mapped_column(String(24), nullable=True)
    status: Mapped[str] = mapped_column(String(16))
    error_detail: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))

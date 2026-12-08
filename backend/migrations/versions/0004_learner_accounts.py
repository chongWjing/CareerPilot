"""Add learner accounts, bearer sessions and learning profiles."""

import sqlalchemy as sa
from alembic import op

revision = "0004"
down_revision = "0003"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "users",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("email", sa.String(320), unique=True, nullable=False),
        sa.Column("password_hash", sa.Text(), nullable=False),
        sa.Column("account_role", sa.String(16), nullable=False),
    )
    op.create_table(
        "sessions",
        sa.Column("token_digest", sa.String(64), primary_key=True),
        sa.Column("user_id", sa.Uuid(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("revoked_at", sa.DateTime(timezone=True)),
    )
    op.create_index("ix_sessions_user_id", "sessions", ["user_id"])
    op.create_table(
        "learning_profiles",
        sa.Column("user_id", sa.Uuid(), sa.ForeignKey("users.id", ondelete="CASCADE"), primary_key=True),
        sa.Column("role_id", sa.String(64), sa.ForeignKey("roles.id"), nullable=False),
        sa.Column("level", sa.String(16), nullable=False),
        sa.Column("goal", sa.String(500), nullable=False),
        sa.Column("daily_minutes", sa.Integer(), nullable=False),
        sa.Column("preferences", sa.String(500), nullable=False),
        sa.CheckConstraint("daily_minutes BETWEEN 5 AND 480", name="ck_learning_profiles_daily_minutes"),
        sa.CheckConstraint("level IN ('beginner', 'intermediate', 'advanced')", name="ck_learning_profiles_level"),
    )


def downgrade() -> None:
    op.drop_table("learning_profiles")
    op.drop_table("sessions")
    op.drop_table("users")

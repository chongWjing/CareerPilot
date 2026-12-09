"""Persist diagnostic question snapshots, answers and resulting plans."""

import sqlalchemy as sa
from alembic import op

revision = "0005"
down_revision = "0004"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "diagnostic_attempts",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("user_id", sa.Uuid(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("role_id", sa.String(64), sa.ForeignKey("roles.id"), nullable=False),
        sa.Column("start_key", sa.Uuid(), nullable=False),
        sa.Column("questions", sa.JSON(), nullable=False),
        sa.Column("submit_key", sa.Uuid()),
        sa.Column("answers", sa.JSON()),
        sa.Column("result", sa.JSON()),
        sa.Column("submitted_at", sa.DateTime(timezone=True)),
        sa.UniqueConstraint("user_id", "start_key", name="uq_diagnostic_attempt_start"),
    )


def downgrade() -> None:
    op.drop_table("diagnostic_attempts")

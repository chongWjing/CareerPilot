"""Add FSRS spaced-repetition scheduling fields to mistakes."""

import sqlalchemy as sa
from alembic import op

revision = "0007"
down_revision = "0006"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "mistakes",
        sa.Column("stability", sa.Float(), nullable=False, server_default=sa.text("0.4")),
    )
    op.add_column(
        "mistakes",
        sa.Column("difficulty", sa.Float(), nullable=False, server_default=sa.text("5.5")),
    )
    op.add_column(
        "mistakes",
        sa.Column("reps", sa.Integer(), nullable=False, server_default=sa.text("0")),
    )
    op.add_column(
        "mistakes",
        sa.Column("lapses", sa.Integer(), nullable=False, server_default=sa.text("1")),
    )
    op.add_column(
        "mistakes",
        sa.Column("last_reviewed_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.add_column(
        "mistakes",
        sa.Column("next_review_at", sa.DateTime(timezone=True), nullable=True),
    )


def downgrade() -> None:
    op.drop_column("mistakes", "next_review_at")
    op.drop_column("mistakes", "last_reviewed_at")
    op.drop_column("mistakes", "lapses")
    op.drop_column("mistakes", "reps")
    op.drop_column("mistakes", "difficulty")
    op.drop_column("mistakes", "stability")

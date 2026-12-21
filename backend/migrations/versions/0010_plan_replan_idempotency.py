"""Add replan idempotency key and request digest to plans."""

import sqlalchemy as sa
from alembic import op

revision = "0010"
down_revision = "0009"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "plans",
        sa.Column("replan_idempotency_key", sa.String(length=128), nullable=True),
    )
    op.add_column(
        "plans",
        sa.Column("replan_request_digest", sa.String(length=64), nullable=True),
    )
    op.create_unique_constraint(
        "uq_plans_user_replan_idempotency_key",
        "plans",
        ["user_id", "replan_idempotency_key"],
    )


def downgrade() -> None:
    op.drop_constraint("uq_plans_user_replan_idempotency_key", "plans", type_="unique")
    op.drop_column("plans", "replan_request_digest")
    op.drop_column("plans", "replan_idempotency_key")

"""Add create_request_digest column to roles for durable idempotency conflict checks."""

import sqlalchemy as sa
from alembic import op

revision = "0009"
down_revision = "0008"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "roles",
        sa.Column("create_request_digest", sa.String(length=64), nullable=True),
    )


def downgrade() -> None:
    op.drop_column("roles", "create_request_digest")

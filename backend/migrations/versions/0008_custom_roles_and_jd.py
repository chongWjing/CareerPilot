"""Add custom role ownership, source type, and JD fields to roles."""

import sqlalchemy as sa
from alembic import op

revision = "0008"
down_revision = "0007"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "roles",
        sa.Column(
            "owner_user_id",
            sa.Uuid(),
            sa.ForeignKey("users.id", ondelete="CASCADE"),
            nullable=True,
        ),
    )
    op.add_column(
        "roles",
        sa.Column(
            "source_type",
            sa.String(length=24),
            nullable=False,
            server_default="official",
        ),
    )
    op.add_column(
        "roles",
        sa.Column("jd_text", sa.Text(), nullable=True),
    )
    op.add_column(
        "roles",
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("ix_roles_owner_user_id", "roles", ["owner_user_id"], unique=False)


def downgrade() -> None:
    op.drop_index("ix_roles_owner_user_id", table_name="roles")
    op.drop_column("roles", "created_at")
    op.drop_column("roles", "jd_text")
    op.drop_column("roles", "source_type")
    op.drop_column("roles", "owner_user_id")

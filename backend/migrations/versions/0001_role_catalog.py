"""Create the role and skill catalog."""

import sqlalchemy as sa
from alembic import op

revision = "0001"
down_revision = None
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "roles",
        sa.Column("id", sa.String(64), primary_key=True),
        sa.Column("name", sa.String(120), nullable=False),
    )
    op.create_table(
        "skills",
        sa.Column("id", sa.String(96), primary_key=True),
        sa.Column("name", sa.String(120), nullable=False),
    )
    op.create_table(
        "role_skills",
        sa.Column("role_id", sa.String(64), sa.ForeignKey("roles.id"), primary_key=True),
        sa.Column("skill_id", sa.String(96), sa.ForeignKey("skills.id"), primary_key=True),
        sa.Column("weight", sa.Numeric(5, 2), nullable=False),
        sa.Column("target_mastery", sa.Numeric(3, 2), nullable=False),
        sa.Column("position", sa.Integer(), nullable=False),
        sa.CheckConstraint("weight > 0", name="ck_role_skills_positive_weight"),
        sa.CheckConstraint(
            "target_mastery BETWEEN 0 AND 1",
            name="ck_role_skills_target_mastery_range",
        ),
        sa.CheckConstraint("position > 0", name="ck_role_skills_positive_position"),
    )


def downgrade() -> None:
    op.drop_table("role_skills")
    op.drop_table("skills")
    op.drop_table("roles")

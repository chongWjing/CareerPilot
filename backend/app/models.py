from decimal import Decimal

from sqlalchemy import CheckConstraint, ForeignKey, Numeric, String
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

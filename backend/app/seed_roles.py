import json
from decimal import Decimal
from pathlib import Path

from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from app.database import engine
from app.models import Role, RoleSkill, Skill

SEED_PATH = Path(__file__).resolve().parents[1] / "data" / "roles.json"


def seed_roles_with_session(
    session: Session,
    seed_path: Path = SEED_PATH,
    *,
    only_missing: bool = False,
) -> int:
    """Idempotently upsert roles, skills, and role_skills using an existing session."""
    roles = json.loads(seed_path.read_text(encoding="utf-8"), parse_float=Decimal)

    for role in roles:
        role_insert = insert(Role).values(id=role["id"], name=role["name"])
        if only_missing:
            session.execute(role_insert.on_conflict_do_nothing(index_elements=[Role.id]))
        else:
            session.execute(
                role_insert.on_conflict_do_update(
                    index_elements=[Role.id],
                    set_={"name": role_insert.excluded.name},
                )
            )

        for position, skill in enumerate(role["skills"], start=1):
            skill_insert = insert(Skill).values(id=skill["id"], name=skill["name"])
            if only_missing:
                session.execute(skill_insert.on_conflict_do_nothing(index_elements=[Skill.id]))
            else:
                session.execute(
                    skill_insert.on_conflict_do_update(
                        index_elements=[Skill.id],
                        set_={"name": skill_insert.excluded.name},
                    )
                )

            link_insert = insert(RoleSkill).values(
                role_id=role["id"],
                skill_id=skill["id"],
                weight=skill["weight"],
                target_mastery=skill["target_mastery"],
                position=position,
            )
            if only_missing:
                session.execute(
                    link_insert.on_conflict_do_nothing(
                        index_elements=[RoleSkill.role_id, RoleSkill.skill_id]
                    )
                )
            else:
                session.execute(
                    link_insert.on_conflict_do_update(
                        index_elements=[RoleSkill.role_id, RoleSkill.skill_id],
                        set_={
                            "weight": link_insert.excluded.weight,
                            "target_mastery": link_insert.excluded.target_mastery,
                            "position": link_insert.excluded.position,
                        },
                    )
                )

    session.flush()
    return len(roles)


def seed_roles() -> None:
    with Session(engine) as session, session.begin():
        count = seed_roles_with_session(session)

    print(f"Imported {count} role(s).")


if __name__ == "__main__":
    seed_roles()

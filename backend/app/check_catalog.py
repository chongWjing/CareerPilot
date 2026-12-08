"""Run a local check against the imported role catalog."""

import argparse
from uuid import UUID, uuid4

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.database import engine
from app.models import CatalogCheckEvent, Role, RoleSkill


def record(run_id: UUID, seq: int, kind: str, **data: str | int) -> None:
    with Session(engine) as session, session.begin():
        session.add(CatalogCheckEvent(run_id=run_id, seq=seq, kind=kind, data=data))


def check_catalog(role_id: str) -> bool:
    run_id = uuid4()
    record(run_id, 1, "progress", status="running", stage="read_role", role_id=role_id)
    print(run_id, flush=True)

    with Session(engine) as session:
        role = session.get(Role, role_id)
        if role is None:
            record(run_id, 2, "failed", status="failed", role_id=role_id, reason="role_not_found")
            return False

    record(run_id, 2, "progress", status="running", stage="check_skills", role_id=role_id)
    with Session(engine) as session:
        positions = session.scalars(
            select(RoleSkill.position).where(RoleSkill.role_id == role_id).order_by(RoleSkill.position)
        ).all()

    if not positions or positions != list(range(1, len(positions) + 1)):
        record(run_id, 3, "failed", status="failed", role_id=role_id, reason="invalid_skill_positions")
        return False

    record(run_id, 3, "done", status="completed", role_id=role_id, skill_count=len(positions))
    return True


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("role_id")
    raise SystemExit(0 if check_catalog(parser.parse_args().role_id) else 1)

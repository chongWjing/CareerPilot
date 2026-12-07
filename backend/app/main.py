import logging
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session

from app.database import get_session
from app.models import Role, RoleSkill, Skill

app = FastAPI(title="CareerPilot API", version="0.1.0")
DatabaseSession = Annotated[Session, Depends(get_session)]
logger = logging.getLogger(__name__)


class HealthStatus(BaseModel):
    status: Literal["ok", "unavailable"]


class RoleSummary(BaseModel):
    id: str
    name: str


class SkillSummary(BaseModel):
    id: str
    name: str
    weight: float
    target_mastery: float


@app.exception_handler(SQLAlchemyError)
async def database_unavailable(_request: Request, error: SQLAlchemyError) -> JSONResponse:
    logger.warning("Database request failed (%s)", type(error).__name__)
    return JSONResponse(
        status_code=503,
        content={"code": "database_unavailable", "message": "数据库暂不可用"},
    )


@app.get("/api/v1/health/live")
def liveness() -> HealthStatus:
    return HealthStatus(status="ok")


@app.get(
    "/api/v1/health/ready",
    response_model=HealthStatus,
    responses={503: {"model": HealthStatus}},
)
def readiness(session: DatabaseSession) -> HealthStatus | JSONResponse:
    try:
        session.execute(select(Role.id).limit(1))
    except SQLAlchemyError:
        return JSONResponse(status_code=503, content={"status": "unavailable"})

    return HealthStatus(status="ok")


@app.get("/api/v1/roles")
def list_roles(session: DatabaseSession) -> list[RoleSummary]:
    roles = session.scalars(select(Role).order_by(Role.id))
    return [RoleSummary(id=role.id, name=role.name) for role in roles]


@app.get("/api/v1/roles/{role_id}/skills", response_model=list[SkillSummary])
def list_role_skills(role_id: str, session: DatabaseSession) -> list[SkillSummary] | JSONResponse:
    if session.get(Role, role_id) is None:
        return JSONResponse(
            status_code=404,
            content={"code": "role_not_found", "message": "岗位不存在"},
        )

    skills = session.execute(
        select(Skill, RoleSkill)
        .join(RoleSkill, RoleSkill.skill_id == Skill.id)
        .where(RoleSkill.role_id == role_id)
        .order_by(RoleSkill.position, Skill.id)
    )
    return [
        SkillSummary(
            id=skill.id,
            name=skill.name,
            weight=float(link.weight),
            target_mastery=float(link.target_mastery),
        )
        for skill, link in skills
    ]

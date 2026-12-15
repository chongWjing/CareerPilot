import logging
import os
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session

from app.admin_api import router as admin_router
from app.custom_role_api import router as custom_role_router
from app.database import get_session
from app.diagnostic_api import router as diagnostic_router
from app.learner_api import OptionalSession, router as learner_router
from app.models import Role, RoleSkill, Skill
from app.plan_api import router as plan_router
from app.quiz_api import router as quiz_router
from app.rag_hybrid import RetrievalMode, search_role_knowledge
from app.runs_api import _runs_lifespan
from app.runs_api import router as runs_router
from app.tutor_api import router as tutor_router

OPENAPI_TAGS = [
    {"name": "System", "description": "服务存活与数据库就绪状态检查。"},
    {"name": "Catalog & Knowledge", "description": "岗位目录、能力权重与岗位知识库混合检索。"},
    {"name": "Auth & Profile", "description": "学员注册、登录、会话注销与学习画像管理。"},
    {"name": "Custom Roles & JD", "description": "私有自定义岗位建模、DeepSeek 题库生成与招聘 JD 能力匹配。"},
    {"name": "Assessment", "description": "基线诊断、阶段测验、实战案例列表与提交评分。"},
    {"name": "Training Plan & Progress", "description": "能力掌握度、错题本、学习报告与 7 天训练计划。"},
    {"name": "AI Tutor", "description": "基于岗位知识库引用约束的 AI 助教多轮对话与 SSE 流式问答。"},
    {"name": "Agent Runs & Resources", "description": "多智能体课程生成任务、SSE 事件重放、讲义资源与引用溯源。"},
    {"name": "Admin", "description": "管理员认证、知识库上传、题库审核、运行审核、案例人工复核与评测结果。"},
]

app = FastAPI(
    title="CareerPilot API",
    description="CareerPilot AI 岗位能力诊断、7 天个性化训练计划、AI 助教与教研管理后端服务。",
    version="1.0.0",
    openapi_tags=OPENAPI_TAGS,
    lifespan=_runs_lifespan,
)
app.include_router(learner_router)
app.include_router(custom_role_router)
app.include_router(diagnostic_router)
app.include_router(plan_router)
app.include_router(quiz_router)
app.include_router(admin_router)
app.include_router(runs_router)
app.include_router(tutor_router)
if os.getenv("CAREERPILOT_ENABLE_DEV_STREAM") == "1":
    from app.catalog_check_api import router as catalog_check_router

    app.include_router(catalog_check_router)

DatabaseSession = Annotated[Session, Depends(get_session)]
logger = logging.getLogger(__name__)


class HealthStatus(BaseModel):
    status: Literal["ok", "unavailable"]


class RoleSummary(BaseModel):
    id: str
    name: str
    is_custom: bool = False
    source_type: str = "official"


class SkillSummary(BaseModel):
    id: str
    name: str
    weight: float
    target_mastery: float


class KnowledgeHit(BaseModel):
    chunk_id: int
    document_id: int
    source_path: str
    content_sha256: str
    title: str
    heading: str
    start_line: int
    text: str


@app.exception_handler(RequestValidationError)
async def invalid_request(_request: Request, error: RequestValidationError) -> JSONResponse:
    return JSONResponse(
        status_code=422,
        content={"detail": [
            {"loc": issue["loc"], "type": issue["type"], "msg": issue["msg"]}
            for issue in error.errors()
        ]},
    )


@app.exception_handler(SQLAlchemyError)
async def database_unavailable(_request: Request, error: SQLAlchemyError) -> JSONResponse:
    logger.warning("Database request failed (%s)", type(error).__name__)
    return JSONResponse(
        status_code=503,
        content={"code": "database_unavailable", "message": "数据库暂不可用"},
    )


@app.get("/api/v1/health/live", tags=["System"], summary="服务存活探针")
def liveness() -> HealthStatus:
    return HealthStatus(status="ok")


@app.get(
    "/api/v1/health/ready",
    response_model=HealthStatus,
    responses={503: {"model": HealthStatus}},
    tags=["System"],
    summary="服务就绪探针",
)
def readiness(session: DatabaseSession) -> HealthStatus | JSONResponse:
    try:
        session.execute(select(Role.id).limit(1))
    except SQLAlchemyError:
        return JSONResponse(status_code=503, content={"status": "unavailable"})

    return HealthStatus(status="ok")


@app.get("/api/v1/roles", tags=["Catalog & Knowledge"], summary="获取岗位列表")
def list_roles(session: DatabaseSession, login_session: OptionalSession) -> list[RoleSummary]:
    official_roles = list(
        session.scalars(
            select(Role).where(Role.owner_user_id.is_(None)).order_by(Role.id)
        )
    )
    custom_roles: list[Role] = []
    if login_session is not None:
        custom_roles = list(
            session.scalars(
                select(Role)
                .where(Role.owner_user_id == login_session.user_id)
                .order_by(Role.created_at.desc().nulls_last(), Role.id)
            )
        )
    return [
        RoleSummary(
            id=role.id,
            name=role.name,
            is_custom=role.owner_user_id is not None,
            source_type=role.source_type or ("custom" if role.owner_user_id else "official"),
        )
        for role in [*official_roles, *custom_roles]
    ]


@app.get(
    "/api/v1/roles/{role_id}/skills",
    response_model=list[SkillSummary],
    tags=["Catalog & Knowledge"],
    summary="获取岗位能力项及目标掌握度",
)
def list_role_skills(
    role_id: str,
    session: DatabaseSession,
    login_session: OptionalSession,
) -> list[SkillSummary] | JSONResponse:
    role = session.get(Role, role_id)
    if role is None or (
        role.owner_user_id is not None
        and (login_session is None or role.owner_user_id != login_session.user_id)
    ):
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


@app.get(
    "/api/v1/roles/{role_id}/knowledge/search",
    response_model=list[KnowledgeHit],
    tags=["Catalog & Knowledge"],
    summary="检索岗位知识库片段",
)
async def search_knowledge(
    role_id: str,
    session: DatabaseSession,
    login_session: OptionalSession,
    q: Annotated[str, Query(min_length=1, max_length=100)],
    limit: Annotated[int, Query(ge=1, le=20)] = 5,
    mode: RetrievalMode = "auto",
) -> list[KnowledgeHit] | JSONResponse:
    phrase = q.strip()
    if not phrase:
        return JSONResponse(status_code=422, content={"code": "empty_query", "message": "请输入关键词"})
    role = session.get(Role, role_id)
    if role is None or (
        role.owner_user_id is not None
        and (login_session is None or role.owner_user_id != login_session.user_id)
    ):
        return JSONResponse(status_code=404, content={"code": "role_not_found", "message": "岗位不存在"})

    bundle = await search_role_knowledge(session, role_id, phrase, limit=limit, mode=mode)
    return [
        KnowledgeHit(
            chunk_id=item["chunk_id"],
            document_id=item["document_id"],
            source_path=item["source_path"],
            content_sha256=item["content_sha256"],
            title=item["title"],
            heading=item["heading"],
            start_line=item["start_line"],
            text=item["text"],
        )
        for item in bundle["results"]
    ]

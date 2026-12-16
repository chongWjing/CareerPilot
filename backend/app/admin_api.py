"""Admin authentication, knowledge upload, question review, run audit, and evaluation results."""

import asyncio
import inspect
import io
import json
import re
from datetime import UTC, datetime
from hashlib import sha256
from pathlib import Path
from typing import Annotated, Any, Literal
from uuid import UUID, uuid4

from argon2.exceptions import VerifyMismatchError
from fastapi import APIRouter, Depends, File, Form, HTTPException, Query, Request, Response, UploadFile
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, ConfigDict, Field, SecretStr, StringConstraints
from pypdf import PdfReader
from sqlalchemy import case, func, select
from sqlalchemy.orm import Session

from app.config import has_embedding_key
from app.database import get_session
from app.import_knowledge import ATX_HEADING, FENCE, Section
from app.learner_api import (
    issue_session,
    limit_attempts,
    passwords,
    token_digest,
    unknown_user_hash,
)
from app.models import (
    AgentEvent,
    AgentRun,
    Chunk,
    Document,
    DiagnosticAttempt,
    ImportBatch,
    LearningProfile,
    LearningResource,
    LoginSession,
    Question,
    ResourceCitation,
    Role,
    RoleSkill,
    Skill,
    TrainingTask,
    User,
)
from app.question_seed import ensure_bootstrap_admin
from app.plan_api import serialize_plan, sync_mastery_and_plan

router = APIRouter(prefix="/api/v1/admin", tags=["Admin"])
DatabaseSession = Annotated[Session, Depends(get_session)]
bearer = HTTPBearer(auto_error=False)
ADMIN_COOKIE_NAME = "careerpilot_admin_session"
MAX_UPLOAD_BYTES = 20 * 1024 * 1024
EVALUATION_RESULTS_DIRS = (
    Path("/evaluation/results"),
    Path(__file__).resolve().parents[2] / "evaluation" / "results",
)


class AdminCredentials(BaseModel):
    model_config = ConfigDict(extra="forbid")

    email: Annotated[
        str,
        StringConstraints(
            strip_whitespace=True,
            min_length=3,
            max_length=320,
            pattern=r"^[^@\s]+@[^@\s]+\.[^@\s]+$",
        ),
    ]
    password: Annotated[SecretStr, Field(min_length=8, max_length=128)]


class CreateQuestionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: Annotated[str | None, StringConstraints(strip_whitespace=True, min_length=1, max_length=96)] = None
    role_id: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=64)]
    skill_id: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=96)]
    question_type: Literal["mcq", "practical_case"]
    difficulty: Literal["basic", "medium", "challenge"] = "medium"
    prompt: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1)]
    options: list[dict[str, Any]] | None = None
    correct_option_id: str | None = None
    rubric: list[dict[str, Any]] | None = None
    explanation: str = ""
    source_path: str | None = None
    error_tags: dict[str, Any] | list[str] | None = None
    review_status: Literal["draft", "approved", "rejected"] = "draft"


class PatchQuestionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    review_status: Literal["draft", "approved", "rejected"] | None = None
    difficulty: Literal["basic", "medium", "challenge"] | None = None
    prompt: Annotated[str | None, StringConstraints(strip_whitespace=True, min_length=1)] = None
    options: list[dict[str, Any]] | None = None
    correct_option_id: str | None = None
    rubric: list[dict[str, Any]] | None = None
    explanation: str | None = None
    source_path: str | None = None
    error_tags: dict[str, Any] | list[str] | None = None


class ReviewRunRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    action: Literal["approve", "reject"]
    note: str = ""


def _resolve_raw_token(
    request: Request,
    credentials: HTTPAuthorizationCredentials | None,
) -> str | None:
    if credentials and credentials.credentials:
        return credentials.credentials
    cookie_val = request.cookies.get(ADMIN_COOKIE_NAME)
    return cookie_val.strip() if cookie_val else None


def require_admin_session(
    request: Request,
    session: DatabaseSession,
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)],
) -> LoginSession:
    raw_token = _resolve_raw_token(request, credentials)
    if raw_token and len(raw_token) == 43:
        login = session.get(LoginSession, token_digest(raw_token))
        if login and login.revoked_at is None:
            expires_at = login.expires_at if login.expires_at.tzinfo else login.expires_at.replace(tzinfo=UTC)
            if expires_at > datetime.now(UTC):
                user = session.get(User, login.user_id)
                if user is None or user.account_role != "admin":
                    raise HTTPException(403, "需要管理员权限")
                return login
    raise HTTPException(401, "请重新登录", headers={"WWW-Authenticate": "Bearer"})


def require_admin(
    session: DatabaseSession,
    login: Annotated[LoginSession, Depends(require_admin_session)],
) -> User:
    user = session.get(User, login.user_id)
    if user is None or user.account_role != "admin":
        raise HTTPException(403, "需要管理员权限")
    return user


AdminSession = Annotated[LoginSession, Depends(require_admin_session)]
AdminUser = Annotated[User, Depends(require_admin)]


@router.post("/auth/login", dependencies=[Depends(limit_attempts)])
def admin_login(
    payload: AdminCredentials,
    request: Request,
    session: DatabaseSession,
    response: Response,
) -> dict:
    has_admin = session.scalar(select(User.id).where(User.account_role == "admin").limit(1))
    if has_admin is None:
        ensure_bootstrap_admin(session)
        session.commit()

    user = session.scalar(select(User).where(User.email == payload.email.casefold()))
    password = payload.password.get_secret_value()
    try:
        passwords.verify(user.password_hash if user else unknown_user_hash, password)
    except VerifyMismatchError:
        raise HTTPException(401, "邮箱或密码不正确") from None
    if user is None:
        raise HTTPException(401, "邮箱或密码不正确")
    if user.account_role != "admin":
        raise HTTPException(403, "需要管理员权限")
    if passwords.check_needs_rehash(user.password_hash):
        user.password_hash = passwords.hash(password)

    token = issue_session(session, user, response)
    response.set_cookie(
        key=ADMIN_COOKIE_NAME,
        value=token.access_token,
        httponly=True,
        samesite="lax",
        secure=request.url.scheme == "https",
        max_age=7 * 24 * 3600,
        path="/",
    )
    return {
        "access_token": token.access_token,
        "token_type": token.token_type,
        "expires_at": token.expires_at.isoformat(),
        "email": user.email,
        "account_role": user.account_role,
    }


@router.post("/auth/logout", status_code=204)
def admin_logout(session: DatabaseSession, login: AdminSession, response: Response) -> None:
    login.revoked_at = datetime.now(UTC)
    session.commit()
    response.delete_cookie(ADMIN_COOKIE_NAME, path="/")


@router.get("/me")
@router.get("/auth/me")
def admin_me(admin: AdminUser) -> dict:
    return {
        "id": str(admin.id),
        "email": admin.email,
        "account_role": admin.account_role,
    }


@router.get("/roles")
def admin_list_roles(session: DatabaseSession, _admin: AdminUser) -> dict:
    roles = list(session.scalars(select(Role).where(Role.owner_user_id.is_(None)).order_by(Role.id)))
    skill_counts = dict(
        session.execute(
            select(RoleSkill.role_id, func.count(RoleSkill.skill_id)).group_by(RoleSkill.role_id)
        ).all()
    )
    doc_stats = session.execute(
        select(
            Document.role_id,
            func.count(Document.id),
            func.count(case((Document.active.is_(True), 1))),
        ).group_by(Document.role_id)
    ).all()
    doc_counts = {role_id: total for role_id, total, _ in doc_stats}
    active_doc_counts = {role_id: active for role_id, _, active in doc_stats}
    chunk_counts = dict(
        session.execute(
            select(Document.role_id, func.count(Chunk.id))
            .join(Chunk, Chunk.document_id == Document.id)
            .group_by(Document.role_id)
        ).all()
    )
    question_stats = session.execute(
        select(
            Question.role_id,
            func.count(Question.id),
            func.count(case((Question.review_status == "approved", 1))),
            func.count(case((Question.review_status == "draft", 1))),
        ).group_by(Question.role_id)
    ).all()
    question_counts = {role_id: total for role_id, total, _, _ in question_stats}
    approved_question_counts = {role_id: approved for role_id, _, approved, _ in question_stats}
    draft_question_counts = {role_id: draft for role_id, _, _, draft in question_stats}
    pending_case_review_counts = dict(
        session.execute(
            select(DiagnosticAttempt.role_id, func.count(DiagnosticAttempt.id))
            .join(Role, Role.id == DiagnosticAttempt.role_id)
            .where(
                Role.owner_user_id.is_(None),
                DiagnosticAttempt.kind == "practical_case",
                DiagnosticAttempt.submitted_at.is_not(None),
                DiagnosticAttempt.result["grading_mode"].as_string().in_(_PENDING_CASE_REVIEW_MODES),
            )
            .group_by(DiagnosticAttempt.role_id)
        ).all()
    )

    return {
        "items": [
            {
                "id": role.id,
                "name": role.name,
                "skill_count": int(skill_counts.get(role.id, 0)),
                "document_count": int(doc_counts.get(role.id, 0)),
                "active_document_count": int(active_doc_counts.get(role.id, 0)),
                "chunk_count": int(chunk_counts.get(role.id, 0)),
                "question_count": int(question_counts.get(role.id, 0)),
                "approved_question_count": int(approved_question_counts.get(role.id, 0)),
                "draft_question_count": int(draft_question_counts.get(role.id, 0)),
                "pending_question_count": int(draft_question_counts.get(role.id, 0)),
                "pending_case_review_count": int(pending_case_review_counts.get(role.id, 0)),
            }
            for role in roles
        ]
    }


def _serialize_document_row(
    doc: Document,
    chunk_count: int,
    vectorized_count: int,
) -> dict:
    return {
        "id": doc.id,
        "role_id": doc.role_id,
        "source_path": doc.source_path,
        "title": doc.title,
        "content_sha256": doc.content_sha256,
        "active": doc.active,
        "chunk_count": int(chunk_count),
        "vectorized_count": int(vectorized_count),
    }


def _serialize_import_batch(batch: ImportBatch) -> dict:
    return {
        "id": str(batch.id),
        "role_id": batch.role_id,
        "source_name": batch.source_name,
        "source_type": batch.source_type,
        "status": batch.status,
        "doc_count": batch.doc_count,
        "chunk_count": batch.chunk_count,
        "vectorized_count": batch.vectorized_count,
        "error_detail": batch.error_detail,
        "created_at": batch.created_at.isoformat(),
        "finished_at": batch.finished_at.isoformat() if batch.finished_at else None,
    }


@router.get("/documents")
def admin_list_documents(
    session: DatabaseSession,
    _admin: AdminUser,
    role_id: str | None = None,
    limit: Annotated[int | None, Query(ge=1, le=500)] = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    clean_role = (role_id or "").strip()
    query = (
        select(
            Document,
            func.count(Chunk.id).label("chunk_count"),
            func.count(Chunk.embedding).label("vectorized_count"),
        )
        .join(Role, Role.id == Document.role_id)
        .outerjoin(Chunk, Chunk.document_id == Document.id)
        .where(Role.owner_user_id.is_(None))
        .group_by(Document.id)
    )
    if clean_role:
        query = query.where(Document.role_id == clean_role)

    ordered = query.order_by(Document.role_id.asc(), Document.id.desc())
    if offset:
        ordered = ordered.offset(offset)
    if limit is not None:
        ordered = ordered.limit(limit)
    rows = session.execute(ordered).all()
    return {
        "items": [
            _serialize_document_row(doc, chunk_count, vectorized_count)
            for doc, chunk_count, vectorized_count in rows
        ]
    }


@router.get("/imports")
def admin_list_imports(
    session: DatabaseSession,
    _admin: AdminUser,
    role_id: str | None = None,
    limit: Annotated[int | None, Query(ge=1, le=500)] = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    clean_role = (role_id or "").strip()
    query = select(ImportBatch).join(Role, Role.id == ImportBatch.role_id).where(Role.owner_user_id.is_(None))
    if clean_role:
        query = query.where(ImportBatch.role_id == clean_role)

    ordered = query.order_by(ImportBatch.created_at.desc(), ImportBatch.id.desc())
    if offset:
        ordered = ordered.offset(offset)
    if limit is not None:
        ordered = ordered.limit(limit)
    batches = list(session.scalars(ordered))
    return {"items": [_serialize_import_batch(batch) for batch in batches]}


def _decode_text_bytes(raw: bytes) -> str:
    for encoding in ("utf-8-sig", "utf-8", "gb18030"):
        try:
            return raw.decode(encoding)
        except UnicodeDecodeError:
            continue
    return raw.decode("utf-8", errors="replace")


def _parse_markdown_sections(text: str, default_title: str) -> tuple[str, list[Section]]:
    title = default_title
    found_title = False
    heading = default_title
    fence: str | None = None
    sections: list[Section] = []
    body: list[str] = []
    start_line = 1

    def save_section() -> None:
        content = "\n".join(body).strip()
        if content:
            sections.append(Section(heading, start_line, content))
        body.clear()

    for line_number, line in enumerate(text.splitlines(), start=1):
        marker = FENCE.match(line)
        if marker:
            run, suffix = marker.groups()
            if fence is None:
                fence = run
            elif run[0] == fence[0] and len(run) >= len(fence) and not suffix.strip():
                fence = None
        else:
            match = ATX_HEADING.match(line) if fence is None else None
            if match:
                save_section()
                level, heading_text = match.groups()
                heading = re.sub(r"[ \t]+#+$", "", heading_text).strip()
                if len(level) == 1 and not found_title:
                    title = heading
                    found_title = True
                continue

        if not body and not line.strip():
            continue
        if not body:
            start_line = line_number
        body.append(line)

    save_section()
    return title, sections


def _parse_text_sections(text: str, default_title: str, max_chars: int = 1000) -> list[Section]:
    sections: list[Section] = []
    buf: list[str] = []
    buf_len = 0
    start_line = 1

    def flush() -> None:
        nonlocal buf_len
        content = "\n".join(buf).strip()
        if content:
            sections.append(Section(default_title, start_line, content))
        buf.clear()
        buf_len = 0

    for line_number, line in enumerate(text.splitlines(), start=1):
        stripped = line.rstrip()
        if not stripped:
            if buf and buf_len >= max_chars // 2:
                flush()
            continue
        if not buf:
            start_line = line_number
        buf.append(stripped)
        buf_len += len(stripped) + 1
        if buf_len >= max_chars:
            flush()

    flush()
    return sections


def _parse_pdf_sections(raw: bytes) -> list[Section]:
    try:
        reader = PdfReader(io.BytesIO(raw))
    except Exception as exc:
        raise HTTPException(422, f"PDF 解析失败：{exc}") from exc

    sections: list[Section] = []
    for page_num, page in enumerate(reader.pages, start=1):
        extracted = (page.extract_text() or "").strip()
        if extracted:
            sections.append(Section(f"第 {page_num} 页", page_num, extracted))
    return sections


@router.post("/documents/upload", status_code=201)
def admin_upload_document(
    session: DatabaseSession,
    _admin: AdminUser,
    role_id: Annotated[str, Form()],
    file: Annotated[UploadFile, File()],
    title: Annotated[str, Form()] = "",
) -> dict:
    clean_role = role_id.strip()
    if session.get(Role, clean_role) is None:
        raise HTTPException(404, "岗位不存在")

    raw_name = (file.filename or "upload.txt").replace("\\", "/")
    filename = Path(raw_name).name
    if not filename or filename in {".", ".."}:
        filename = "upload.txt"
    ext = Path(filename).suffix.lower()
    if ext not in {".md", ".txt", ".pdf"}:
        file.file.close()
        raise HTTPException(422, "仅支持上传 .md、.txt、.pdf 文件")

    try:
        raw = file.file.read(MAX_UPLOAD_BYTES + 1)
    finally:
        file.file.close()
    if not raw:
        raise HTTPException(422, "上传文件为空")
    if len(raw) > MAX_UPLOAD_BYTES:
        raise HTTPException(413, "上传文件超过 20MB 限制")

    default_title = Path(filename).stem
    if ext == ".md":
        parsed_title, sections = _parse_markdown_sections(_decode_text_bytes(raw), default_title)
    elif ext == ".txt":
        parsed_title = default_title
        sections = _parse_text_sections(_decode_text_bytes(raw), default_title)
    else:
        parsed_title = default_title
        sections = _parse_pdf_sections(raw)

    if not sections:
        raise HTTPException(422, "未能从文件中解析出有效正文内容")

    doc_title = title.strip() or parsed_title
    source_path = f"uploads/{clean_role}/{filename}"
    content_sha256 = sha256(raw).hexdigest()
    now = datetime.now(UTC)

    same_source_docs = list(
        session.scalars(
            select(Document).where(
                Document.role_id == clean_role,
                Document.source_path == source_path,
            )
        )
    )
    existing_doc = next(
        (d for d in same_source_docs if d.content_sha256 == content_sha256),
        None,
    )
    for doc in same_source_docs:
        doc.active = doc.content_sha256 == content_sha256

    if existing_doc is None:
        document = Document(
            role_id=clean_role,
            source_path=source_path,
            title=doc_title,
            content_sha256=content_sha256,
            active=True,
        )
        session.add(document)
        session.flush()
        chunks = [
            Chunk(
                document_id=document.id,
                heading=section.heading,
                start_line=section.start_line,
                text=section.text,
            )
            for section in sections
        ]
        session.add_all(chunks)
        session.flush()
    else:
        document = existing_doc
        document.title = doc_title
        document.active = True
        chunks = list(session.scalars(select(Chunk).where(Chunk.document_id == document.id)))

    vectorized_count = sum(1 for chunk in chunks if chunk.embedding is not None)
    error_detail: str | None = None
    if has_embedding_key():
        try:
            from app.rag_hybrid import embed_document_chunks
        except ImportError:
            embed_document_chunks = None
        if callable(embed_document_chunks):
            try:
                res = embed_document_chunks(session, document.id)
                if inspect.isawaitable(res):
                    res = asyncio.run(res)
                if isinstance(res, int):
                    vectorized_count = res
                else:
                    vectorized_count = int(
                        session.scalar(
                            select(func.count(Chunk.embedding)).where(Chunk.document_id == document.id)
                        )
                        or 0
                    )
            except Exception as exc:
                error_detail = f"向量化失败（已保留文本切块）：{exc}"

    batch = ImportBatch(
        id=uuid4(),
        role_id=clean_role,
        source_name=filename,
        source_type=ext.lstrip("."),
        status="completed",
        doc_count=1,
        chunk_count=len(chunks),
        vectorized_count=vectorized_count,
        error_detail=error_detail,
        created_at=now,
        finished_at=datetime.now(UTC),
    )
    session.add(batch)
    session.flush()
    result = {
        "document": _serialize_document_row(document, len(chunks), vectorized_count),
        "import_batch": _serialize_import_batch(batch),
    }
    session.commit()
    return result


def _serialize_question(question: Question, skill_name: str) -> dict:
    return {
        "id": question.id,
        "role_id": question.role_id,
        "skill_id": question.skill_id,
        "skill_name": skill_name,
        "question_type": question.question_type,
        "difficulty": question.difficulty,
        "prompt": question.prompt,
        "options": question.options,
        "correct_option_id": question.correct_option_id,
        "rubric": question.rubric,
        "explanation": question.explanation,
        "source_path": question.source_path,
        "error_tags": question.error_tags,
        "review_status": question.review_status,
        "created_at": question.created_at.isoformat(),
    }


@router.get("/questions")
def admin_list_questions(
    session: DatabaseSession,
    _admin: AdminUser,
    role_id: str | None = None,
    question_type: str | None = None,
    review_status: str | None = None,
    limit: Annotated[int | None, Query(ge=1, le=500)] = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    query = (
        select(Question, Skill.name)
        .join(Skill, Skill.id == Question.skill_id)
        .join(Role, Role.id == Question.role_id)
        .where(Role.owner_user_id.is_(None))
    )
    if (clean_role := (role_id or "").strip()):
        query = query.where(Question.role_id == clean_role)
    if (clean_type := (question_type or "").strip()):
        query = query.where(Question.question_type == clean_type)
    if (clean_status := (review_status or "").strip()):
        query = query.where(Question.review_status == clean_status)

    ordered = query.order_by(Question.created_at.desc(), Question.id.asc())
    if offset:
        ordered = ordered.offset(offset)
    if limit is not None:
        ordered = ordered.limit(limit)
    rows = session.execute(ordered).all()
    return {"items": [_serialize_question(q, skill_name) for q, skill_name in rows]}


@router.post("/questions", status_code=201)
def admin_create_question(
    payload: CreateQuestionRequest,
    session: DatabaseSession,
    _admin: AdminUser,
) -> dict:
    if session.get(Role, payload.role_id) is None:
        raise HTTPException(404, "岗位不存在")
    skill = session.get(Skill, payload.skill_id)
    if skill is None:
        raise HTTPException(404, "能力项不存在")

    if payload.question_type == "mcq":
        option_ids = {str(opt.get("id")) for opt in (payload.options or []) if isinstance(opt, dict)}
        if not option_ids or not payload.correct_option_id or payload.correct_option_id not in option_ids:
            raise HTTPException(422, "选择题必须提供有效选项与正确答案")
    elif not payload.rubric:
        raise HTTPException(422, "实战案例题必须提供评分规范 rubric")

    question_id = payload.id or f"{payload.role_id}-{uuid4().hex[:12]}"
    if session.get(Question, question_id) is not None:
        raise HTTPException(409, "题目 ID 已存在")

    question = Question(
        id=question_id,
        role_id=payload.role_id,
        skill_id=payload.skill_id,
        question_type=payload.question_type,
        difficulty=payload.difficulty,
        prompt=payload.prompt,
        options=payload.options,
        correct_option_id=payload.correct_option_id,
        rubric=payload.rubric,
        explanation=payload.explanation,
        source_path=payload.source_path,
        error_tags=payload.error_tags,
        review_status=payload.review_status,
        created_at=datetime.now(UTC),
    )
    session.add(question)
    session.flush()
    result = _serialize_question(question, skill.name)
    session.commit()
    return result


@router.patch("/questions/{question_id}")
def admin_patch_question(
    question_id: str,
    payload: PatchQuestionRequest,
    session: DatabaseSession,
    _admin: AdminUser,
) -> dict:
    row = session.execute(
        select(Question, Skill.name)
        .join(Skill, Skill.id == Question.skill_id)
        .where(Question.id == question_id)
        .with_for_update(of=Question)
    ).one_or_none()
    if row is None:
        raise HTTPException(404, "题目不存在")

    question, skill_name = row
    updates = payload.model_dump(exclude_unset=True)
    for field, value in updates.items():
        setattr(question, field, value)

    if question.question_type == "mcq":
        option_ids = {str(opt.get("id")) for opt in (question.options or []) if isinstance(opt, dict)}
        if not option_ids or not question.correct_option_id or question.correct_option_id not in option_ids:
            raise HTTPException(422, "选择题必须保留有效选项与正确答案")

    session.flush()
    result = _serialize_question(question, skill_name)
    session.commit()
    return result


def _serialize_run_summary(
    run: AgentRun,
    user_email: str | None = None,
    task_title: str | None = None,
    resource: LearningResource | None = None,
) -> dict:
    return {
        "id": str(run.id),
        "user_id": str(run.user_id),
        "user_email": user_email,
        "role_id": run.role_id,
        "task_id": str(run.task_id),
        "task_title": task_title,
        "retry_of_run_id": str(run.retry_of_run_id) if run.retry_of_run_id else None,
        "status": run.status,
        "stage": run.stage,
        "rework_count": run.rework_count,
        "result_summary": run.result_summary,
        "error_message": run.error_message,
        "resource_id": str(resource.id) if resource else None,
        "published": resource.published if resource else None,
        "manual_review_note": resource.manual_review_note if resource else None,
        "created_at": run.created_at.isoformat(),
        "updated_at": run.updated_at.isoformat(),
    }


def _load_run_detail(session: Session, run: AgentRun) -> dict:
    user = session.get(User, run.user_id)
    task = session.get(TrainingTask, run.task_id)
    resource = session.scalar(select(LearningResource).where(LearningResource.run_id == run.id))
    events = list(
        session.scalars(
            select(AgentEvent).where(AgentEvent.run_id == run.id).order_by(AgentEvent.seq.asc())
        )
    )
    citations: list[ResourceCitation] = []
    if resource is not None:
        citations = list(
            session.scalars(
                select(ResourceCitation)
                .where(ResourceCitation.resource_id == resource.id)
                .order_by(ResourceCitation.citation_index.asc())
            )
        )

    return {
        "run": _serialize_run_summary(
            run,
            user_email=user.email if user else None,
            task_title=task.title if task else None,
            resource=resource,
        ),
        "events": [
            {
                "seq": ev.seq,
                "kind": ev.kind,
                "stage": ev.stage,
                "data": ev.data,
                "created_at": ev.created_at.isoformat(),
            }
            for ev in events
        ],
        "resource": (
            {
                "id": str(resource.id),
                "title": resource.title,
                "skill_id": resource.skill_id,
                "published": resource.published,
                "manual_review_note": resource.manual_review_note,
                "review_report": resource.review_report,
                "lecture_markdown": resource.lecture_markdown,
                "case_guide_markdown": resource.case_guide_markdown,
                "exercise_json": resource.exercise_json,
                "created_at": resource.created_at.isoformat(),
            }
            if resource is not None
            else None
        ),
        "citations": [
            {
                "id": str(c.id),
                "citation_index": c.citation_index,
                "chunk_id": c.chunk_id,
                "source_path": c.source_path,
                "title": c.title,
                "heading": c.heading,
                "start_line": c.start_line,
                "snippet": c.snippet,
            }
            for c in citations
        ],
    }


@router.get("/runs")
def admin_list_runs(
    session: DatabaseSession,
    _admin: AdminUser,
    role_id: str | None = None,
    status: str | None = None,
    limit: Annotated[int | None, Query(ge=1, le=500)] = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    query = (
        select(AgentRun, User.email, TrainingTask.title, LearningResource)
        .join(Role, Role.id == AgentRun.role_id)
        .outerjoin(User, User.id == AgentRun.user_id)
        .outerjoin(TrainingTask, TrainingTask.id == AgentRun.task_id)
        .outerjoin(LearningResource, LearningResource.run_id == AgentRun.id)
        .where(Role.owner_user_id.is_(None))
    )
    if (clean_role := (role_id or "").strip()):
        query = query.where(AgentRun.role_id == clean_role)
    if (clean_status := (status or "").strip()):
        query = query.where(AgentRun.status == clean_status)

    ordered = query.order_by(AgentRun.created_at.desc(), AgentRun.id.desc())
    if offset:
        ordered = ordered.offset(offset)
    if limit is not None:
        ordered = ordered.limit(limit)
    rows = session.execute(ordered).all()
    return {
        "items": [
            _serialize_run_summary(run, email, task_title, resource)
            for run, email, task_title, resource in rows
        ]
    }


@router.get("/runs/{run_id}")
def admin_get_run_detail(run_id: UUID, session: DatabaseSession, _admin: AdminUser) -> dict:
    run = session.get(AgentRun, run_id)
    if run is None:
        raise HTTPException(404, "训练运行记录不存在")
    return _load_run_detail(session, run)


@router.post("/runs/{run_id}/review")
def admin_review_run(
    run_id: UUID,
    payload: ReviewRunRequest,
    session: DatabaseSession,
    admin: AdminUser,
) -> dict:
    run = session.scalar(
        select(AgentRun).where(AgentRun.id == run_id).with_for_update()
    )
    if run is None:
        raise HTTPException(404, "训练运行记录不存在")

    now = datetime.now(UTC)
    note = payload.note.strip()
    resource = session.scalar(
        select(LearningResource).where(LearningResource.run_id == run.id).with_for_update()
    )
    if payload.action == "approve":
        run.status = "published"
        run.stage = "manual_approved"
        run.error_message = None
        if resource is not None:
            resource.published = True
            resource.manual_review_note = note or None
    else:
        run.status = "rejected"
        run.stage = "manual_rejected"
        run.error_message = note or "管理员人工复核驳回"
        if resource is not None:
            resource.published = False
            resource.manual_review_note = note or "管理员人工复核驳回"

    summary = dict(run.result_summary or {})
    summary["manual_review"] = {
        "action": payload.action,
        "note": note,
        "reviewer": admin.email,
        "reviewed_at": now.isoformat(),
    }
    run.result_summary = summary
    run.updated_at = now

    max_seq = session.scalar(
        select(func.max(AgentEvent.seq)).where(AgentEvent.run_id == run.id)
    ) or 0
    session.add(
        AgentEvent(
            run_id=run.id,
            seq=int(max_seq) + 1,
            kind="decision",
            stage=run.stage,
            data={
                "run_id": str(run.id),
                "action": payload.action,
                "note": note,
                "reviewer": admin.email,
                "status": run.status,
            },
            created_at=now,
        )
    )
    session.flush()
    detail = _load_run_detail(session, run)
    session.commit()
    return detail


class CaseReviewScore(BaseModel):
    model_config = ConfigDict(extra="forbid")

    score: Annotated[int, Field(strict=True, ge=0)]
    feedback: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=1000)]


class CaseReviewRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    scores: Annotated[list[CaseReviewScore], Field(min_length=1)]
    note: Annotated[str, StringConstraints(strip_whitespace=True, max_length=2000)] = ""


def _case_review_item(attempt: DiagnosticAttempt) -> dict:
    result = attempt.result or {}
    question = attempt.questions[0] if attempt.questions else {}
    qid = question.get("id")
    return {
        "id": str(attempt.id),
        "role_id": attempt.role_id,
        "submitted_at": attempt.submitted_at.isoformat() if attempt.submitted_at else None,
        "skill_name": result.get("skill_name"),
        "prompt": question.get("prompt", ""),
        "answer": (attempt.answers or {}).get(qid, "") if qid else "",
        "result": result,
    }


_PENDING_CASE_REVIEW_MODES = ("rule_pending_review", "llm", "llm_rubric", "llm_pending_review")


@router.get("/case-submissions")
def admin_case_submissions(
    session: DatabaseSession,
    _admin: AdminUser,
    status: Literal["pending", "reviewed"] = "pending",
    role_id: str | None = None,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> dict:
    page_size = 20
    mode_filter = (
        DiagnosticAttempt.result["grading_mode"].as_string().in_(_PENDING_CASE_REVIEW_MODES)
        if status == "pending"
        else DiagnosticAttempt.result["grading_mode"].as_string() == "human_reviewed"
    )
    query = (
        select(DiagnosticAttempt)
        .join(Role, Role.id == DiagnosticAttempt.role_id)
        .where(
            Role.owner_user_id.is_(None),
            DiagnosticAttempt.kind == "practical_case",
            DiagnosticAttempt.submitted_at.is_not(None),
            mode_filter,
        )
    )
    if (clean_role := (role_id or "").strip()):
        query = query.where(DiagnosticAttempt.role_id == clean_role)
    rows = list(
        session.scalars(
            query
            .order_by(DiagnosticAttempt.submitted_at.desc(), DiagnosticAttempt.id.desc())
            .offset(offset)
            .limit(page_size + 1)
        )
    )
    return {
        "items": [_case_review_item(row) for row in rows[:page_size]],
        "has_more": len(rows) > page_size,
    }


@router.post("/case-submissions/{attempt_id}/review")
def admin_review_case(
    attempt_id: UUID, payload: CaseReviewRequest, session: DatabaseSession, admin: AdminUser
) -> dict:
    attempt = session.scalar(select(DiagnosticAttempt).where(
        DiagnosticAttempt.id == attempt_id,
        DiagnosticAttempt.kind == "practical_case",
        DiagnosticAttempt.submitted_at.is_not(None),
    ).with_for_update())
    if attempt is None or not attempt.result:
        raise HTTPException(404, "实战提交不存在")
    role = session.get(Role, attempt.role_id)
    if role is not None and role.owner_user_id is not None:
        raise HTTPException(404, "实战提交不存在")
    original = attempt.result
    if original.get("grading_mode") not in _PENDING_CASE_REVIEW_MODES:
        raise HTTPException(409, "该提交不在待复核状态")
    provisional = original.get("rubric_breakdown") or []
    if len(provisional) != len(payload.scores):
        raise HTTPException(422, "请为每项评审标准填写分数及评语")
    breakdown = []
    for criterion, proposed in zip(provisional, payload.scores):
        if proposed.score > criterion["max_score"]:
            raise HTTPException(422, f"「{criterion['criterion']}」超过该项满分")
        breakdown.append({**criterion, **proposed.model_dump()})
    total = sum(item["score"] for item in breakdown)
    max_score = sum(item["max_score"] for item in breakdown)
    if max_score <= 0:
        raise HTTPException(422, "评分标准满分无效")
    profile = session.get(LearningProfile, attempt.user_id, with_for_update=True)
    # Older rule scores already affected mastery; preserve that history without counting twice.
    skill_id = original.get("skill_id") or (attempt.questions[0].get("skill_id") if attempt.questions else None)
    apply_mastery = original.get("mastery_pending") is True and bool(skill_id)
    plan_data = original.get("plan")
    if apply_mastery:
        minutes = (
            profile.daily_minutes if profile and profile.role_id == attempt.role_id
            else int(original.get("daily_minutes_at_submission") or 30)
        )
        plan = sync_mastery_and_plan(
            session, user_id=attempt.user_id, role_id=attempt.role_id,
            skill_scores={str(skill_id): (total / max_score, 1)},
            source_type="practical_case", source_id=attempt.id, daily_minutes=minutes,
            reason=f"实战案例人工复核（{total}/{max_score} 分）",
        )
        plan_data = serialize_plan(session, plan)
    attempt.result = {
        **original,
        "total_score": total, "max_score": max_score, "score_rate": round(total / max_score, 3),
        "rubric_breakdown": breakdown, "suggestions": [payload.note] if payload.note else [],
        "grading_mode": "human_reviewed", "mastery_pending": False, "plan": plan_data,
        "review_notice": "人工复核已完成，正式成绩已计入能力画像" if apply_mastery
        else "人工复核已完成。旧版初评分已入账，本次不重复计算历史掌握度。",
        "reviewed_at": datetime.now(UTC).isoformat(),
        "initial_assessment": {
            "total_score": original["total_score"], "rubric_breakdown": provisional,
        },
    }
    response = _case_review_item(attempt)
    session.commit()
    return response


@router.get("/evaluations")
def admin_list_evaluations(_admin: AdminUser) -> dict:
    experiments: list[dict] = []
    for results_dir in EVALUATION_RESULTS_DIRS:
        if not results_dir.is_dir():
            continue
        json_files = sorted(results_dir.glob("*.json"))
        for path in json_files:
            try:
                parsed = json.loads(path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                continue
            if isinstance(parsed, dict):
                experiments.append({**parsed, "filename": path.name})
            else:
                experiments.append({"filename": path.name, "results": parsed})
        if experiments:
            return {"status": "ok", "experiments": experiments}

    return {"status": "not_run", "experiments": []}

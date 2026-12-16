"""Admin knowledge document upload, section parsing, and import batch routes."""

import asyncio
import inspect
import io
import re
from datetime import UTC, datetime
from hashlib import sha256
from pathlib import Path
from typing import Annotated
from uuid import uuid4

from fastapi import APIRouter, File, Form, HTTPException, Query, UploadFile
from pypdf import PdfReader
from sqlalchemy import func, select

from app.admin_auth import AdminUser, DatabaseSession
from app.config import has_embedding_key
from app.import_knowledge import ATX_HEADING, FENCE, Section
from app.models import Chunk, Document, ImportBatch, Role

router = APIRouter()
MAX_UPLOAD_BYTES = 20 * 1024 * 1024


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

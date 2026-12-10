"""Role-scoped hybrid retrieval (BM25 + cosine VectorIndex + RRF + deduplication).

Adapted from StudyMate's ``app/rag/engine.py`` (VectorIndex) and
``app/rag/service.py`` (RRF fusion and passage deduplication), using
CareerPilot's PostgreSQL ``Document`` / ``Chunk`` models and role isolation.
"""

from __future__ import annotations

import hashlib
import logging
import math
import re
from collections.abc import Awaitable, Callable, Iterable
from typing import Any, Literal

import httpx
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.config import has_embedding_key, load_settings
from app.knowledge_search import BM25Engine, SearchSection
from app.llm_client import embed_query, embed_texts
from app.models import Chunk, Document

logger = logging.getLogger(__name__)

RetrievalMode = Literal["auto", "lexical", "semantic", "hybrid"]
_VALID_MODES = {"auto", "lexical", "semantic", "hybrid"}
_RRF_C = 60
_POOL_MIN = 20
_POOL_MAX = 50


def _normalized_content_key(content: str) -> str:
    """Stable SHA-256 key used to suppress duplicate copies of the same passage."""
    normalized = re.sub(r"\s+", "", content).casefold()
    return hashlib.sha256(normalized.encode("utf-8")).hexdigest()


def _make_snippet(text: str, max_chars: int = 240) -> str:
    compact = " ".join(text.split())
    if len(compact) <= max_chars:
        return compact
    return compact[: max_chars - 1].rstrip() + "…"


class VectorIndex:
    """Pure-Python cosine similarity index over PostgreSQL chunk embeddings."""

    def __init__(self) -> None:
        self._chunk_ids: list[int] = []
        self._vecs: list[list[float]] = []
        self._norms: list[float] = []

    def add(self, chunk_id: int, embedding: list[float] | None) -> None:
        if not embedding:
            return
        vec = [float(x) for x in embedding]
        norm = math.sqrt(sum(x * x for x in vec))
        if norm <= 0.0:
            return
        self._chunk_ids.append(chunk_id)
        self._vecs.append(vec)
        self._norms.append(norm)

    def add_many(self, items: Iterable[tuple[int, list[float] | None]]) -> None:
        for chunk_id, embedding in items:
            self.add(chunk_id, embedding)

    def search(self, query_vec: list[float], limit: int = 5) -> list[tuple[int, float]]:
        if not self._chunk_ids or not query_vec or limit <= 0:
            return []
        qvec = [float(x) for x in query_vec]
        qnorm = math.sqrt(sum(x * x for x in qvec))
        if qnorm <= 0.0:
            return []

        qdim = len(qvec)
        scored: list[tuple[float, int]] = []
        for idx, vec in enumerate(self._vecs):
            if len(vec) != qdim:
                continue
            dot = sum(a * b for a, b in zip(qvec, vec))
            score = dot / (qnorm * self._norms[idx])
            scored.append((score, self._chunk_ids[idx]))
        scored.sort(key=lambda item: (-item[0], item[1]))
        return [(chunk_id, float(score)) for score, chunk_id in scored[:limit]]

    def count(self) -> int:
        return len(self._chunk_ids)

    def clear(self) -> None:
        self._chunk_ids.clear()
        self._vecs.clear()
        self._norms.clear()


def _rrf_fuse(rank_lists: list[list[int]], limit: int, c: int = _RRF_C) -> list[tuple[int, float]]:
    """Reciprocal Rank Fusion across ranked chunk_id lists."""
    scores: dict[int, float] = {}
    for ranked_ids in rank_lists:
        for rank, chunk_id in enumerate(ranked_ids, start=1):
            scores[chunk_id] = scores.get(chunk_id, 0.0) + 1.0 / (c + rank)
    ordered = sorted(scores.items(), key=lambda item: (-item[1], item[0]))
    return ordered[:limit]


def _deduplicate_hits(
    fused: list[tuple[int, float]],
    by_id: dict[int, tuple[Chunk, Document]],
    limit: int,
) -> list[tuple[Chunk, Document, float]]:
    """Keep one result for identical or near-identical passages while preserving RRF order."""
    unique: list[tuple[Chunk, Document, float]] = []
    seen_content: set[str] = set()
    seen_source_preview: set[tuple[str, str]] = set()

    for chunk_id, score in fused:
        pair = by_id.get(chunk_id)
        if pair is None:
            continue
        chunk, document = pair
        content_key = _normalized_content_key(chunk.text)
        preview = re.sub(r"\s+", "", chunk.text).casefold()[:180]
        source_key = (document.source_path, preview)
        if content_key in seen_content or source_key in seen_source_preview:
            continue
        seen_content.add(content_key)
        seen_source_preview.add(source_key)
        unique.append((chunk, document, score))
        if len(unique) >= limit:
            break
    return unique


async def _run_hybrid_over_rows(
    rows: list[tuple[Chunk, Document]],
    query: str,
    limit: int,
    mode: RetrievalMode,
    *,
    embedder: Callable[[str], Awaitable[list[float]]] | None = None,
    transport: httpx.AsyncBaseTransport | None = None,
) -> dict[str, Any]:
    if mode not in _VALID_MODES:
        raise ValueError(f"Unsupported retrieval mode: {mode}")

    phrase = query.strip()
    if not phrase or not rows:
        empty_mode = "semantic" if mode == "semantic" else "lexical"
        return {"mode": empty_mode, "active_branches": 0, "results": [], "semantic_status": "not_run"}

    by_id = {chunk.id: (chunk, document) for chunk, document in rows}
    pool = min(_POOL_MAX, max(limit * 3, _POOL_MIN))

    bm_ids: list[int] = []
    if mode in ("auto", "lexical", "hybrid"):
        bm25 = BM25Engine([SearchSection(chunk.id, chunk.heading, chunk.text) for chunk, _ in rows])
        bm_ids = bm25.search(phrase, pool)

    vec_ids: list[int] = []
    semantic_status = "not_requested"
    if mode in ("auto", "semantic", "hybrid"):
        vindex = VectorIndex()
        model = load_settings().embedding_model
        vindex.add_many(
            (chunk.id, chunk.embedding) for chunk, _ in rows if chunk.embedding_model == model
        )
        can_embed = embedder is not None or has_embedding_key()
        semantic_status = "no_compatible_embeddings" if can_embed else "not_configured"
        if vindex.count() > 0 and can_embed:
            try:
                qvec = await embedder(phrase) if embedder is not None else await embed_query(phrase, transport=transport)
                if qvec:
                    vec_ids = [chunk_id for chunk_id, _ in vindex.search(qvec, limit=pool)]
                if vec_ids:
                    semantic_status = "completed"
            except Exception as exc:
                semantic_status = "provider_error"
                logger.warning("Semantic retrieval failed (%s); degrading to lexical", type(exc).__name__)

    active_lists = [lst for lst in (bm_ids, vec_ids) if lst]
    active_branches = len(active_lists)
    if mode == "semantic":
        actual_mode = "semantic"
    elif bm_ids and vec_ids:
        actual_mode = "hybrid"
    elif vec_ids:
        actual_mode = "semantic"
    else:
        actual_mode = "lexical"

    fused = _rrf_fuse(active_lists, limit=max(limit * 3, _POOL_MIN))
    deduped = _deduplicate_hits(fused, by_id, limit=limit)
    results = [
        {
            "chunk_id": chunk.id,
            "document_id": document.id,
            "role_id": document.role_id,
            "source_path": document.source_path,
            "content_sha256": document.content_sha256,
            "title": document.title,
            "heading": chunk.heading,
            "start_line": chunk.start_line,
            "snippet": _make_snippet(chunk.text),
            "text": chunk.text,
            "score": round(score, 6),
            "rank": rank,
            "retrieval_mode": actual_mode,
        }
        for rank, (chunk, document, score) in enumerate(deduped, start=1)
    ]
    return {
        "mode": actual_mode,
        "active_branches": active_branches,
        "results": results,
        "semantic_status": semantic_status,
    }


async def search_role_knowledge(
    session: Session,
    role_id: str,
    query: str,
    limit: int = 5,
    mode: RetrievalMode = "auto",
    *,
    embedder: Callable[[str], Awaitable[list[float]]] | None = None,
    transport: httpx.AsyncBaseTransport | None = None,
) -> dict[str, Any]:
    """Search active knowledge chunks restricted strictly to ``role_id``."""
    rows = [
        (chunk, document)
        for chunk, document in session.execute(
            select(Chunk, Document)
            .join(Document, Document.id == Chunk.document_id)
            .where(Document.role_id == role_id, Document.active.is_(True))
            .order_by(Chunk.id)
        ).all()
    ]
    return await _run_hybrid_over_rows(
        rows,
        query,
        limit=limit,
        mode=mode,
        embedder=embedder,
        transport=transport,
    )


async def embed_document_chunks(
    session: Session,
    document_id: int,
    *,
    batch_size: int = 10,
    transport: httpx.AsyncBaseTransport | None = None,
) -> int:
    """Compute and stage embeddings for chunks of one uploaded document."""
    chunks = list(
        session.scalars(
            select(Chunk).where(Chunk.document_id == document_id).order_by(Chunk.id)
        )
    )
    if not chunks or not has_embedding_key():
        return sum(1 for chunk in chunks if chunk.embedding is not None)

    cfg = load_settings()
    pending = [
        chunk
        for chunk in chunks
        if chunk.embedding is None or chunk.embedding_model != cfg.embedding_model
    ]
    step = max(1, int(batch_size))
    for start in range(0, len(pending), step):
        batch = pending[start : start + step]
        inputs = [f"{chunk.heading}\n\n{chunk.text}"[:4000] for chunk in batch]
        vectors = await embed_texts(inputs, batch_size=step, transport=transport)
        for chunk, vec in zip(batch, vectors):
            chunk.embedding = vec
            chunk.embedding_model = cfg.embedding_model
    session.flush()
    return sum(1 for chunk in chunks if chunk.embedding is not None)


async def search_all_knowledge(
    session: Session,
    query: str,
    limit: int = 5,
    mode: RetrievalMode = "auto",
    *,
    embedder: Callable[[str], Awaitable[list[float]]] | None = None,
    transport: httpx.AsyncBaseTransport | None = None,
) -> dict[str, Any]:
    """Unfiltered active knowledge search used solely by cross-role leakage evaluation."""
    rows = [
        (chunk, document)
        for chunk, document in session.execute(
            select(Chunk, Document)
            .join(Document, Document.id == Chunk.document_id)
            .where(Document.active.is_(True))
            .order_by(Chunk.id)
        ).all()
    ]
    return await _run_hybrid_over_rows(
        rows,
        query,
        limit=limit,
        mode=mode,
        embedder=embedder,
        transport=transport,
    )


async def embed_document_chunks(
    session: Session,
    document_id: int,
    *,
    batch_size: int = 10,
    transport: httpx.AsyncBaseTransport | None = None,
) -> int:
    """Compute and stage embeddings for chunks of one uploaded document."""
    chunks = list(
        session.scalars(
            select(Chunk).where(Chunk.document_id == document_id).order_by(Chunk.id)
        )
    )
    if not chunks or not has_embedding_key():
        return sum(1 for chunk in chunks if chunk.embedding is not None)

    cfg = load_settings()
    pending = [
        chunk
        for chunk in chunks
        if chunk.embedding is None or chunk.embedding_model != cfg.embedding_model
    ]
    step = max(1, int(batch_size))
    for start in range(0, len(pending), step):
        batch = pending[start : start + step]
        inputs = [f"{chunk.heading}\n\n{chunk.text}"[:4000] for chunk in batch]
        vectors = await embed_texts(inputs, batch_size=step, transport=transport)
        for chunk, vec in zip(batch, vectors):
            chunk.embedding = vec
            chunk.embedding_model = cfg.embedding_model
    session.flush()
    return sum(1 for chunk in chunks if chunk.embedding is not None)

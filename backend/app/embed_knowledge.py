"""CLI and service helper to compute and persist Chunk embeddings idempotently."""

from __future__ import annotations

import argparse
import asyncio
import sys
from typing import Any

import httpx
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.config import has_embedding_key, load_settings
from app.database import engine
from app.llm_client import EmbeddingNotConfiguredError, LLMUpstreamError, embed_texts
from app.models import Chunk, Document, Role


async def embed_role_chunks(
    session: Session,
    role_id: str | None = None,
    *,
    batch_size: int = 10,
    force: bool = False,
    transport: httpx.AsyncBaseTransport | None = None,
) -> dict[str, Any]:
    """Compute and store missing or outdated chunk embeddings for active documents."""
    if not has_embedding_key():
        raise EmbeddingNotConfiguredError("向量模型密钥未配置，请设置 .env 中的 EMBEDDING_API_KEY")

    if role_id is not None and session.get(Role, role_id) is None:
        raise ValueError(f"Unknown role ID: {role_id}")

    cfg = load_settings()
    stmt = (
        select(Chunk)
        .join(Document, Document.id == Chunk.document_id)
        .where(Document.active.is_(True))
        .order_by(Chunk.id)
    )
    if role_id is not None:
        stmt = stmt.where(Document.role_id == role_id)

    all_chunks = list(session.scalars(stmt))
    pending = [
        chunk
        for chunk in all_chunks
        if force or chunk.embedding is None or chunk.embedding_model != cfg.embedding_model
    ]
    step = max(1, int(batch_size))
    updated = 0

    for start in range(0, len(pending), step):
        batch = pending[start : start + step]
        inputs = [f"{chunk.heading}\n\n{chunk.text}"[:4000] for chunk in batch]
        vectors = await embed_texts(inputs, batch_size=step, transport=transport)
        for chunk, vec in zip(batch, vectors):
            chunk.embedding = vec
            chunk.embedding_model = cfg.embedding_model
        session.commit()
        updated += len(batch)

    return {
        "role_id": role_id,
        "embedding_model": cfg.embedding_model,
        "total_active_chunks": len(all_chunks),
        "updated_chunks": updated,
        "skipped_chunks": len(all_chunks) - len(pending),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="python -m app.embed_knowledge",
        description="Compute and persist embeddings for active knowledge chunks.",
    )
    parser.add_argument("role_id", nargs="?", default=None, help="Optional role ID filter")
    parser.add_argument("--batch-size", type=int, default=10, help="Embedding API batch size")
    parser.add_argument("--force", action="store_true", help="Re-embed all active chunks")
    args = parser.parse_args(argv)

    try:
        with Session(engine) as session:
            summary = asyncio.run(
                embed_role_chunks(
                    session,
                    args.role_id,
                    batch_size=args.batch_size,
                    force=args.force,
                )
            )
    except (EmbeddingNotConfiguredError, LLMUpstreamError, ValueError) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1

    print(
        f"Embedding complete (model={summary['embedding_model']}, "
        f"updated={summary['updated_chunks']}, skipped={summary['skipped_chunks']}, "
        f"total={summary['total_active_chunks']})."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

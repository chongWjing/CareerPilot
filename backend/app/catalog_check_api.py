"""Opt-in development endpoints for replaying catalog check events."""

import asyncio
import json
from collections.abc import AsyncIterator
from time import monotonic
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Header, HTTPException
from fastapi.responses import Response, StreamingResponse
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.database import engine
from app.models import CatalogCheckEvent

router = APIRouter(prefix="/api/v1/dev/catalog-checks")


def latest_event(run_id: UUID) -> CatalogCheckEvent:
    with Session(engine) as session:
        event = session.scalar(
            select(CatalogCheckEvent)
            .where(CatalogCheckEvent.run_id == run_id)
            .order_by(CatalogCheckEvent.seq.desc())
            .limit(1)
        )
        if event is None:
            raise HTTPException(status_code=404, detail="Catalog check not found")
        return event


def events_after(run_id: UUID, cursor: int) -> list[CatalogCheckEvent]:
    with Session(engine) as session:
        return list(session.scalars(
            select(CatalogCheckEvent)
            .where(CatalogCheckEvent.run_id == run_id, CatalogCheckEvent.seq > cursor)
            .order_by(CatalogCheckEvent.seq)
        ))


async def stream_events(run_id: UUID, cursor: int) -> AsyncIterator[str]:
    deadline = monotonic() + 30
    keep_alive_at = monotonic() + 10
    while monotonic() < deadline:
        for event in await asyncio.to_thread(events_after, run_id, cursor):
            cursor = event.seq
            data = json.dumps({"run_id": str(run_id), **event.data}, ensure_ascii=False)
            yield f"id: {cursor}\nevent: {event.kind}\ndata: {data}\n\n"
            if event.kind in ("done", "failed"):
                return
        if monotonic() >= keep_alive_at:
            yield ": keep-alive\n\n"
            keep_alive_at = monotonic() + 10
        await asyncio.sleep(0.5)


@router.get("/{run_id}")
def catalog_check_status(run_id: UUID) -> dict:
    event = latest_event(run_id)
    return {"run_id": str(run_id), "last_event_id": event.seq, **event.data}


@router.get("/{run_id}/events", response_class=StreamingResponse)
def catalog_check_events(
    run_id: UUID,
    last_event_id: Annotated[int, Header(ge=0)] = 0,
) -> Response:
    latest = latest_event(run_id)
    if last_event_id > latest.seq:
        raise HTTPException(status_code=400, detail="Last-Event-ID is ahead of this check")
    if last_event_id == latest.seq and latest.kind in ("done", "failed"):
        return Response(status_code=204)
    return StreamingResponse(
        stream_events(run_id, last_event_id),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )

import os
from collections.abc import Iterator

from sqlalchemy import create_engine
from sqlalchemy.engine import URL, make_url
from sqlalchemy.orm import DeclarativeBase, Session


def database_url() -> URL:
    configured_url = os.environ.get("DATABASE_URL")
    if configured_url:
        return make_url(configured_url)

    return URL.create(
        "postgresql+psycopg",
        username=os.getenv("POSTGRES_USER", "careerpilot"),
        password=os.getenv("POSTGRES_PASSWORD", "careerpilot-dev-only"),
        host=os.getenv("POSTGRES_HOST", "127.0.0.1"),
        port=int(os.getenv("POSTGRES_PORT", "5432")),
        database=os.getenv("POSTGRES_DB", "careerpilot"),
    )


class Base(DeclarativeBase):
    pass


engine = create_engine(
    database_url(),
    pool_pre_ping=True,
    pool_size=5,
    max_overflow=2,
    connect_args={"connect_timeout": 3},
)


def get_session() -> Iterator[Session]:
    with Session(engine) as session:
        yield session

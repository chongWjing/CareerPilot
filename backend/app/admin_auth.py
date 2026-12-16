"""Admin authentication helpers, cookie/bearer dependencies, and credentials schema."""

from datetime import UTC, datetime
from typing import Annotated

from fastapi import Depends, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, ConfigDict, Field, SecretStr, StringConstraints
from sqlalchemy.orm import Session

from app.database import get_session
from app.learner_api import token_digest
from app.models import LoginSession, User

DatabaseSession = Annotated[Session, Depends(get_session)]
bearer = HTTPBearer(auto_error=False)
ADMIN_COOKIE_NAME = "careerpilot_admin_session"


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

"""Learner registration, bearer sessions and current-user profile."""

from collections import Counter
from datetime import UTC, datetime, timedelta
from hashlib import sha256
from secrets import token_urlsafe
from threading import Lock
from time import monotonic
from typing import Annotated, Literal
from uuid import uuid4

from argon2 import PasswordHasher
from argon2.exceptions import VerifyMismatchError
from fastapi import APIRouter, Depends, HTTPException, Request, Response
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, ConfigDict, EmailStr, Field, SecretStr, StringConstraints
from sqlalchemy import select, update
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from app.database import get_session
from app.models import LearningProfile, LoginSession, Role, User

router = APIRouter(prefix="/api/v1", tags=["Auth & Profile"])
DatabaseSession = Annotated[Session, Depends(get_session)]
bearer = HTTPBearer(auto_error=False)
passwords = PasswordHasher(time_cost=2, memory_cost=19456, parallelism=1)
unknown_user_hash = passwords.hash(token_urlsafe(32))
session_lifetime = timedelta(days=7)

# The local API runs in a single worker. Bound password work across all clients.
rate_lock = Lock()
attempts_by_client: Counter[str] = Counter()
attempt_count = 0
window_ends = 0.0


class Credentials(BaseModel):
    model_config = ConfigDict(extra="forbid")

    email: EmailStr
    password: Annotated[SecretStr, Field(min_length=12, max_length=128)]


class RegisterCredentials(Credentials):
    display_name: Annotated[str | None, StringConstraints(strip_whitespace=True, max_length=40)] = None


class AccountInfo(BaseModel):
    id: str
    email: str
    display_name: str
    account_role: str


class AccountUpdatePayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    display_name: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=40)]


class ChangePasswordPayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    current_password: Annotated[SecretStr, Field(min_length=1, max_length=128)]
    new_password: Annotated[SecretStr, Field(min_length=12, max_length=128)]


class ChangePasswordResult(BaseModel):
    access_token: str
    token_type: Literal["bearer"] = "bearer"
    expires_at: datetime
    revoked_sessions: int


def _resolve_display_name(user: User) -> str:
    raw = (user.display_name or "").strip()
    if raw:
        return raw
    return user.email.split("@", 1)[0]


def _to_account_info(user: User) -> AccountInfo:
    return AccountInfo(
        id=str(user.id),
        email=user.email,
        display_name=_resolve_display_name(user),
        account_role=user.account_role,
    )


class SessionToken(BaseModel):
    access_token: str
    token_type: Literal["bearer"] = "bearer"
    expires_at: datetime


class ProfileFields(BaseModel):
    model_config = ConfigDict(extra="forbid", from_attributes=True)

    role_id: Annotated[str, StringConstraints(min_length=1, max_length=64)]
    level: Literal["beginner", "intermediate", "advanced"]
    goal: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)]
    daily_minutes: Annotated[int, Field(strict=True, ge=5, le=480)]
    preferences: Annotated[str, StringConstraints(strip_whitespace=True, max_length=500)] = ""


class ProfileResult(BaseModel):
    profile: ProfileFields | None


def limit_attempts(request: Request) -> None:
    global attempt_count, window_ends
    host = request.client.host if request.client else "unknown"
    with rate_lock:
        now = monotonic()
        if now >= window_ends:
            attempts_by_client.clear()
            attempt_count = 0
            window_ends = now + 60
        if attempt_count >= 60 or attempts_by_client[host] >= 20:
            raise HTTPException(429, "操作太频繁，请稍后再试", headers={"Retry-After": str(int(window_ends - now) + 1)})
        attempts_by_client[host] += 1
        attempt_count += 1


def token_digest(token: str) -> str:
    return sha256(token.encode("utf-8")).hexdigest()


def issue_session(session: Session, user: User, response: Response) -> SessionToken:
    token = token_urlsafe(32)
    expires_at = datetime.now(UTC) + session_lifetime
    session.add(LoginSession(token_digest=token_digest(token), user_id=user.id, expires_at=expires_at))
    session.commit()
    response.headers["Cache-Control"] = "no-store"
    return SessionToken(access_token=token, expires_at=expires_at)


def resolve_optional_session(
    session: DatabaseSession,
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)],
) -> LoginSession | None:
    if credentials and len(credentials.credentials) == 43:
        login = session.get(LoginSession, token_digest(credentials.credentials))
        if login and login.revoked_at is None:
            expires_at = login.expires_at if login.expires_at.tzinfo else login.expires_at.replace(tzinfo=UTC)
            if expires_at > datetime.now(UTC):
                return login
    return None


def require_session(
    session: DatabaseSession,
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)],
) -> LoginSession:
    login = resolve_optional_session(session, credentials)
    if login is not None:
        return login
    raise HTTPException(401, "请重新登录", headers={"WWW-Authenticate": "Bearer"})


OptionalSession = Annotated[LoginSession | None, Depends(resolve_optional_session)]
CurrentSession = Annotated[LoginSession, Depends(require_session)]


@router.post("/auth/register", status_code=201, dependencies=[Depends(limit_attempts)])
def register(payload: RegisterCredentials, session: DatabaseSession, response: Response) -> SessionToken:
    clean_name = (payload.display_name or "").strip() or None
    user = session.scalars(
        insert(User)
        .values(
            id=uuid4(),
            email=payload.email.casefold(),
            display_name=clean_name,
            password_hash=passwords.hash(payload.password.get_secret_value()),
            account_role="learner",
        )
        .on_conflict_do_nothing(index_elements=[User.email])
        .returning(User)
    ).one_or_none()
    if user is None:
        raise HTTPException(409, "此邮箱已注册")
    return issue_session(session, user, response)


@router.post("/auth/login", dependencies=[Depends(limit_attempts)])
def login(payload: Credentials, session: DatabaseSession, response: Response) -> SessionToken:
    user = session.scalar(select(User).where(User.email == payload.email.casefold()))
    password = payload.password.get_secret_value()
    try:
        passwords.verify(user.password_hash if user else unknown_user_hash, password)
    except VerifyMismatchError:
        raise HTTPException(401, "邮箱或密码不正确") from None
    if user is None:
        raise HTTPException(401, "邮箱或密码不正确")
    if passwords.check_needs_rehash(user.password_hash):
        user.password_hash = passwords.hash(password)
    return issue_session(session, user, response)


@router.post("/auth/logout", status_code=204)
def logout(session: DatabaseSession, login_session: CurrentSession) -> Response:
    login_session.revoked_at = datetime.now(UTC)
    session.commit()
    return Response(status_code=204)


@router.get("/me/account", response_model=AccountInfo)
def get_account(session: DatabaseSession, login_session: CurrentSession) -> AccountInfo:
    user = session.get(User, login_session.user_id)
    if user is None:
        raise HTTPException(401, "请重新登录", headers={"WWW-Authenticate": "Bearer"})
    return _to_account_info(user)


@router.patch("/me/account", response_model=AccountInfo)
def update_account(
    payload: AccountUpdatePayload,
    session: DatabaseSession,
    login_session: CurrentSession,
) -> AccountInfo:
    user = session.get(User, login_session.user_id)
    if user is None:
        raise HTTPException(401, "请重新登录", headers={"WWW-Authenticate": "Bearer"})
    user.display_name = payload.display_name
    session.commit()
    return _to_account_info(user)


@router.post("/me/password", response_model=ChangePasswordResult, dependencies=[Depends(limit_attempts)])
def change_password(
    payload: ChangePasswordPayload,
    session: DatabaseSession,
    login_session: CurrentSession,
    response: Response,
) -> ChangePasswordResult:
    user = session.get(User, login_session.user_id)
    if user is None:
        raise HTTPException(401, "请重新登录", headers={"WWW-Authenticate": "Bearer"})
    current_pwd = payload.current_password.get_secret_value()
    new_pwd = payload.new_password.get_secret_value()
    try:
        passwords.verify(user.password_hash, current_pwd)
    except VerifyMismatchError:
        raise HTTPException(401, "当前密码不正确") from None
    if new_pwd == current_pwd:
        raise HTTPException(422, "新密码不能与当前密码相同")

    now = datetime.now(UTC)
    user.password_hash = passwords.hash(new_pwd)
    revoke_result = session.execute(
        update(LoginSession)
        .where(LoginSession.user_id == user.id, LoginSession.revoked_at.is_(None))
        .values(revoked_at=now)
    )
    revoked_count = int(revoke_result.rowcount or 0)

    new_token = token_urlsafe(32)
    expires_at = now + session_lifetime
    session.add(LoginSession(token_digest=token_digest(new_token), user_id=user.id, expires_at=expires_at))
    session.commit()
    response.headers["Cache-Control"] = "no-store"
    return ChangePasswordResult(
        access_token=new_token,
        expires_at=expires_at,
        revoked_sessions=revoked_count,
    )


@router.get("/me/profile")
def get_profile(session: DatabaseSession, login_session: CurrentSession) -> ProfileResult:
    profile = session.get(LearningProfile, login_session.user_id)
    return ProfileResult(profile=ProfileFields.model_validate(profile) if profile else None)


@router.put("/me/profile")
def save_profile(payload: ProfileFields, session: DatabaseSession, login_session: CurrentSession) -> ProfileResult:
    role = session.get(Role, payload.role_id)
    if role is None or (role.owner_user_id is not None and role.owner_user_id != login_session.user_id):
        raise HTTPException(404, "岗位不存在")
    fields = payload.model_dump()
    session.execute(
        insert(LearningProfile)
        .values(user_id=login_session.user_id, **fields)
        .on_conflict_do_update(index_elements=[LearningProfile.user_id], set_=fields)
    )
    session.commit()
    return ProfileResult(profile=payload)

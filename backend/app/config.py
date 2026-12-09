"""Runtime configuration for database, LLM/Embedding providers, and runtime bounds."""

import os
from dataclasses import dataclass


def _env(name: str, default: str = "") -> str:
    return (os.getenv(name) or default).strip()


@dataclass(frozen=True)
class Settings:
    llm_provider: str
    llm_api_key: str
    llm_base_url: str
    llm_model: str
    llm_timeout_seconds: float
    embedding_provider: str
    embedding_api_key: str
    embedding_base_url: str
    embedding_model: str
    admin_email: str
    admin_password: str
    max_generation_concurrency: int
    max_rework_rounds: int
    offline_mode: bool


def load_settings() -> Settings:
    """Read environment variables dynamically so tests can override env cleanly."""
    provider = _env("LLM_PROVIDER", "deepseek").lower()
    llm_key = (
        _env("LLM_API_KEY")
        or _env("DEEPSEEK_API_KEY")
        or _env("QWEN_API_KEY")
        or _env("OPENAI_API_KEY")
    )
    default_base = (
        "https://dashscope.aliyuncs.com/compatible-mode/v1"
        if provider == "qwen"
        else "https://api.openai.com/v1"
        if provider == "openai"
        else "https://api.deepseek.com/v1"
    )
    default_model = (
        "qwen-plus"
        if provider == "qwen"
        else "gpt-4o-mini"
        if provider == "openai"
        else "deepseek-chat"
    )
    llm_base = _env("LLM_BASE_URL", default_base).rstrip("/")
    llm_model = _env("LLM_MODEL", default_model)

    emb_provider = _env("EMBEDDING_PROVIDER", "qwen").lower()
    emb_key = _env("EMBEDDING_API_KEY") or _env("QWEN_API_KEY") or _env("OPENAI_API_KEY")
    emb_base = _env(
        "EMBEDDING_BASE_URL",
        "https://dashscope.aliyuncs.com/compatible-mode/v1",
    ).rstrip("/")
    emb_model = _env("EMBEDDING_MODEL", "text-embedding-v3")

    return Settings(
        llm_provider=provider,
        llm_api_key=llm_key,
        llm_base_url=llm_base,
        llm_model=llm_model,
        llm_timeout_seconds=max(5.0, float(_env("LLM_TIMEOUT_SECONDS", "60"))),
        embedding_provider=emb_provider,
        embedding_api_key=emb_key,
        embedding_base_url=emb_base,
        embedding_model=emb_model,
        admin_email=_env("CAREERPILOT_ADMIN_EMAIL", "admin@careerpilot.local").casefold(),
        admin_password=_env("CAREERPILOT_ADMIN_PASSWORD", "careerpilot-admin-dev-only"),
        max_generation_concurrency=max(1, int(_env("CAREERPILOT_MAX_GEN_CONCURRENCY", "1"))),
        max_rework_rounds=2,
        offline_mode=_env("CAREERPILOT_OFFLINE_MODE", "0") == "1",
    )


def has_llm_key() -> bool:
    cfg = load_settings()
    return bool(cfg.llm_api_key) and not cfg.offline_mode


def has_embedding_key() -> bool:
    cfg = load_settings()
    return bool(cfg.embedding_api_key) and not cfg.offline_mode

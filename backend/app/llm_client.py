"""Unified OpenAI-compatible HTTP client for chat, streaming, embeddings, and case grading.

Adapted from StudyMate's ``app/llm/client.py`` and ``app/llm/embeddings.py`` using
``httpx.AsyncClient(trust_env=False)`` so proxy env vars do not break local calls
and deterministic ``httpx.AsyncBaseTransport`` instances can be injected in tests.
"""

from __future__ import annotations

import asyncio
import json
import re
from collections.abc import AsyncIterator
from typing import Any

import httpx

from app.config import has_embedding_key, has_llm_key, load_settings

_RETRYABLE_STATUS_CODES = {429, 500, 502, 503, 504}
_JSON_FENCE_RE = re.compile(r"```(?:json)?\s*([\s\S]*?)\s*```", re.IGNORECASE)


class LLMNotConfiguredError(RuntimeError):
    """Raised when no usable LLM API key is configured (or offline mode is enabled)."""


class EmbeddingNotConfiguredError(LLMNotConfiguredError):
    """Raised when no usable embedding API key is configured (or offline mode is enabled)."""


class LLMUpstreamError(RuntimeError):
    """Raised when an upstream OpenAI-compatible endpoint returns an error response."""

    def __init__(self, message: str, *, status_code: int | None = None):
        super().__init__(message)
        self.status_code = status_code


def _extract_balanced_object(text: str) -> str | None:
    start = text.find("{")
    if start == -1:
        return None
    depth = 0
    in_string = False
    escape = False
    for index in range(start, len(text)):
        ch = text[index]
        if in_string:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_string = False
            continue
        if ch == '"':
            in_string = True
        elif ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[start : index + 1]
    return None


def extract_json_object(raw_text: str) -> dict[str, Any]:
    """Parse a JSON object from raw model text, fenced code blocks, or surrounded prose."""
    candidates: list[str] = []
    stripped = (raw_text or "").strip()
    if stripped:
        candidates.append(stripped)
        for match in _JSON_FENCE_RE.finditer(stripped):
            fenced = match.group(1).strip()
            if fenced:
                candidates.append(fenced)
        balanced = _extract_balanced_object(stripped)
        if balanced:
            candidates.append(balanced)

    for candidate in candidates:
        try:
            parsed = json.loads(candidate)
        except json.JSONDecodeError:
            continue
        if isinstance(parsed, dict):
            return parsed
    raise ValueError("Unable to extract a JSON object from LLM response")


class LLMClient:
    """Async OpenAI-compatible chat and streaming client backed by httpx."""

    def __init__(
        self,
        api_key: str,
        base_url: str,
        model: str,
        provider: str = "deepseek",
        timeout: float = 60.0,
        max_retries: int = 2,
        transport: httpx.AsyncBaseTransport | None = None,
    ):
        if not api_key or not api_key.strip():
            raise LLMNotConfiguredError("模型密钥未配置，请设置 .env 中的 LLM_API_KEY")
        self.api_key = api_key.strip()
        self.base_url = base_url.rstrip("/")
        self.model = model
        self.provider = provider
        self.timeout = max(5.0, float(timeout))
        self.max_retries = max(0, int(max_retries))
        self._transport = transport

    def _build_client(self) -> httpx.AsyncClient:
        return httpx.AsyncClient(
            trust_env=False,
            transport=self._transport,
            timeout=httpx.Timeout(self.timeout, connect=min(10.0, self.timeout)),
        )

    def _headers(self) -> dict[str, str]:
        return {
            "Authorization": f"Bearer {self.api_key}",
            "Content-Type": "application/json",
        }

    def _build_payload(
        self,
        messages: list[dict[str, Any]],
        *,
        temperature: float,
        stream: bool,
        max_tokens: int | None = None,
        extra: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "model": self.model,
            "messages": messages,
            "temperature": temperature,
            "stream": stream,
        }
        if max_tokens is not None:
            payload["max_tokens"] = max_tokens
        if extra:
            payload.update(extra)
        return payload

    async def chat(
        self,
        messages: list[dict[str, Any]],
        temperature: float = 0.7,
        max_tokens: int | None = None,
        **extra: Any,
    ) -> str:
        """Execute a non-streaming chat completion request."""
        url = f"{self.base_url}/chat/completions"
        payload = self._build_payload(
            messages,
            temperature=temperature,
            stream=False,
            max_tokens=max_tokens,
            extra=extra,
        )
        last_error: Exception | None = None
        async with self._build_client() as client:
            for attempt in range(self.max_retries + 1):
                try:
                    resp = await client.post(url, headers=self._headers(), json=payload)
                except (httpx.TimeoutException, httpx.TransportError) as exc:
                    last_error = exc
                    if attempt < self.max_retries:
                        await asyncio.sleep(0.15 * (attempt + 1))
                        continue
                    raise LLMUpstreamError(f"LLM request failed: {exc}") from exc

                if resp.status_code in _RETRYABLE_STATUS_CODES and attempt < self.max_retries:
                    last_error = LLMUpstreamError(
                        f"HTTP {resp.status_code}: {resp.text[:300]}",
                        status_code=resp.status_code,
                    )
                    await asyncio.sleep(0.15 * (attempt + 1))
                    continue

                if resp.status_code >= 400:
                    raise LLMUpstreamError(
                        f"LLM HTTP {resp.status_code}: {resp.text[:300]}",
                        status_code=resp.status_code,
                    )

                body = resp.json()
                choices = body.get("choices") or []
                if not choices:
                    return ""
                message = choices[0].get("message") or {}
                content = message.get("content")
                return content if isinstance(content, str) else ""

        raise LLMUpstreamError(f"LLM request failed: {last_error}")

    async def chat_structured(
        self,
        messages: list[dict[str, Any]],
        temperature: float = 0.2,
        max_tokens: int | None = None,
        **extra: Any,
    ) -> dict[str, Any]:
        """Request JSON output using response_format=json_object with plain-chat JSON fallback."""
        try:
            raw = await self.chat(
                messages,
                temperature=temperature,
                max_tokens=max_tokens,
                response_format={"type": "json_object"},
                **extra,
            )
            return extract_json_object(raw)
        except LLMUpstreamError as exc:
            # Providers that reject response_format usually return HTTP 400/404/422.
            if exc.status_code not in {400, 404, 422}:
                raise
        except ValueError:
            pass

        fallback_raw = await self.chat(
            messages,
            temperature=temperature,
            max_tokens=max_tokens,
            **extra,
        )
        try:
            return extract_json_object(fallback_raw)
        except ValueError as exc:
            raise LLMUpstreamError("LLM did not return a valid JSON object") from exc

    async def chat_stream(
        self,
        messages: list[dict[str, Any]],
        temperature: float = 0.7,
        max_tokens: int | None = None,
        **extra: Any,
    ) -> AsyncIterator[str]:
        """Stream assistant text deltas from an OpenAI-compatible SSE endpoint."""
        url = f"{self.base_url}/chat/completions"
        payload = self._build_payload(
            messages,
            temperature=temperature,
            stream=True,
            max_tokens=max_tokens,
            extra=extra,
        )
        async with self._build_client() as client:
            for attempt in range(self.max_retries + 1):
                try:
                    async with client.stream("POST", url, headers=self._headers(), json=payload) as resp:
                        if resp.status_code in _RETRYABLE_STATUS_CODES and attempt < self.max_retries:
                            await resp.aread()
                            await asyncio.sleep(0.15 * (attempt + 1))
                            continue
                        if resp.status_code >= 400:
                            detail = (await resp.aread()).decode("utf-8", errors="replace")[:300]
                            raise LLMUpstreamError(
                                f"LLM stream HTTP {resp.status_code}: {detail}",
                                status_code=resp.status_code,
                            )

                        async for raw_line in resp.aiter_lines():
                            line = raw_line.strip()
                            if not line or line.startswith(":") or not line.startswith("data:"):
                                continue
                            data_str = line[5:].strip()
                            if data_str == "[DONE]":
                                return
                            try:
                                chunk = json.loads(data_str)
                            except json.JSONDecodeError:
                                continue
                            choices = chunk.get("choices") or []
                            if not choices:
                                continue
                            delta = choices[0].get("delta") or {}
                            text = delta.get("content")
                            if not isinstance(text, str):
                                text = choices[0].get("text")
                            if isinstance(text, str) and text:
                                yield text
                        return
                except (httpx.TimeoutException, httpx.TransportError) as exc:
                    if attempt < self.max_retries:
                        await asyncio.sleep(0.15 * (attempt + 1))
                        continue
                    raise LLMUpstreamError(f"LLM stream failed: {exc}") from exc


def get_llm_client(transport: httpx.AsyncBaseTransport | None = None) -> LLMClient:
    """Create a configured LLMClient from current environment settings."""
    if not has_llm_key():
        raise LLMNotConfiguredError("模型密钥未配置，请设置 .env 中的 LLM_API_KEY")
    cfg = load_settings()
    return LLMClient(
        api_key=cfg.llm_api_key,
        base_url=cfg.llm_base_url,
        model=cfg.llm_model,
        provider=cfg.llm_provider,
        timeout=cfg.llm_timeout_seconds,
        transport=transport,
    )


async def embed_texts(
    texts: list[str],
    batch_size: int = 10,
    *,
    transport: httpx.AsyncBaseTransport | None = None,
) -> list[list[float]]:
    """Batch-embed texts using OpenAI-compatible /embeddings with encoding_format='float'."""
    if not texts:
        return []
    if not has_embedding_key():
        raise EmbeddingNotConfiguredError("向量模型密钥未配置，请设置 .env 中的 EMBEDDING_API_KEY")

    cfg = load_settings()
    step = max(1, int(batch_size))
    url = f"{cfg.embedding_base_url}/embeddings"
    headers = {
        "Authorization": f"Bearer {cfg.embedding_api_key}",
        "Content-Type": "application/json",
    }
    vectors: list[list[float]] = []

    async with httpx.AsyncClient(
        trust_env=False,
        transport=transport,
        timeout=httpx.Timeout(30.0, connect=10.0),
    ) as client:
        for start in range(0, len(texts), step):
            batch = texts[start : start + step]
            payload = {
                "model": cfg.embedding_model,
                "input": batch,
                "encoding_format": "float",
            }
            resp: httpx.Response | None = None
            for attempt in range(3):
                try:
                    resp = await client.post(url, headers=headers, json=payload)
                except (httpx.TimeoutException, httpx.TransportError) as exc:
                    if attempt < 2:
                        await asyncio.sleep(0.15 * (attempt + 1))
                        continue
                    raise LLMUpstreamError(f"Embedding request failed: {exc}") from exc
                if resp.status_code in _RETRYABLE_STATUS_CODES and attempt < 2:
                    await asyncio.sleep(0.15 * (attempt + 1))
                    continue
                break

            assert resp is not None
            if resp.status_code >= 400:
                raise LLMUpstreamError(
                    f"Embedding HTTP {resp.status_code}: {resp.text[:300]}",
                    status_code=resp.status_code,
                )
            data = resp.json().get("data") or []
            rows = sorted(data, key=lambda item: int(item.get("index", 0)))
            if len(rows) != len(batch):
                raise LLMUpstreamError(
                    f"Embedding response count mismatch: expected {len(batch)}, got {len(rows)}"
                )
            vectors.extend([[float(v) for v in row["embedding"]] for row in rows])

    return vectors


async def embed_query(
    text: str,
    *,
    transport: httpx.AsyncBaseTransport | None = None,
) -> list[float]:
    """Embed a single query string."""
    rows = await embed_texts([text], batch_size=1, transport=transport)
    return rows[0] if rows else []


async def grade_practical_case(
    prompt: str,
    rubric: list[dict[str, Any]],
    submission: str,
    *,
    client: LLMClient | None = None,
    transport: httpx.AsyncBaseTransport | None = None,
) -> dict[str, Any]:
    """Grade a learner practical-case submission strictly against a structured rubric via LLM."""
    llm = client or get_llm_client(transport=transport)
    max_score = sum(max(0, int(item.get("max_score", 0) or 0)) for item in rubric)

    system_msg = (
        "你是岗位实战案例评分官。请严格依据给定的评分标准（rubric）逐条评估学员作答，"
        "不得编造评分标准之外的扣分项或虚构作答内容。必须返回 JSON 对象：\n"
        '{"rubric_breakdown": [{"criterion": str, "score": int, "max_score": int, "comment": str}], '
        '"suggestions": [str]}'
    )
    user_msg = (
        f"【案例题目】\n{prompt}\n\n"
        f"【评分标准】\n{json.dumps(rubric, ensure_ascii=False, indent=2)}\n\n"
        f"【学员作答】\n{submission}"
    )
    parsed = await llm.chat_structured(
        messages=[
            {"role": "system", "content": system_msg},
            {"role": "user", "content": user_msg},
        ],
        temperature=0.2,
    )

    raw_breakdown = parsed.get("rubric_breakdown")
    by_criterion: dict[str, dict[str, Any]] = {}
    ordered_raw: list[dict[str, Any]] = []
    if isinstance(raw_breakdown, list):
        for entry in raw_breakdown:
            if isinstance(entry, dict):
                ordered_raw.append(entry)
                name = str(entry.get("criterion") or "").strip()
                if name:
                    by_criterion[name] = entry

    breakdown: list[dict[str, Any]] = []
    for idx, item in enumerate(rubric):
        criterion = str(item.get("criterion") or f"评分项 {idx + 1}")
        item_max = max(0, int(item.get("max_score", 0) or 0))
        matched = by_criterion.get(criterion)
        if matched is None and idx < len(ordered_raw):
            matched = ordered_raw[idx]
        raw_score = 0
        comment = ""
        if matched is not None:
            try:
                raw_score = round(float(matched.get("score", 0) or 0))
            except (TypeError, ValueError):
                raw_score = 0
            comment = str(matched.get("comment") or "").strip()
        clamped = max(0, min(item_max, raw_score))
        feedback_text = comment or "已完成评分"
        breakdown.append(
            {
                "criterion": criterion,
                "score": clamped,
                "max_score": item_max,
                "comment": feedback_text,
                "feedback": feedback_text,
            }
        )

    raw_suggestions = parsed.get("suggestions")
    suggestions = (
        [str(item).strip() for item in raw_suggestions if str(item).strip()][:6]
        if isinstance(raw_suggestions, list)
        else []
    )
    total_score = sum(entry["score"] for entry in breakdown)
    return {
        "rubric_breakdown": breakdown,
        "total_score": total_score,
        "max_score": max_score,
        "suggestions": suggestions,
        "grading_mode": "llm",
    }

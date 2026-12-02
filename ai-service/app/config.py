"""Runtime configuration from environment variables (12-factor). Secrets never have defaults."""

from __future__ import annotations

import os
from dataclasses import dataclass, field


def _env(name: str, default: str | None = None) -> str | None:
    value = os.environ.get(name)
    return value if value not in (None, "") else default


@dataclass(frozen=True)
class Settings:
    # "auto" uses Anthropic when credentials are configured, otherwise the offline heuristic provider.
    llm_provider: str = field(default_factory=lambda: (_env("LLM_PROVIDER", "auto") or "auto").lower())
    anthropic_model: str = field(default_factory=lambda: _env("ANTHROPIC_MODEL", "claude-opus-5-5") or "claude-opus-5-5")
    anthropic_effort: str = field(default_factory=lambda: _env("ANTHROPIC_EFFORT", "medium") or "medium")
    anthropic_max_tokens: int = field(default_factory=lambda: int(_env("ANTHROPIC_MAX_TOKENS", "16000") or 16000))
    anthropic_timeout_seconds: float = field(default_factory=lambda: float(_env("ANTHROPIC_TIMEOUT_SECONDS", "50") or 50))
    embedding_provider: str = field(default_factory=lambda: (_env("EMBEDDING_PROVIDER", "hashing") or "hashing").lower())
    embedding_dimensions: int = field(default_factory=lambda: int(_env("EMBEDDING_DIMENSIONS", "384") or 384))
    max_events: int = field(default_factory=lambda: int(_env("MAX_EVENTS", "60") or 60))
    max_knowledge_chunks: int = field(default_factory=lambda: int(_env("MAX_KNOWLEDGE_CHUNKS", "8") or 8))
    max_chunk_chars: int = field(default_factory=lambda: int(_env("MAX_CHUNK_CHARS", "2000") or 2000))

    @property
    def anthropic_configured(self) -> bool:
        return bool(_env("ANTHROPIC_API_KEY") or _env("ANTHROPIC_AUTH_TOKEN") or _env("ANTHROPIC_PROFILE"))


settings = Settings()

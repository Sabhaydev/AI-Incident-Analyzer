from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Protocol

from ..schemas import AnalyzeRequest


class ProviderError(Exception):
    """The provider could not produce a usable analysis (network, quota, truncated or non-JSON output)."""


class ProviderRefusal(ProviderError):
    """The model declined the request (stop_reason == "refusal")."""


@dataclass
class ProviderResult:
    output: dict[str, Any]
    model: str
    input_tokens: int | None = None
    output_tokens: int | None = None


class LLMProvider(Protocol):
    name: str
    model: str
    #: True when the provider is not a language model (offline fallback); results are flagged as degraded.
    degraded: bool

    def analyze(self, request: AnalyzeRequest) -> ProviderResult: ...

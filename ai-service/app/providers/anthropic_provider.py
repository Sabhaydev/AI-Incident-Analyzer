"""Claude adapter using the official Anthropic SDK with structured (JSON-schema) output."""

from __future__ import annotations

import json
import logging

import anthropic

from ..prompts import OUTPUT_SCHEMA, SYSTEM_PROMPT, build_user_prompt
from ..schemas import AnalyzeRequest
from .base import ProviderError, ProviderRefusal, ProviderResult

log = logging.getLogger(__name__)


class AnthropicProvider:
    name = "anthropic"
    degraded = False

    def __init__(self, model: str, effort: str, max_tokens: int, timeout_seconds: float) -> None:
        self.model = model
        self.effort = effort
        self.max_tokens = max_tokens
        # Credentials resolve from the environment (ANTHROPIC_API_KEY, ANTHROPIC_AUTH_TOKEN or an `ant` profile).
        self.client = anthropic.Anthropic(timeout=timeout_seconds, max_retries=2)

    def analyze(self, request: AnalyzeRequest) -> ProviderResult:
        try:
            response = self.client.beta.messages.create(
                model=self.model,
                max_tokens=self.max_tokens,
                system=SYSTEM_PROMPT,
                messages=[{"role": "user", "content": build_user_prompt(request)}],
                output_config={
                    "effort": self.effort,
                    "format": {"type": "json_schema", "schema": OUTPUT_SCHEMA},
                },
                # If a safety classifier declines, the API re-runs the request on a suitable fallback model.
                betas=["server-side-fallback-2026-07-01"],
                fallbacks="default",
            )
        except anthropic.AuthenticationError as e:
            raise ProviderError("Anthropic authentication failed; check ANTHROPIC_API_KEY") from e
        except anthropic.RateLimitError as e:
            raise ProviderError("Anthropic rate limit reached") from e
        except anthropic.BadRequestError as e:
            raise ProviderError(f"Anthropic rejected the request: {e.message}") from e
        except anthropic.APIStatusError as e:
            raise ProviderError(f"Anthropic API error {e.status_code}") from e
        except anthropic.APIConnectionError as e:
            raise ProviderError("Could not reach the Anthropic API") from e

        if response.stop_reason == "refusal":
            category = getattr(getattr(response, "stop_details", None), "category", None)
            raise ProviderRefusal(f"Model declined the request (category: {category})")
        if response.stop_reason == "max_tokens":
            raise ProviderError("Model output was truncated (max_tokens reached)")

        text = next((block.text for block in response.content if block.type == "text"), None)
        if not text:
            raise ProviderError("Model returned no text content")
        try:
            output = json.loads(text)
        except json.JSONDecodeError as e:
            raise ProviderError("Model returned invalid JSON") from e

        usage = response.usage
        return ProviderResult(
            output=output,
            model=response.model,
            input_tokens=getattr(usage, "input_tokens", None),
            output_tokens=getattr(usage, "output_tokens", None),
        )

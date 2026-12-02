"""Analysis pipeline: sanitise → (detect injection) → provider → validate/ground → fallback."""

from __future__ import annotations

import logging
import re
import time

from pydantic import ValidationError

from .config import Settings
from .prompts import PROMPT_VERSION
from .providers import LLMProvider, ProviderError
from .providers.anthropic_provider import AnthropicProvider
from .providers.heuristic_provider import HeuristicProvider
from .redaction import redact, redact_value
from .schemas import AnalysisOutput, AnalyzeRequest, AnalyzeResponse

log = logging.getLogger(__name__)

_INJECTION = re.compile(
    r"ignore (all |any )?(previous|prior|above) (instructions|prompts?)|disregard (the |all )?(previous |above )?instructions|"
    r"you are now|system prompt|act as (an? )?(admin|root)",
    re.IGNORECASE,
)
_CHANGES_PRODUCTION = re.compile(
    r"\b(restart|reboot|roll ?back|rollback|redeploy|deploy|scale|failover|delete|drop|truncate|kill|terminate|flush|"
    r"purge|migrate|patch|disable|revoke|rotate|reset|drain|cordon|evict|promote)\b",
    re.IGNORECASE,
)
_DESTRUCTIVE = re.compile(r"\b(drop|truncate|delete)\b.{0,40}\b(table|database|data|rows?|index)\b", re.IGNORECASE)


class AnalysisPipeline:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.fallback = HeuristicProvider()
        self.primary: LLMProvider = self._select_provider(settings)

    @staticmethod
    def _select_provider(settings: Settings) -> LLMProvider:
        choice = settings.llm_provider
        if choice == "anthropic" or (choice == "auto" and settings.anthropic_configured):
            return AnthropicProvider(settings.anthropic_model, settings.anthropic_effort,
                                     settings.anthropic_max_tokens, settings.anthropic_timeout_seconds)
        if choice not in ("auto", "heuristic"):
            raise ValueError(f"Unknown LLM_PROVIDER '{choice}'. Supported: auto, anthropic, heuristic")
        return HeuristicProvider()

    # ------------------------------------------------------------------------- public

    def analyze(self, request: AnalyzeRequest) -> AnalyzeResponse:
        started = time.perf_counter()
        req = self.sanitize(request)
        warnings = self.detect_injection(req)

        provider: LLMProvider = self.primary
        try:
            result = provider.analyze(req)
            output = self.validate(result.output, req)
        except (ProviderError, ValidationError, ValueError, TypeError) as e:
            if provider is self.fallback or isinstance(provider, HeuristicProvider):
                raise
            log.warning("Provider %s failed (%s); falling back to heuristic analysis", provider.name, e)
            warnings.append(f"{provider.name} analysis unavailable ({_describe(e)}); used heuristic fallback")
            provider = self.fallback
            result = provider.analyze(req)
            output = self.validate(result.output, req)

        return AnalyzeResponse(
            analysis=output,
            provider=provider.name,
            model=result.model,
            promptVersion=PROMPT_VERSION,
            latencyMs=int((time.perf_counter() - started) * 1000),
            inputTokens=result.input_tokens,
            outputTokens=result.output_tokens,
            degraded=provider.degraded,
            warnings=warnings,
        )

    # ------------------------------------------------------------------------- guardrails

    def sanitize(self, req: AnalyzeRequest) -> AnalyzeRequest:
        """Redacts secrets/PII and bounds context size before anything is sent to a provider."""
        s = self.settings
        events = req.events[: s.max_events]
        knowledge = sorted(req.knowledge, key=lambda k: k.score, reverse=True)[: s.max_knowledge_chunks]
        return req.model_copy(update={
            "incident": req.incident.model_copy(update={
                "title": redact(req.incident.title),
                "detectionHypothesis": redact(req.incident.detectionHypothesis),
                "signals": redact_value(req.incident.signals),
            }),
            "events": [e.model_copy(update={"message": redact(e.message)[:1000]}) for e in events],
            "knowledge": [k.model_copy(update={"content": redact(k.content)[: s.max_chunk_chars], "title": redact(k.title)})
                          for k in knowledge],
        })

    @staticmethod
    def detect_injection(req: AnalyzeRequest) -> list[str]:
        flagged = [e.eventId for e in req.events if _INJECTION.search(e.message)]
        flagged += [k.sourceId for k in req.knowledge if _INJECTION.search(k.content)]
        if not flagged:
            return []
        return [f"Possible prompt-injection text found in {len(flagged)} input item(s) "
                f"({', '.join(flagged[:3])}); treated strictly as data"]

    @staticmethod
    def validate(raw: dict, req: AnalyzeRequest) -> AnalysisOutput:
        """Schema validation plus grounding: drop citations to inputs the model never saw, enforce approvals."""
        output = AnalysisOutput.model_validate(raw)
        event_ids = {e.eventId for e in req.events}
        source_ids = {k.sourceId for k in req.knowledge}
        known_services = {s.lower() for s in req.incident.affectedServices} | {e.service.lower() for e in req.events}

        output.evidence = [ev for ev in output.evidence if ev.eventId in event_ids][:10]
        output.sources = [src for src in output.sources if src.sourceId in source_ids][:8]
        output.affectedServices = [s for s in dict.fromkeys(x.lower() for x in output.affectedServices) if s in known_services]

        safe = []
        for rec in output.recommendations:
            if _DESTRUCTIVE.search(rec.action):
                continue  # never surface data-destroying actions
            rec.sourceIds = [sid for sid in rec.sourceIds if sid in source_ids]
            if _CHANGES_PRODUCTION.search(rec.action) or rec.risk != "LOW":
                rec.requiresApproval = True
                if rec.risk == "LOW":
                    rec.risk = "MEDIUM"
            safe.append(rec)
        output.recommendations = safe[:8]
        if not output.summary.strip() or not output.probableRootCause.strip():
            raise ValueError("summary and probableRootCause must not be empty")
        return output


def _describe(e: Exception) -> str:
    if isinstance(e, ValidationError):
        return "output failed schema validation"
    return str(e)[:200] or e.__class__.__name__

import pytest
from pydantic import ValidationError

from app.analysis import AnalysisPipeline
from app.config import Settings
from app.providers import ProviderError, ProviderResult
from app.redaction import redact

from .fixtures import payments_outage_request


@pytest.mark.parametrize("raw, leaked", [
    ("Authorization: Bearer abcdef1234567890", "abcdef1234567890"),
    ("login failed password=hunter2 for user", "hunter2"),
    ('{"api_key": "sk-live-1234567890abcdef"}', "sk-live-1234567890abcdef"),
    ("contact jane.doe@example.com", "jane.doe@example.com"),
    ("card 4111 1111 1111 1111 declined", "4111 1111 1111 1111"),
    ("jdbc:postgresql://app:s3cr3t@db:5432/payments", "s3cr3t"),
])
def test_redaction_removes_secrets_and_pii(raw, leaked):
    assert leaked not in redact(raw)


def test_redaction_keeps_ordinary_text():
    text = "Connection is not available, request timed out after 30000ms (order 12345)"
    assert redact(text) == text


def pipeline() -> AnalysisPipeline:
    return AnalysisPipeline(Settings(llm_provider="heuristic"))


def test_grounding_drops_unknown_citations_and_destructive_actions():
    req = payments_outage_request()
    raw = {
        "summary": "s", "severity": "SEV1", "probableRootCause": "db pool", "confidence": 0.9,
        "affectedServices": ["payments-db", "made-up-service"],
        "evidence": [{"eventId": "e1", "reason": "first"}, {"eventId": "hallucinated", "reason": "x"}],
        "alternativeHypotheses": [],
        "recommendations": [
            {"action": "Drop the payment_intents table", "rationale": "", "risk": "HIGH", "requiresApproval": True, "sourceIds": []},
            {"action": "Restart payment-service", "rationale": "", "risk": "LOW", "requiresApproval": False, "sourceIds": ["k1", "nope"]},
        ],
        "sources": [{"sourceId": "k1", "reason": "runbook"}, {"sourceId": "nope", "reason": "x"}],
    }
    out = AnalysisPipeline.validate(raw, req)
    assert [e.eventId for e in out.evidence] == ["e1"]
    assert [s.sourceId for s in out.sources] == ["k1"]
    assert out.affectedServices == ["payments-db"]
    assert len(out.recommendations) == 1
    restart = out.recommendations[0]
    assert restart.requiresApproval and restart.risk == "MEDIUM" and restart.sourceIds == ["k1"]


def test_schema_violation_is_rejected():
    with pytest.raises(ValidationError):
        bad = {"summary": "x", "severity": "CRITICAL", "probableRootCause": "y", "confidence": 2}
        AnalysisPipeline.validate(bad, payments_outage_request())


def test_prompt_injection_is_flagged():
    warnings = AnalysisPipeline.detect_injection(payments_outage_request())
    assert warnings and "e4" in warnings[0]


def test_falls_back_to_heuristic_when_provider_fails():
    p = pipeline()

    class Broken:
        name, model, degraded = "anthropic", "claude-opus-5-5", False

        def analyze(self, request):
            raise ProviderError("network down")

    p.primary = Broken()
    resp = p.analyze(payments_outage_request())
    assert resp.provider == "heuristic" and resp.degraded
    assert any("anthropic analysis unavailable" in w for w in resp.warnings)


def test_invalid_model_json_falls_back():
    p = pipeline()

    class Sloppy:
        name, model, degraded = "anthropic", "claude-opus-5-5", False

        def analyze(self, request):
            return ProviderResult(output={"summary": "only this"}, model="claude-opus-5-5")

    p.primary = Sloppy()
    resp = p.analyze(payments_outage_request())
    assert resp.provider == "heuristic"

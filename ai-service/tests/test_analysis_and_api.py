from fastapi.testclient import TestClient

from app.embeddings import HashingEmbedder
from app.main import app
from app.prompts import build_user_prompt
from app.providers.heuristic_provider import HeuristicProvider

from .fixtures import payments_outage_request

client = TestClient(app)


def test_heuristic_identifies_upstream_origin_and_cites_runbook():
    out = HeuristicProvider().build(payments_outage_request())
    assert out["probableRootCause"].startswith("payments-db")
    assert out["evidence"][0]["eventId"] == "e1"
    assert any("k1" in r["sourceIds"] for r in out["recommendations"])
    terminate = next(r for r in out["recommendations"] if "Terminate" in r["action"])
    assert terminate["requiresApproval"] is True


def test_prompt_wraps_untrusted_data_in_tags():
    prompt = build_user_prompt(payments_outage_request())
    for tag in ("<incident>", "<events", "<knowledge_base", "<service_graph>"):
        assert tag in prompt


def test_embeddings_are_deterministic_and_lexically_meaningful():
    e = HashingEmbedder(384)
    a, b, c = e.embed([
        "connection pool exhausted in payments database",
        "payments database connection pool exhaustion runbook",
        "catalog pricing rule null pointer after deployment",
    ])
    assert a == e.embed(["connection pool exhausted in payments database"])[0]
    dot = lambda x, y: sum(i * j for i, j in zip(x, y, strict=True))
    assert dot(a, b) > dot(a, c)


def test_api_analyze_and_health():
    assert client.get("/health").json()["status"] == "UP"
    resp = client.post("/v1/analyze", json=payments_outage_request().model_dump(mode="json"))
    assert resp.status_code == 200
    body = resp.json()
    assert body["analysis"]["severity"] == "SEV1"
    assert body["promptVersion"].startswith("incident-analysis/")
    assert body["warnings"]  # injection detected in fixture


def test_api_embed_validates_input():
    assert client.post("/v1/embed", json={"texts": []}).status_code == 422
    ok = client.post("/v1/embed", json={"texts": ["hello world"]}).json()
    assert ok["dimensions"] == 384 and len(ok["embeddings"][0]) == 384

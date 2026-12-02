# AI service contract (Java core ⇄ Python AI service)

Base URL: `AI_SERVICE_URL` (default `http://localhost:8000`). Internal-only; not exposed through nginx.

## `POST /v1/analyze`

Request (built by `AnalysisService`):

```json
{
  "incident": {
    "id": "uuid", "key": "INC-1001", "title": "…", "severity": "SEV1", "status": "OPEN",
    "startedAt": "2026-10-09T09:12:00Z", "primaryService": "payment-service",
    "affectedServices": ["payments-db", "payment-service"],
    "signals": { "errorCount": 186, "http5xxCount": 138, "suspectedOrigin": { "service": "payments-db", "reasons": ["…"] } },
    "detectionHypothesis": "Likely originates in payments-db …"
  },
  "events": [
    { "eventId": "uuid", "timestamp": "…", "service": "payments-db", "level": "ERROR", "message": "…",
      "exceptionType": "org.postgresql.util.PSQLException", "httpStatus": null, "endpoint": null,
      "traceId": "…", "relation": "ROOT_CAUSE_CANDIDATE" }
  ],
  "knowledge": [ { "sourceId": "chunk-uuid", "documentId": "uuid", "title": "Runbook: …", "content": "…", "score": 0.54 } ],
  "serviceGraph": [ { "service": "payment-service", "dependsOn": ["payments-db", "fraud-service"] } ]
}
```

Response:

```json
{
  "analysis": {
    "summary": "…", "severity": "SEV1", "probableRootCause": "…", "confidence": 0.84,
    "affectedServices": ["payments-db", "payment-service"],
    "evidence": [ { "eventId": "uuid", "reason": "…" } ],
    "alternativeHypotheses": ["…"],
    "recommendations": [ { "action": "…", "rationale": "…", "risk": "MEDIUM", "requiresApproval": true, "sourceIds": ["chunk-uuid"] } ],
    "sources": [ { "sourceId": "chunk-uuid", "reason": "…" } ]
  },
  "provider": "anthropic", "model": "claude-opus-5-5", "promptVersion": "incident-analysis/v1.3",
  "latencyMs": 8421, "inputTokens": 6120, "outputTokens": 1180, "degraded": false,
  "warnings": ["Possible prompt-injection text found in 1 input item(s) (…); treated strictly as data"]
}
```

Guarantees enforced by **both** sides:

- `evidence[].eventId` ⊆ request event ids; `sources[].sourceId` and `recommendations[].sourceIds` ⊆ request
  knowledge ids. Anything else is dropped.
- `affectedServices` ⊆ services present in the request.
- Production-changing actions → `requiresApproval: true`, risk ≥ MEDIUM; data-destroying actions removed.
- `confidence` clamped to [0, 1]; `severity` ∈ SEV1–SEV4; `summary` and `probableRootCause` required.

Errors: `422` invalid request, `502` when even the heuristic fallback fails. The Java core treats any failure
or timeout (`app.ai.timeout`, default 60s) as "AI unavailable" and stores a rule-based analysis.

## `POST /v1/embed`

`{"texts": ["…"]}` (1–256 items) → `{"model": "hashing-384-v1", "dimensions": 384, "embeddings": [[…]]}`.
Texts are redacted before embedding.

## `GET /health`, `GET /metrics`

Provider, model and embedding model, plus Prometheus metrics.

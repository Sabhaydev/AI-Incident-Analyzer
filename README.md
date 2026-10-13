# AI Incident Analyzer

**Production-style observability and incident-response platform.** It ingests application logs, detects abnormal
behaviour, correlates failures across services into incidents, finds the most likely origin, and produces an
explainable, evidence-linked AI analysis grounded in your runbooks. Humans approve every action.

> logs → ingestion → normalization → detection → correlation → incident → AI analysis → recommended action → human review

Stack: **Java 21 · Spring Boot 3.5 · PostgreSQL + pgvector · Kafka · Redis · Python FastAPI · Claude (Anthropic SDK) ·
Angular 22 · OpenTelemetry · Prometheus · Grafana · Docker · GitHub Actions**

## What it does

| | |
|---|---|
| **Ingestion** | REST (single/batch, idempotency keys), file upload (JSON, JSON lines, logfmt, plain text with stack traces) and a shipper API key. Flexible field names; secrets and personal data redacted before storage; invalid events quarantined with a reason. |
| **Detection** | Event-time sliding windows per service: FATAL events, HTTP 5xx spikes, error bursts, repeated fingerprints, error rate vs. a 30-minute baseline, p95 latency. Thresholds configurable per service. |
| **Correlation** | Groups failures by trace id, error fingerprint and dependency graph. Ranks the likely origin (upstream position, first to fail, order within traces, causal vs. symptom errors) and keeps evidence links to every source event. |
| **Scoring** | Transparent 0–100 impact score with named factors maps to SEV1–SEV4; auto-escalates as the blast radius grows. |
| **AI analysis** | Summary, probable root cause, confidence, alternative hypotheses, evidence links and risk-rated recommendations citing runbooks. Structured JSON output validated twice (schema + grounding). Falls back to deterministic analysis when the model is unavailable. |
| **Knowledge (RAG)** | Markdown/PDF/DOCX runbooks and postmortems, section-aware chunking, hybrid vector + keyword retrieval (pgvector), versioned re-indexing. |
| **Response** | Incident lifecycle, owner, severity, notes, timeline, similar past incidents, approve/reject recommendations (recorded, never executed), full audit trail. |
| **Live console** | Dashboard with live event stream (SSE), swimlane timeline of the cascade, dependency graph with the suspected origin, log explorer, service registry, knowledge search, audit, user admin. |

## Quick start (no Docker)

Prerequisites: Java 21, Maven 3.9+, Node 22+, Python 3.11+.

```bash
# 1. AI service (offline heuristic mode; set ANTHROPIC_API_KEY to use Claude)
cd ai-service && python -m venv .venv && .venv/Scripts/pip install -r requirements.txt   # macOS/Linux: .venv/bin/pip
.venv/Scripts/python -m uvicorn app.main:app --port 8000

# 2. Backend (embedded H2 database, in-process pipeline) → http://localhost:8080/swagger-ui.html
cd backend && mvn spring-boot:run

# 3. Frontend → http://localhost:4200
cd frontend && npm install && npx ng serve
```

On Windows, `scripts/dev-start.ps1` starts all three; elsewhere use `scripts/dev-start.sh`.

**Demo accounts** (seeded locally; disable with `SEED_DEMO_DATA=false`):

| Role | Email | Password |
|---|---|---|
| Engineer | engineer@incident-analyzer.dev | `Engineer#2026` |
| Admin | admin@incident-analyzer.dev | `Admin#2026` |
| Viewer (read-only) | viewer@incident-analyzer.dev | `Viewer#2026` |

Then on **Overview → Demo scenarios**, run **Payments database outage** and follow [`docs/demo-script.md`](docs/demo-script.md).

### Enable Claude

```bash
export ANTHROPIC_API_KEY=sk-ant-...        # PowerShell: $env:ANTHROPIC_API_KEY="sk-ant-..."
# optional: ANTHROPIC_MODEL (default claude-opus-5-5), ANTHROPIC_EFFORT (low|medium|high)
```

Without a key the AI service runs its deterministic heuristic provider, and analyses are labelled *degraded* in the UI.

## Full stack with Docker

```bash
cp .env.example .env      # set DB_PASSWORD and JWT_SECRET (32+ chars), optionally ANTHROPIC_API_KEY
docker compose up --build
```

| URL | |
|---|---|
| http://localhost:4200 | Console (nginx → backend) |
| http://localhost:8080/swagger-ui.html | OpenAPI / Swagger |
| http://localhost:3000 | Grafana: *Incident Analyzer — platform health* |
| http://localhost:9090 | Prometheus |

The `docker` profile switches to PostgreSQL + pgvector, Kafka (KRaft) with a dead-letter topic, Redis-backed rate
limits and idempotency, JSON logs, and OTLP traces to the OpenTelemetry Collector.

## Repository layout

```
backend/          Spring Boot modular monolith (auth, users, services, logs, detection, correlation,
                  incidents, ai, knowledge, audit, metrics, messaging, demo)
ai-service/       FastAPI: providers (Claude / heuristic), prompts, redaction, validation, embeddings
frontend/         Angular console (standalone components, signals, SSE live updates)
infrastructure/   Prometheus, Grafana provisioning + dashboard, OpenTelemetry Collector
docs/             architecture, ADRs, AI-service contract, demo script, runbooks
samples/          example log file for the upload flow
.github/workflows CI: tests, lint, Testcontainers, Trivy scans, image builds, staging + gated production
```

## Architecture & decisions

- [Architecture overview](docs/architecture/overview.md): component diagram, end-to-end flow, security model
- [AI service contract](docs/api/ai-service-contract.md)
- ADRs:
  - [001 modular monolith](docs/adr/ADR-001-modular-monolith.md)
  - [002 pgvector](docs/adr/ADR-002-pgvector.md)
  - [003 Kafka](docs/adr/ADR-003-kafka-async-processing.md)
  - [004 Python AI service](docs/adr/ADR-004-python-ai-service.md)
  - [005 human approval](docs/adr/ADR-005-human-approval.md)
  - [006 provider-agnostic LLM](docs/adr/ADR-006-provider-agnostic-llm.md)
  - [007 OpenTelemetry](docs/adr/ADR-007-opentelemetry.md)
  - [008 embedded local profile](docs/adr/ADR-008-embedded-local-profile.md)

## API (selection)

| Method | Endpoint | Purpose |
|---|---|---|
| POST | `/api/v1/auth/login` | Authenticate (JWT) |
| POST | `/api/v1/logs`, `/logs/batch`, `/logs/upload` | Ingest one event, a batch (`Idempotency-Key`) or a file |
| GET | `/api/v1/logs` | Search: service, level, text, trace, fingerprint, time, incident |
| GET | `/api/v1/incidents`, `/incidents/{id}`, `/incidents/{id}/timeline` | List, detail, correlated timeline |
| PATCH | `/api/v1/incidents/{id}/status`, `/incidents/{id}` | Lifecycle; severity / owner |
| POST | `/api/v1/incidents/{id}/analyze` | (Re-)run AI analysis (async) |
| POST | `/api/v1/incidents/{id}/analyses/{aid}/recommendations/{i}/decision` | Approve / reject a recommendation |
| POST/GET | `/api/v1/knowledge/documents`, `/knowledge/search` | Upload/index documents, hybrid retrieval |
| GET | `/api/v1/services`, `/services/graph` | Registry with health; dependency graph |
| GET | `/api/v1/metrics/summary`, `/health`, `/audit`, `/stream` | Dashboard metrics, health, audit (admin), SSE |

Full interactive docs: `/swagger-ui.html`.

## Testing

```bash
cd backend && mvn verify          # unit + end-to-end integration test (embedded DB)
cd backend && mvn verify -Pci     # + Testcontainers PostgreSQL/pgvector migration test (needs Docker)
cd ai-service && pytest && ruff check app tests
cd frontend && npx ng test --watch=false && npx ng build
```

The backend integration test drives the whole flow: login and role checks → batch ingest with one malformed event
(quarantined) and an idempotent retry → detection opens an incident → analysis falls back to rule-based when the AI
service is unreachable → lifecycle validation → timeline and audit assertions.

## Failure behaviour

| Failure | Behaviour |
|---|---|
| LLM / AI service unavailable or invalid output | Incident kept; deterministic analysis stored as *degraded*; retry from the UI |
| Embedding provider unavailable | Documents indexed for keyword retrieval; embeddings back-filled automatically |
| Kafka unavailable | Publisher falls back to local detection; consumer retries with back-off, then `dead-letter` |
| Redis unavailable | Rate limiter fails open (logged); idempotency degrades to best effort |
| Malformed events | Quarantined with reason (UI → Logs → Quarantine) |
| Duplicate events | De-duplicated by `eventId` (deterministic when absent) and `Idempotency-Key` |
| Database unavailable | Health endpoint reports DOWN; requests fail fast |

## Configuration

All settings are in `backend/src/main/resources/application.yml` (`app.*`) and are overridable by environment
variables. Highlights: `JWT_SECRET`, `INGESTION_API_KEY`, `AI_SERVICE_URL`, `AI_AUTO_ANALYZE(_DELAY)`,
`RATE_LIMIT_*`, detection thresholds under `app.detection`, and log retention under `app.retention` (incident
evidence is never purged).

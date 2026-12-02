# Architecture overview

```mermaid
flowchart LR
    subgraph Clients
      UI[Angular console]
      Shippers[Log shippers / apps]
    end
    UI -- HTTPS /api + SSE --> NGINX[nginx]
    Shippers -- POST /api/v1/logs* --> NGINX
    NGINX --> API

    subgraph Core["Spring Boot core (modular monolith)"]
      API[REST controllers + Spring Security]
      ING[logs: validate · normalize · redact · fingerprint]
      PIPE{{LogEventPipeline}}
      DET[detection: sliding windows + rules]
      COR[correlation: traces · fingerprints · dependency graph · causal ranking]
      INC[incidents: lifecycle · timeline · comments]
      AN[ai: evidence selection · retrieval · validation · fallback]
      KB[knowledge: extract · chunk · embed · hybrid search]
      AUD[audit]
      API --> ING --> PIPE --> DET --> COR --> INC
      INC -- IncidentCreated --> AN
      AN --> KB
    end

    PIPE <-. docker profile .-> KAFKA[(Kafka)]
    Core --> PG[(PostgreSQL + pgvector)]
    Core -. rate limits / idempotency .-> REDIS[(Redis)]
    AN -- /v1/analyze --> AIS
    KB -- /v1/embed --> AIS

    subgraph AIS["Python AI service"]
      RED[redaction + injection detection] --> PROMPT[versioned prompt] --> LLM[LLMProvider: Claude / heuristic] --> VAL[schema + grounding validation]
    end
    LLM --> ANTH[(Anthropic API)]

    Core -- OTLP --> OTEL[OTel Collector]
    Core & AIS -- /metrics --> PROM[Prometheus] --> GRAF[Grafana]
```

## Request flow: log line → incident → analysis

1. **Ingest** (`POST /api/v1/logs`, `/batch`, `/upload`): rate-limited per caller (weighted by batch size),
   optional `Idempotency-Key`. Each event is normalized (`LogNormalizer` accepts many field-name conventions,
   epoch or ISO timestamps, embedded stack traces), redacted (`Redactor`: secrets, tokens, connection-string
   passwords, emails, card numbers), fingerprinted (`Fingerprinter`: service + exception + message template), and
   de-duplicated by `eventId` (deterministic when absent). Invalid events go to `quarantined_events` with the reason.
2. **Hand-off**: after commit, events are published to `LogEventPipeline` (in-process queue or Kafka).
3. **Detect** (`DetectionEngine`, event-time windows per service):
   - `FATAL_EVENT`: any FATAL.
   - `HTTP_5XX_SPIKE`: ≥ N 5xx responses in the window.
   - `ERROR_BURST`: ≥ N errors in the window.
   - `REPEATED_FINGERPRINT`: the same error ≥ N times.
   - `ERROR_RATE_BASELINE`: errors per minute ≥ k × the 30-minute baseline.
   - `LATENCY_P95`: p95 above the threshold.

   Thresholds can be overridden per service. Errors that match an active incident are attached to it instead,
   which prevents duplicate incidents for one outage.
4. **Correlate** (`CorrelationEngine`): every active incident is anchored on its **suspected origin**. An error
   joins an incident when it:
   - shares a trace id or error fingerprint with the incident's (non-topological) evidence, or
   - comes from the origin itself, or
   - comes from a dependency of the origin (a deeper cause), or
   - comes from a dependent of the origin **and reads like a dependency failure**: timeouts, refused connections,
     "upstream returned 5xx".

   Topology-only matches must fall within 2 minutes of the incident's latest activity, and they don't add their
   trace ids or fingerprints to the incident's matching index. Without these rules, hub services such as the
   gateway, or a degraded shared cache, would chain unrelated failures into one incident.

   A detection candidate merges into the incident it relates to most strongly (shared traces, then causal
   topology), or opens a new one. A new incident pulls in evidence from:
   - the candidate's causal chain (its dependencies and dependents, not siblings) over the previous 2 minutes,
     including warnings from dependencies, and excluding events that already belong to another incident;
   - every log sharing a trace id with the trigger events. `RootCauseRanker` then scores each affected service on:
   - its upstream position in the dependency graph
   - how early its errors start
   - which service fails first within shared traces
   - causal keywords (timeouts, refused connections, pool exhaustion) versus bare 5xx symptoms

   The top service's earliest events are flagged `ROOT_CAUSE_CANDIDATE`.
5. **Score** (`IncidentScorer`): transparent points for volume, FATAL events, user impact (5xx), baseline
   deviation, blast radius, dependency position, criticality, latency and recurrence. The total maps to
   SEV1–SEV4, and severity auto-escalates (never auto-downgrades) as more evidence arrives.
6. **Analyze** (`AnalysisService`, asynchronous; automatic about 20s after creation so the cascade is captured):
   - Select up to 40 evidence events by relation priority, at most 3 per fingerprint.
   - Run hybrid retrieval, plus the matching runbooks' Diagnosis/Mitigation sections.
   - Send the bounded, redacted context to the AI service.
   - Validate the result (schema, grounding, approval rules) and store it with provenance: provider, model,
     prompt version, latency and tokens.

   On any failure, a deterministic rule-based analysis is stored and marked `degraded`.
7. **Respond**: the engineer works the incident:
   - Lifecycle: OPEN → ACKNOWLEDGED → INVESTIGATING → MITIGATED → RESOLVED → CLOSED. Resolving requires a
     resolution summary, and an incident can be reopened.
   - Owner, severity and investigation notes.
   - Approve or reject AI recommendations. Approval is recorded, never executed.

   Every step is in the incident timeline and the audit trail.

## Live updates

`GET /api/v1/stream` is a Server-Sent Events stream with `logs`, `incident`, `analysis` and `demo` notifications.
The browser consumes it with `fetch()` so the bearer token stays in a header, then re-fetches details through the
normal authorized API.

## Security model

- JWT (HS256) access tokens, 8h by default; roles ADMIN / ENGINEER / VIEWER, enforced on every endpoint in Spring
  Security regardless of the UI. Log shippers can use a static `X-API-Key` that only grants `ROLE_INGEST` on the
  ingestion routes.
- BCrypt(12) passwords and a constant-time login path for unknown users. Login and AI-analysis endpoints are rate
  limited.
- Only parameterized SQL (JPA/JPQL, `JdbcTemplate` placeholders).
- Request size limits: 25 MB multipart, batches of up to 5,000 events, messages up to 16k characters.
- Content-Security-Policy and standard security headers in both nginx and Spring.
- Redaction before persistence **and** before every model call. Logs and documents are treated as untrusted
  data, and prompt-injection text is detected and reported.
- Containers run as non-root users. Secrets come only from the environment (`.env` is git-ignored).

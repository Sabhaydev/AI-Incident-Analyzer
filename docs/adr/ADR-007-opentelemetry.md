# ADR-007: OpenTelemetry as the telemetry standard

- **Status:** Accepted
- **Date:** 2026-10-09

## Decision

- **Traces:** Micrometer Tracing with the OpenTelemetry bridge exports OTLP/HTTP to an OpenTelemetry Collector
  (`OTEL_TRACES_ENABLED=true` in Docker). Trace and span ids are added to every JSON log line (MDC).
- **Metrics:** Micrometer → Prometheus (`/actuator/prometheus`, AI service `/metrics`), visualised in the
  provisioned Grafana dashboard *Incident Analyzer — platform health*.
- **Logs:** Structured JSON (logstash encoder) in every profile except `local`.

Custom metrics: `analyzer.ingestion.events{outcome}`, `analyzer.detection.candidates{rule}`,
`analyzer.incidents.created`, `analyzer.pipeline.queue.depth`, `analyzer.ai.analyze.latency`, `analyzer.ai.failures`,
`analyzer.rag.retrieval.latency`; AI service: `ai_analyses_total{provider,degraded}`, `ai_analysis_seconds`,
`ai_tokens_total{direction}`.

## Consequences

The collector is the single integration point: switching to Tempo, Jaeger or a SaaS backend is a collector config
change, not a code change.

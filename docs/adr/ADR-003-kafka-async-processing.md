# ADR-003: Kafka for asynchronous log processing (with an in-process fallback)

- **Status:** Accepted
- **Date:** 2026-10-09

## Context

Ingestion is bursty (an outage produces most of its logs in a few minutes), and detection must not slow down the
ingestion API. Local development and CI, however, should not require a broker.

## Decision

Ingestion validates, normalizes, redacts and **persists** events synchronously (so callers get accurate accepted /
rejected / duplicate counts), then hands the stored events to a `LogEventPipeline`:

| Mode | When | Behaviour |
|---|---|---|
| `KafkaLogEventPipeline` | `app.kafka.enabled=true` (docker profile) | Publishes to `logs.normalized` keyed by service id (per-service ordering); batch consumer runs detection; retries with exponential back-off, then `dead-letter`. If the broker is unavailable, falls back to local detection so incidents are still raised. |
| `InProcessLogEventPipeline` | default (local profile) | Bounded queue (10k) with a single detection thread; a full queue applies back-pressure (caller-runs). |

Topics are declared in code: `logs.raw`, `logs.normalized`, `incidents.created`, `dead-letter`.

## Deviation from the specification

The spec sketches separate `logs.raw → normalizer → logs.normalized` stages. V1 normalizes inside the ingestion
request so it can return per-event rejection reasons and quarantine synchronously. `logs.raw` is provisioned for a
future shipper path (Fluent Bit / OTLP) where no synchronous response is needed.

## Consequences

- Detection state (sliding windows) lives in memory per consumer. With more than one backend replica, partitioning
  by service id keeps each service's window on a single consumer.
- Kafka consumer lag is visible in the Grafana dashboard.

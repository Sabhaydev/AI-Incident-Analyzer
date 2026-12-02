# ADR-008: Embedded "local" profile that runs without Docker

- **Status:** Accepted
- **Date:** 2026-10-09

## Context

A reviewer or recruiter should be able to run the project in minutes, and contributors should not need five
containers to change a UI component.

## Decision

Two Spring profiles share all code:

| | `local` (default) | `docker` |
|---|---|---|
| Database | H2 (file, PostgreSQL mode) | PostgreSQL 16 + pgvector |
| Migrations | `db/migration/h2` | `db/migration/postgresql` |
| Vectors | in-memory cosine scan | pgvector `<=>` |
| Pipeline | in-process queue | Kafka |
| Rate limits / idempotency | in-memory | Redis |
| Logs | human-readable | JSON |

Flyway selects the migration folder by vendor (`classpath:db/migration/{vendor}`). The two schemas are kept in
sync by hand; the PostgreSQL schema is verified in CI by a Testcontainers test (`PostgresMigrationIT`).

## Consequences

- `java -jar` plus `uvicorn` plus `ng serve` is enough for a full demo.
- Production-like behaviour (Kafka ordering, Redis-shared limits, pgvector) is only exercised in the Docker stack
  and CI.

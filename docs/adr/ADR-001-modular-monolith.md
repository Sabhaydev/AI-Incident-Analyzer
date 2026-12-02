# ADR-001: Modular monolith for the core, not microservices

- **Status:** Accepted
- **Date:** 2026-10-09

## Context

The core domain (ingestion, detection, correlation, incidents, knowledge, audit) is small, shares one transactional
store, and changes together. Splitting it into services would add network hops, distributed transactions and
deployment overhead without independent scaling needs.

## Decision

Build the core as one Spring Boot application with package-per-module boundaries:
`auth`, `users`, `services`, `logs`, `detection`, `correlation`, `incidents`, `ai`, `knowledge`, `audit`, `metrics`
(plus `messaging`, `demo`, `common`). Modules talk through Spring beans and domain events
(`IncidentEvents.Created/StatusChanged/Updated`) rather than reaching into each other's repositories where avoidable.

Only two workloads are separated, because they have a real reason to be:

1. **AI service (Python)**: different language ecosystem, independent failure domain, and its own scaling and
   secret profile (ADR-004).
2. **Detection pipeline**: decoupled from the request path through `LogEventPipeline` (in-process queue or Kafka,
   ADR-003).

## Consequences

- One deployable to operate; simple local development (`java -jar`, embedded H2).
- Module boundaries must be kept by discipline; a later split (for example `detection` into a stream processor)
  only needs the `LogEventPipeline` contract.

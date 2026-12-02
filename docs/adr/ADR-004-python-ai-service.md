# ADR-004: Separate Python AI service

- **Status:** Accepted
- **Date:** 2026-10-09

## Context

LLM tooling (SDKs, evaluation, embeddings) is most mature in Python. Model calls are slow, can fail, and carry
provider API keys that the core should not hold.

## Decision

A FastAPI service owns everything model-facing:

- provider adapters (Claude via the official Anthropic SDK; offline heuristic provider) — ADR-006
- prompt templates, versioned in source (`PROMPT_VERSION`)
- a second redaction pass and prompt-injection detection
- JSON-schema structured output and validation/grounding of the result
- embeddings (`/v1/embed`)

The **Java core owns data and decides what the model may see.** It selects the evidence events, runs retrieval
against its own knowledge index, builds the dependency subgraph, and sends only that bounded, redacted context.
It then validates the response **again** (schema, grounding, approval rules) before storing it.

Contract: `docs/api/ai-service-contract.md`.

## Consequences

- The AI service has no database credentials and no network path to production systems.
- If the AI service or provider is down, the core produces a deterministic rule-based analysis marked `degraded`
  (spec §13), so incidents are never blocked on AI.
- Two validation layers. This is deliberate defence in depth, since model output is untrusted input.

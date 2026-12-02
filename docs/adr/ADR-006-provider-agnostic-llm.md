# ADR-006: Provider-agnostic LLM interface

- **Status:** Accepted
- **Date:** 2026-10-09

## Decision

The analysis pipeline depends only on `LLMProvider.analyze(request) -> ProviderResult` (`ai-service/app/providers`).

| Provider | Selection | Notes |
|---|---|---|
| `anthropic` | `LLM_PROVIDER=anthropic`, or `auto` with Anthropic credentials | Official `anthropic` SDK, model `claude-opus-5-5` by default (`ANTHROPIC_MODEL`), structured JSON output via `output_config.format`, `effort` configurable, server-side refusal fallback enabled. |
| `heuristic` | `LLM_PROVIDER=heuristic`, or `auto` without credentials | Deterministic causal reasoning plus runbook-step extraction. Flagged `degraded`. Also the automatic fallback when the primary provider fails or returns invalid output. |

Embeddings follow the same pattern (`EmbeddingProvider`); the default is the offline `hashing` embedder.

Adding a provider means implementing one class and one branch in `AnalysisPipeline._select_provider`. The domain
layer, Java core and UI are unaffected; the provider and model name are recorded with every analysis.

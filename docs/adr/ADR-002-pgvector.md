# ADR-002: PostgreSQL + pgvector instead of a separate vector database

- **Status:** Accepted
- **Date:** 2026-10-09

## Context

RAG needs similarity search over a few thousand runbook/postmortem chunks. A dedicated vector database (Pinecone,
Weaviate, Qdrant) would add another stateful system to deploy, secure, back up and keep consistent with document
metadata.

## Decision

Store chunks and embeddings in `knowledge_chunks` in PostgreSQL with the `vector` type (pgvector), queried with the
cosine distance operator `<=>`. Retrieval is **hybrid**: `0.7 × vector similarity + 0.3 × BM25-style keyword score`,
with at most two chunks per document for diversity. In the embedded `local` profile (H2), embeddings are stored as
text and scanned in memory behind the same `KnowledgeIndex` API.

The `embedding` column has no fixed dimension, and every chunk records `embedding_model`. That lets the
embedding provider change without a migration; queries only compare vectors from the same model.

## Consequences

- One database, transactional consistency between documents and chunks, and standard backups.
- At large scale (millions of chunks), add an HNSW index per model/dimension or move to a dedicated store behind
  `KnowledgeIndex`.
- Keyword retrieval keeps working (degraded) when the embedding provider is unavailable; a scheduled job
  back-fills missing embeddings.

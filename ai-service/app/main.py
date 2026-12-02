"""FastAPI entry point for the AI/RAG service."""

from __future__ import annotations

import logging
import time

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import PlainTextResponse
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Histogram, generate_latest
from starlette.concurrency import run_in_threadpool

from .analysis import AnalysisPipeline
from .config import settings
from .embeddings import build_embedder
from .redaction import redact
from .schemas import AnalyzeRequest, AnalyzeResponse, EmbedRequest, EmbedResponse

logging.basicConfig(level=logging.INFO, format='{"ts":"%(asctime)s","level":"%(levelname)s","logger":"%(name)s","msg":"%(message)s"}')
log = logging.getLogger("ai-service")

pipeline = AnalysisPipeline(settings)
embedder = build_embedder(settings.embedding_provider, settings.embedding_dimensions)

ANALYSES = Counter("ai_analyses_total", "Incident analyses", ["provider", "degraded"])
ANALYSIS_LATENCY = Histogram("ai_analysis_seconds", "Analysis latency", buckets=(0.1, 0.5, 1, 2, 5, 10, 20, 40, 60))
TOKENS = Counter("ai_tokens_total", "LLM tokens", ["direction"])
EMBEDDED = Counter("ai_embedded_texts_total", "Texts embedded")

app = FastAPI(
    title="AI Incident Analyzer - AI service",
    version="1.0.0",
    description="LLM orchestration, redaction, RAG prompt assembly and output validation for incident analysis.",
)


@app.middleware("http")
async def limit_body(request: Request, call_next):
    # Defensive request size limit (the Java core already bounds evidence and context).
    length = request.headers.get("content-length")
    if length and int(length) > 5_000_000:
        return PlainTextResponse("Request too large", status_code=413)
    return await call_next(request)


@app.get("/health")
def health() -> dict:
    return {
        "status": "UP",
        "provider": pipeline.primary.name,
        "model": pipeline.primary.model,
        "degradedMode": pipeline.primary.degraded,
        "embeddingModel": embedder.model,
        "embeddingDimensions": embedder.dimensions,
    }


@app.post("/v1/analyze", response_model=AnalyzeResponse)
async def analyze(request: AnalyzeRequest) -> AnalyzeResponse:
    started = time.perf_counter()
    try:
        response = await run_in_threadpool(pipeline.analyze, request)
    except Exception as e:  # the heuristic fallback itself failed: nothing sensible to return
        log.exception("Analysis failed for incident %s", request.incident.key)
        raise HTTPException(status_code=502, detail=f"Analysis failed: {e.__class__.__name__}") from e
    ANALYSIS_LATENCY.observe(time.perf_counter() - started)
    ANALYSES.labels(response.provider, str(response.degraded).lower()).inc()
    if response.inputTokens:
        TOKENS.labels("input").inc(response.inputTokens)
    if response.outputTokens:
        TOKENS.labels("output").inc(response.outputTokens)
    log.info("Analysed %s with %s/%s in %sms (degraded=%s)", request.incident.key, response.provider,
             response.model, response.latencyMs, response.degraded)
    return response


@app.post("/v1/embed", response_model=EmbedResponse)
def embed(request: EmbedRequest) -> EmbedResponse:
    texts = [redact(t)[:8000] for t in request.texts]
    EMBEDDED.inc(len(texts))
    return EmbedResponse(model=embedder.model, dimensions=embedder.dimensions, embeddings=embedder.embed(texts))


@app.get("/metrics")
def metrics() -> PlainTextResponse:
    return PlainTextResponse(generate_latest().decode(), media_type=CONTENT_TYPE_LATEST)

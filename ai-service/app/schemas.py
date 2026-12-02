"""Request/response contracts shared with the Java core (see docs/api/ai-service-contract.md)."""

from __future__ import annotations

from datetime import datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field

Severity = Literal["SEV1", "SEV2", "SEV3", "SEV4"]
Risk = Literal["LOW", "MEDIUM", "HIGH"]


class _Model(BaseModel):
    model_config = ConfigDict(extra="ignore", populate_by_name=True)


# ----------------------------------------------------------------------------- inputs


class EventIn(_Model):
    eventId: str
    timestamp: datetime
    service: str
    level: str
    message: str = Field(max_length=4000)
    exceptionType: str | None = None
    httpStatus: int | None = None
    endpoint: str | None = None
    traceId: str | None = None
    relation: str | None = None


class KnowledgeIn(_Model):
    sourceId: str
    documentId: str
    title: str
    content: str
    score: float = 0.0


class ServiceEdge(_Model):
    service: str
    dependsOn: list[str] = []


class IncidentIn(_Model):
    id: str
    key: str
    title: str
    severity: Severity
    status: str
    startedAt: datetime
    primaryService: str | None = None
    affectedServices: list[str] = []
    signals: dict[str, Any] = {}
    detectionHypothesis: str | None = None


class AnalyzeRequest(_Model):
    incident: IncidentIn
    events: list[EventIn] = Field(default_factory=list, max_length=500)
    knowledge: list[KnowledgeIn] = Field(default_factory=list, max_length=50)
    serviceGraph: list[ServiceEdge] = []


class EmbedRequest(_Model):
    texts: list[str] = Field(min_length=1, max_length=256)


# ----------------------------------------------------------------------------- model output


class Evidence(_Model):
    eventId: str
    reason: str


class Recommendation(_Model):
    action: str
    rationale: str = ""
    risk: Risk = "MEDIUM"
    requiresApproval: bool = True
    sourceIds: list[str] = []


class SourceRef(_Model):
    sourceId: str
    reason: str = ""


class AnalysisOutput(_Model):
    """The structured analysis the model must return (validated before it leaves this service)."""

    summary: str
    severity: Severity
    probableRootCause: str
    confidence: float = Field(ge=0.0, le=1.0)
    affectedServices: list[str] = []
    evidence: list[Evidence] = []
    alternativeHypotheses: list[str] = []
    recommendations: list[Recommendation] = []
    sources: list[SourceRef] = []


class AnalyzeResponse(_Model):
    analysis: AnalysisOutput
    provider: str
    model: str
    promptVersion: str
    latencyMs: int
    inputTokens: int | None = None
    outputTokens: int | None = None
    degraded: bool = False
    warnings: list[str] = []


class EmbedResponse(_Model):
    model: str
    dimensions: int
    embeddings: list[list[float]]

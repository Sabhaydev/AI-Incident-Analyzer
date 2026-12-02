package com.incidentanalyzer.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One AI (or rule-based fallback) analysis of an incident. Stores the validated model output together with
 * provenance — provider, model, prompt version, retrieval sources — for auditability.
 */
@Entity
@Table(name = "ai_analyses")
public class AiAnalysis {

    public enum Status { PENDING, COMPLETED, FAILED }

    @Id
    private UUID id;

    @Column(name = "incident_id", nullable = false)
    private UUID incidentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    private String summary;

    @Column(name = "probable_root_cause")
    private String probableRootCause;

    private String severity;

    private Double confidence;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "affected_services")
    private List<String> affectedServices;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<Map<String, Object>> evidence;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "alternative_hypotheses")
    private List<String> alternativeHypotheses;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<Map<String, Object>> recommendations;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<Map<String, Object>> sources;

    private String provider;
    private String model;

    @Column(name = "prompt_version")
    private String promptVersion;

    @Column(nullable = false)
    private boolean degraded;

    private String error;

    @Column(name = "latency_ms")
    private Long latencyMs;

    @Column(name = "input_tokens")
    private Integer inputTokens;

    @Column(name = "output_tokens")
    private Integer outputTokens;

    @Column(name = "requested_by")
    private String requestedBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected AiAnalysis() {}

    public AiAnalysis(UUID incidentId, String requestedBy) {
        this.id = UUID.randomUUID();
        this.incidentId = incidentId;
        this.status = Status.PENDING;
        this.requestedBy = requestedBy;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getIncidentId() { return incidentId; }
    public Status getStatus() { return status; }
    public String getSummary() { return summary; }
    public String getProbableRootCause() { return probableRootCause; }
    public String getSeverity() { return severity; }
    public Double getConfidence() { return confidence; }
    public List<String> getAffectedServices() { return affectedServices; }
    public List<Map<String, Object>> getEvidence() { return evidence; }
    public List<String> getAlternativeHypotheses() { return alternativeHypotheses; }
    public List<Map<String, Object>> getRecommendations() { return recommendations; }
    public List<Map<String, Object>> getSources() { return sources; }
    public String getProvider() { return provider; }
    public String getModel() { return model; }
    public String getPromptVersion() { return promptVersion; }
    public boolean isDegraded() { return degraded; }
    public String getError() { return error; }
    public Long getLatencyMs() { return latencyMs; }
    public Integer getInputTokens() { return inputTokens; }
    public Integer getOutputTokens() { return outputTokens; }
    public String getRequestedBy() { return requestedBy; }
    public Instant getCreatedAt() { return createdAt; }

    public void complete(AnalysisResult r, String provider, String model, String promptVersion, boolean degraded,
                         String error, long latencyMs, Integer inputTokens, Integer outputTokens) {
        this.status = Status.COMPLETED;
        this.summary = r.summary();
        this.probableRootCause = r.probableRootCause();
        this.severity = r.severity();
        this.confidence = r.confidence();
        this.affectedServices = r.affectedServices();
        this.evidence = r.evidence();
        this.alternativeHypotheses = r.alternativeHypotheses();
        this.recommendations = r.recommendations();
        this.sources = r.sources();
        this.provider = provider;
        this.model = model;
        this.promptVersion = promptVersion;
        this.degraded = degraded;
        this.error = error;
        this.latencyMs = latencyMs;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
    }

    public void fail(String error) {
        this.status = Status.FAILED;
        this.error = error;
    }

    public void setRecommendations(List<Map<String, Object>> recommendations) { this.recommendations = recommendations; }
}

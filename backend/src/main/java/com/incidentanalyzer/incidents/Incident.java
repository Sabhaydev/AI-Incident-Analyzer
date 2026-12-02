package com.incidentanalyzer.incidents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "incidents")
public class Incident {

    public enum Severity {
        SEV1, SEV2, SEV3, SEV4;

        public boolean isHigherThan(Severity other) {
            return ordinal() < other.ordinal();
        }
    }

    public enum Status {
        OPEN, ACKNOWLEDGED, INVESTIGATING, MITIGATED, RESOLVED, CLOSED;

        public boolean isActive() {
            return this != RESOLVED && this != CLOSED;
        }

        public Set<Status> allowedNext() {
            return switch (this) {
                case OPEN -> EnumSet.of(ACKNOWLEDGED, INVESTIGATING, MITIGATED, RESOLVED);
                case ACKNOWLEDGED -> EnumSet.of(INVESTIGATING, MITIGATED, RESOLVED);
                case INVESTIGATING -> EnumSet.of(MITIGATED, RESOLVED);
                case MITIGATED -> EnumSet.of(INVESTIGATING, RESOLVED);
                case RESOLVED -> EnumSet.of(CLOSED, INVESTIGATING);
                case CLOSED -> EnumSet.of(INVESTIGATING);
            };
        }
    }

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private Long number;

    @Column(nullable = false)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Severity severity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "primary_service_id")
    private UUID primaryServiceId;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "last_event_at", nullable = false)
    private Instant lastEventAt;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    @Column(name = "mitigated_at")
    private Instant mitigatedAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    private Double confidence;

    @Column(nullable = false)
    private double score;

    @Column(name = "root_cause")
    private String rootCause;

    @Column(name = "resolution_summary")
    private String resolutionSummary;

    @Column(name = "assignee_id")
    private UUID assigneeId;

    private String team;

    private String fingerprint;

    @Column(name = "detection_rule", nullable = false)
    private String detectionRule;

    /** Running detection signals (counts, ratios) used for scoring and shown in the UI. */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> signals;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "affected_services")
    private List<String> affectedServices;

    @Column(name = "event_count", nullable = false)
    private int eventCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Incident() {}

    public Incident(long number, String title, Severity severity, UUID primaryServiceId, Instant startedAt,
                    String detectionRule, String fingerprint) {
        this.id = UUID.randomUUID();
        this.number = number;
        this.title = title;
        this.severity = severity;
        this.status = Status.OPEN;
        this.primaryServiceId = primaryServiceId;
        this.startedAt = startedAt;
        this.lastEventAt = startedAt;
        this.detectionRule = detectionRule;
        this.fingerprint = fingerprint;
        this.signals = new LinkedHashMap<>();
        this.affectedServices = new ArrayList<>();
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public void transitionTo(Status next, Instant at) {
        this.status = next;
        switch (next) {
            case ACKNOWLEDGED -> { if (acknowledgedAt == null) acknowledgedAt = at; }
            case MITIGATED -> { if (mitigatedAt == null) mitigatedAt = at; if (acknowledgedAt == null) acknowledgedAt = at; }
            case RESOLVED -> { resolvedAt = at; if (acknowledgedAt == null) acknowledgedAt = at; }
            case CLOSED -> closedAt = at;
            case INVESTIGATING -> { if (acknowledgedAt == null) acknowledgedAt = at; resolvedAt = null; closedAt = null; }
            default -> { }
        }
        touch();
    }

    public void touch() { this.updatedAt = Instant.now(); }

    public String getKey() { return "INC-" + number; }

    public UUID getId() { return id; }
    public Long getNumber() { return number; }
    public String getTitle() { return title; }
    public Severity getSeverity() { return severity; }
    public Status getStatus() { return status; }
    public UUID getPrimaryServiceId() { return primaryServiceId; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getLastEventAt() { return lastEventAt; }
    public Instant getAcknowledgedAt() { return acknowledgedAt; }
    public Instant getMitigatedAt() { return mitigatedAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public Instant getClosedAt() { return closedAt; }
    public Double getConfidence() { return confidence; }
    public double getScore() { return score; }
    public String getRootCause() { return rootCause; }
    public String getResolutionSummary() { return resolutionSummary; }
    public UUID getAssigneeId() { return assigneeId; }
    public String getTeam() { return team; }
    public String getFingerprint() { return fingerprint; }
    public String getDetectionRule() { return detectionRule; }
    public Map<String, Object> getSignals() { return signals; }
    public List<String> getAffectedServices() { return affectedServices; }
    public int getEventCount() { return eventCount; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void setTitle(String title) { this.title = title; touch(); }
    public void setSeverity(Severity severity) { this.severity = severity; touch(); }
    public void setConfidence(Double confidence) { this.confidence = confidence; }
    public void setScore(double score) { this.score = score; }
    public void setRootCause(String rootCause) { this.rootCause = rootCause; touch(); }
    public void setResolutionSummary(String resolutionSummary) { this.resolutionSummary = resolutionSummary; }
    public void setAssigneeId(UUID assigneeId) { this.assigneeId = assigneeId; touch(); }
    public void setTeam(String team) { this.team = team; }
    public void setSignals(Map<String, Object> signals) { this.signals = signals; }
    public void setAffectedServices(List<String> affectedServices) { this.affectedServices = affectedServices; }
    public void setEventCount(int eventCount) { this.eventCount = eventCount; }
    public void setLastEventAt(Instant lastEventAt) { this.lastEventAt = lastEventAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public void setPrimaryServiceId(UUID primaryServiceId) { this.primaryServiceId = primaryServiceId; }
}

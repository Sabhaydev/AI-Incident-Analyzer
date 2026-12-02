package com.incidentanalyzer.incidents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Human-readable activity history of an incident (lifecycle, assignment, analysis, notes). */
@Entity
@Table(name = "incident_timeline")
public class TimelineEntry {

    public enum Type {
        CREATED, STATUS_CHANGED, SEVERITY_CHANGED, ASSIGNED, COMMENT, EVENTS_CORRELATED,
        ANALYSIS_REQUESTED, ANALYSIS_COMPLETED, ANALYSIS_FAILED, RECOMMENDATION_APPROVED, RECOMMENDATION_REJECTED
    }

    @Id
    private UUID id;

    @Column(name = "incident_id", nullable = false)
    private UUID incidentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Type type;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_name")
    private String actorName;

    @Column(name = "from_value")
    private String fromValue;

    @Column(name = "to_value")
    private String toValue;

    private String message;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TimelineEntry() {}

    public TimelineEntry(UUID incidentId, Type type, UUID actorId, String actorName, String fromValue, String toValue, String message) {
        this.id = UUID.randomUUID();
        this.incidentId = incidentId;
        this.type = type;
        this.actorId = actorId;
        this.actorName = actorName;
        this.fromValue = fromValue;
        this.toValue = toValue;
        this.message = message;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getIncidentId() { return incidentId; }
    public Type getType() { return type; }
    public UUID getActorId() { return actorId; }
    public String getActorName() { return actorName; }
    public String getFromValue() { return fromValue; }
    public String getToValue() { return toValue; }
    public String getMessage() { return message; }
    public Instant getCreatedAt() { return createdAt; }
}

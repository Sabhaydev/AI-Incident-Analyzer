package com.incidentanalyzer.incidents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.UUID;

/** Evidence link between an incident and a source log event, with why it was linked. */
@Entity
@Table(name = "incident_events")
public class IncidentEvent implements Persistable<UUID> {

    public enum Relation {
        /** Event in the window that tripped the detection rule. */
        TRIGGER,
        /** Earliest failure in the most upstream affected service: the most likely origin. */
        ROOT_CAUSE_CANDIDATE,
        /** Shares a trace/request id with incident evidence. */
        SAME_TRACE,
        /** Same error fingerprint as incident evidence. */
        SAME_FINGERPRINT,
        /** Failure in a dependency / dependent service within the correlation window. */
        DEPENDENCY,
        /** Arrived later in the same service while the incident was active. */
        CONTINUATION
    }

    @Id
    private UUID id;

    @Column(name = "incident_id", nullable = false)
    private UUID incidentId;

    @Column(name = "log_event_id", nullable = false)
    private UUID logEventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "relation_type", nullable = false)
    private Relation relationType;

    @Column(nullable = false)
    private double score;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IncidentEvent() {}

    public IncidentEvent(UUID incidentId, UUID logEventId, Relation relationType, double score) {
        this.id = UUID.randomUUID();
        this.incidentId = incidentId;
        this.logEventId = logEventId;
        this.relationType = relationType;
        this.score = score;
        this.createdAt = Instant.now();
    }

    @Override
    public boolean isNew() { return true; }

    @Override
    public UUID getId() { return id; }
    public UUID getIncidentId() { return incidentId; }
    public UUID getLogEventId() { return logEventId; }
    public Relation getRelationType() { return relationType; }
    public double getScore() { return score; }
    public void setRelationType(Relation relationType) { this.relationType = relationType; }
    public void setScore(double score) { this.score = score; }
}

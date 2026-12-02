package com.incidentanalyzer.logs;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A rejected event kept for inspection instead of being silently dropped. */
@Entity
@Table(name = "quarantined_events")
public class QuarantinedEvent {

    @Id
    private UUID id;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(nullable = false)
    private String source;

    @Column(nullable = false)
    private String reason;

    @Column(name = "raw_payload")
    private String rawPayload;

    protected QuarantinedEvent() {}

    public QuarantinedEvent(String source, String reason, String rawPayload) {
        this.id = UUID.randomUUID();
        this.receivedAt = Instant.now();
        this.source = source;
        this.reason = reason.length() > 500 ? reason.substring(0, 500) : reason;
        this.rawPayload = rawPayload;
    }

    public UUID getId() { return id; }
    public Instant getReceivedAt() { return receivedAt; }
    public String getSource() { return source; }
    public String getReason() { return reason; }
    public String getRawPayload() { return rawPayload; }
}

package com.incidentanalyzer.logs;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Canonical, normalized and redacted log event. */
@Entity
@Table(name = "log_events")
public class LogEvent implements Persistable<UUID> {

    public enum Level {
        TRACE, DEBUG, INFO, WARN, ERROR, FATAL;

        public boolean isErrorOrWorse() {
            return this == ERROR || this == FATAL;
        }
    }

    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false, unique = true)
    private String eventId;

    @Column(name = "ts", nullable = false)
    private Instant timestamp;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "service_id", nullable = false)
    private UUID serviceId;

    @Column(nullable = false)
    private String environment;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Level level;

    @Column(nullable = false)
    private String message;

    @Column(name = "exception_type")
    private String exceptionType;

    @Column(name = "stack_trace")
    private String stackTrace;

    @Column(nullable = false)
    private String fingerprint;

    @Column(name = "trace_id")
    private String traceId;

    @Column(name = "request_id")
    private String requestId;

    private String host;
    private String container;

    @Column(name = "http_status")
    private Integer httpStatus;

    private String endpoint;

    @Column(name = "latency_ms")
    private Integer latencyMs;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> metadata;

    protected LogEvent() {}

    public LogEvent(NormalizedLog n, UUID serviceId, String fingerprint) {
        this.id = UUID.randomUUID();
        this.eventId = n.eventId();
        this.timestamp = n.timestamp();
        this.receivedAt = Instant.now();
        this.serviceId = serviceId;
        this.environment = n.environment();
        this.level = n.level();
        this.message = n.message();
        this.exceptionType = n.exceptionType();
        this.stackTrace = n.stackTrace();
        this.fingerprint = fingerprint;
        this.traceId = n.traceId();
        this.requestId = n.requestId();
        this.host = n.host();
        this.container = n.container();
        this.httpStatus = n.httpStatus();
        this.endpoint = n.endpoint();
        this.latencyMs = n.latencyMs();
        this.metadata = n.metadata();
    }

    @Override
    public boolean isNew() {
        return true; // events are immutable and always inserted; avoids a SELECT before each INSERT
    }

    @Override
    public UUID getId() { return id; }
    public String getEventId() { return eventId; }
    public Instant getTimestamp() { return timestamp; }
    public Instant getReceivedAt() { return receivedAt; }
    public UUID getServiceId() { return serviceId; }
    public String getEnvironment() { return environment; }
    public Level getLevel() { return level; }
    public String getMessage() { return message; }
    public String getExceptionType() { return exceptionType; }
    public String getStackTrace() { return stackTrace; }
    public String getFingerprint() { return fingerprint; }
    public String getTraceId() { return traceId; }
    public String getRequestId() { return requestId; }
    public String getHost() { return host; }
    public String getContainer() { return container; }
    public Integer getHttpStatus() { return httpStatus; }
    public String getEndpoint() { return endpoint; }
    public Integer getLatencyMs() { return latencyMs; }
    public Map<String, Object> getMetadata() { return metadata; }
}

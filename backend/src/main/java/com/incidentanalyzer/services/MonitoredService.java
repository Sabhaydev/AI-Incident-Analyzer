package com.incidentanalyzer.services;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** A service that emits logs. Registered explicitly or discovered automatically on first ingestion. */
@Entity
@Table(name = "monitored_services")
public class MonitoredService {

    public enum Criticality {
        LOW(1), MEDIUM(2), HIGH(3), CRITICAL(4);

        public final int weight;

        Criticality(int weight) { this.weight = weight; }
    }

    @Id
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String environment;

    @Column(name = "owner_team")
    private String ownerTeam;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Criticality criticality;

    private String description;

    /** Per-service overrides of detection thresholds, e.g. {"errorBurstThreshold": 25}. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "detection_config")
    private Map<String, Object> detectionConfig;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> metadata;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    protected MonitoredService() {}

    public MonitoredService(String name, String environment, Criticality criticality) {
        this.id = UUID.randomUUID();
        this.name = name;
        this.environment = environment;
        this.criticality = criticality;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getEnvironment() { return environment; }
    public String getOwnerTeam() { return ownerTeam; }
    public Criticality getCriticality() { return criticality; }
    public String getDescription() { return description; }
    public Map<String, Object> getDetectionConfig() { return detectionConfig; }
    public Map<String, Object> getMetadata() { return metadata; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getLastSeenAt() { return lastSeenAt; }

    public void setOwnerTeam(String ownerTeam) { this.ownerTeam = ownerTeam; }
    public void setCriticality(Criticality criticality) { this.criticality = criticality; }
    public void setDescription(String description) { this.description = description; }
    public void setDetectionConfig(Map<String, Object> detectionConfig) { this.detectionConfig = detectionConfig; }
    public void setMetadata(Map<String, Object> metadata) { this.metadata = metadata; }
    public void setLastSeenAt(Instant lastSeenAt) { this.lastSeenAt = lastSeenAt; }
}

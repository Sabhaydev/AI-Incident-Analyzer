package com.incidentanalyzer.services;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Directed edge: {@code serviceId} calls / depends on {@code dependsOnId} (the upstream). */
@Entity
@Table(name = "service_dependencies")
public class ServiceDependency {

    @Id
    private UUID id;

    @Column(name = "service_id", nullable = false)
    private UUID serviceId;

    @Column(name = "depends_on_id", nullable = false)
    private UUID dependsOnId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ServiceDependency() {}

    public ServiceDependency(UUID serviceId, UUID dependsOnId) {
        this.id = UUID.randomUUID();
        this.serviceId = serviceId;
        this.dependsOnId = dependsOnId;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getServiceId() { return serviceId; }
    public UUID getDependsOnId() { return dependsOnId; }
}

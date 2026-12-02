package com.incidentanalyzer.services;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ServiceDependencyRepository extends JpaRepository<ServiceDependency, UUID> {

    boolean existsByServiceIdAndDependsOnId(UUID serviceId, UUID dependsOnId);

    Optional<ServiceDependency> findByServiceIdAndDependsOnId(UUID serviceId, UUID dependsOnId);
}

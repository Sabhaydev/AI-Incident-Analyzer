package com.incidentanalyzer.services;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MonitoredServiceRepository extends JpaRepository<MonitoredService, UUID> {

    Optional<MonitoredService> findByNameAndEnvironment(String name, String environment);

    List<MonitoredService> findAllByOrderByNameAsc();
}

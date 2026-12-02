package com.incidentanalyzer.incidents;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TimelineRepository extends JpaRepository<TimelineEntry, UUID> {

    List<TimelineEntry> findByIncidentIdOrderByCreatedAtAsc(UUID incidentId);
}

package com.incidentanalyzer.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AiAnalysisRepository extends JpaRepository<AiAnalysis, UUID> {

    List<AiAnalysis> findByIncidentIdOrderByCreatedAtDesc(UUID incidentId);

    Optional<AiAnalysis> findFirstByIncidentIdOrderByCreatedAtDesc(UUID incidentId);

    boolean existsByIncidentIdAndStatus(UUID incidentId, AiAnalysis.Status status);

    List<AiAnalysis> findByStatusAndCreatedAtBefore(AiAnalysis.Status status, Instant before);

    List<AiAnalysis> findByCreatedAtAfter(Instant after);
}

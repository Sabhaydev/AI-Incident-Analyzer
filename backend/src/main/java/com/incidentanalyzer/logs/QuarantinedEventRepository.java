package com.incidentanalyzer.logs;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.UUID;

public interface QuarantinedEventRepository extends JpaRepository<QuarantinedEvent, UUID> {

    Page<QuarantinedEvent> findAllByOrderByReceivedAtDesc(Pageable pageable);

    long countByReceivedAtAfter(Instant from);
}

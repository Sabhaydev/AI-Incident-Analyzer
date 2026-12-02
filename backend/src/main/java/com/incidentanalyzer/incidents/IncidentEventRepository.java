package com.incidentanalyzer.incidents;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface IncidentEventRepository extends JpaRepository<IncidentEvent, UUID> {

    List<IncidentEvent> findByIncidentId(UUID incidentId);

    @Query("select ie.logEventId from IncidentEvent ie where ie.incidentId = :incidentId and ie.logEventId in :ids")
    List<UUID> findLinked(@Param("incidentId") UUID incidentId, @Param("ids") Collection<UUID> ids);

    long countByIncidentId(UUID incidentId);
}

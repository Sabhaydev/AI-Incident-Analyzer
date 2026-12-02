package com.incidentanalyzer.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface AuditRepository extends JpaRepository<AuditEvent, UUID> {

    @Query("""
            select a from AuditEvent a
            where (:action is null or a.action = :action)
              and (:resourceType is null or a.resourceType = :resourceType)
              and (:resourceId is null or a.resourceId = :resourceId)
              and (:actor is null or lower(a.actorEmail) like lower(concat('%', :actor, '%')))
            order by a.timestamp desc
            """)
    Page<AuditEvent> search(@Param("action") String action, @Param("resourceType") String resourceType,
                            @Param("resourceId") String resourceId, @Param("actor") String actor, Pageable pageable);
}

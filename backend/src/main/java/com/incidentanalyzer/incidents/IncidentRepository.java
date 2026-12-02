package com.incidentanalyzer.incidents;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface IncidentRepository extends JpaRepository<Incident, UUID>, JpaSpecificationExecutor<Incident> {

    List<Incident> findByStatusIn(Collection<Incident.Status> statuses);

    @Query(value = "select nextval('incident_number_seq')", nativeQuery = true)
    long nextNumber();

    @Query("select i.status, count(i) from Incident i group by i.status")
    List<Object[]> countByStatus();

    @Query("select i.severity, count(i) from Incident i where i.status not in :closed group by i.severity")
    List<Object[]> activeCountBySeverity(@Param("closed") Collection<Incident.Status> closed);

    List<Incident> findByStartedAtAfter(Instant from);

    List<Incident> findByFingerprintAndIdNotOrderByStartedAtDesc(String fingerprint, UUID id);

    List<Incident> findByPrimaryServiceIdAndStatusIn(UUID serviceId, Collection<Incident.Status> statuses);
}

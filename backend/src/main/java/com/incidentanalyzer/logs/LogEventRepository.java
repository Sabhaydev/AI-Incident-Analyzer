package com.incidentanalyzer.logs;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface LogEventRepository extends JpaRepository<LogEvent, UUID>, JpaSpecificationExecutor<LogEvent> {

    @Query("select e.eventId from LogEvent e where e.eventId in :ids")
    List<String> findExistingEventIds(@Param("ids") Collection<String> ids);

    /** Per-service counts in a window: [serviceId, total, errors, http5xx, avgLatency]. */
    @Query("""
            select e.serviceId, count(e),
                   sum(case when e.level = com.incidentanalyzer.logs.LogEvent.Level.ERROR
                             or e.level = com.incidentanalyzer.logs.LogEvent.Level.FATAL then 1 else 0 end),
                   sum(case when e.httpStatus >= 500 then 1 else 0 end),
                   avg(e.latencyMs)
            from LogEvent e where e.timestamp >= :from and e.timestamp < :to
            group by e.serviceId
            """)
    List<Object[]> serviceStats(@Param("from") Instant from, @Param("to") Instant to);

    @Query("select e.latencyMs from LogEvent e where e.serviceId = :serviceId and e.timestamp >= :from and e.latencyMs is not null")
    List<Integer> latencies(@Param("serviceId") UUID serviceId, @Param("from") Instant from, Pageable pageable);

    @Query("select e.latencyMs from LogEvent e where e.timestamp >= :from and e.latencyMs is not null")
    List<Integer> allLatencies(@Param("from") Instant from, Pageable pageable);

    /** Timestamps + level for building volume/error time series. */
    @Query("select e.timestamp, e.level from LogEvent e where e.timestamp >= :from and e.timestamp < :to")
    List<Object[]> timeline(@Param("from") Instant from, @Param("to") Instant to);

    /** [fingerprint, count, lastSeen, serviceId] for the most frequent error fingerprints. */
    @Query("""
            select e.fingerprint, count(e), max(e.timestamp), e.serviceId
            from LogEvent e
            where e.timestamp >= :from and (e.level = com.incidentanalyzer.logs.LogEvent.Level.ERROR
                                            or e.level = com.incidentanalyzer.logs.LogEvent.Level.FATAL)
            group by e.fingerprint, e.serviceId order by count(e) desc
            """)
    List<Object[]> topErrorFingerprints(@Param("from") Instant from, Pageable pageable);

    LogEvent findFirstByFingerprintOrderByTimestampDesc(String fingerprint);

    long countByFingerprintAndTimestampBefore(String fingerprint, Instant before);

    List<LogEvent> findByTraceIdInAndTimestampBetweenOrderByTimestampAsc(Collection<String> traceIds, Instant from, Instant to);

    /**
     * Error-ish events (ERROR/FATAL/WARN or HTTP 5xx) for a set of services in a time range, oldest first,
     * excluding events that are already evidence of the given (other) incidents.
     */
    @Query("""
            select e from LogEvent e
            where e.serviceId in :serviceIds and e.timestamp >= :from and e.timestamp <= :to
              and (e.level in :levels or e.httpStatus >= 500)
              and e.id not in (select ie.logEventId from com.incidentanalyzer.incidents.IncidentEvent ie where ie.incidentId in :excludeIncidents)
            order by e.timestamp asc
            """)
    List<LogEvent> findProblemsForServices(@Param("serviceIds") Collection<UUID> serviceIds, @Param("from") Instant from,
                                           @Param("to") Instant to, @Param("levels") Collection<LogEvent.Level> levels,
                                           @Param("excludeIncidents") Collection<UUID> excludeIncidents, Pageable pageable);

    @Query("""
            select e from LogEvent e
            where e.traceId in :traceIds and e.timestamp >= :from and e.timestamp <= :to
              and (e.level in :levels or e.httpStatus >= 500)
            order by e.timestamp asc
            """)
    List<LogEvent> findProblemsForTraces(@Param("traceIds") Collection<String> traceIds, @Param("from") Instant from,
                                         @Param("to") Instant to, @Param("levels") Collection<LogEvent.Level> levels,
                                         Pageable pageable);

    @Query("select e.fingerprint, e.traceId from LogEvent e where e.id in (select ie.logEventId from com.incidentanalyzer.incidents.IncidentEvent ie where ie.incidentId = :incidentId)")
    List<Object[]> fingerprintsAndTracesForIncident(@Param("incidentId") UUID incidentId);

    @Query("select e from LogEvent e where e.id in (select ie.logEventId from com.incidentanalyzer.incidents.IncidentEvent ie where ie.incidentId = :incidentId) order by e.timestamp asc")
    List<LogEvent> findByIncident(@Param("incidentId") UUID incidentId, Pageable pageable);

    long countByTimestampAfter(Instant from);

    @Modifying
    @Query(value = "delete from log_events where ts < :cutoff and id not in (select log_event_id from incident_events)", nativeQuery = true)
    int deleteOlderThan(@Param("cutoff") Instant cutoff);
}

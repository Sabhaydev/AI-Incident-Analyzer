package com.incidentanalyzer.correlation;

import com.incidentanalyzer.detection.IncidentScorer;
import com.incidentanalyzer.incidents.Incident;
import com.incidentanalyzer.logs.LogEvent;
import com.incidentanalyzer.messaging.LogEventMessage;
import com.incidentanalyzer.services.MonitoredService;
import com.incidentanalyzer.services.ServiceRegistry;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RootCauseAndScoringTest {

    private final UUID gateway = UUID.randomUUID();
    private final UUID payments = UUID.randomUUID();
    private final UUID db = UUID.randomUUID();
    private final Instant t0 = Instant.parse("2026-10-01T12:00:00Z");

    /** gateway -> payments -> db */
    private final ServiceRegistry.Graph graph = new ServiceRegistry.Graph(
            Map.of(gateway, Set.of(payments), payments, Set.of(db)),
            Map.of(payments, Set.of(gateway), db, Set.of(payments)));

    private LogEventMessage event(UUID svc, String name, int secondsAfter, String msg, String exception, Integer status, String trace) {
        return new LogEventMessage(UUID.randomUUID(), t0.plusSeconds(secondsAfter), svc, name, "prod", LogEvent.Level.ERROR,
                msg, exception, name + "-fp", trace, null, status, null, null);
    }

    @Test
    void ranksTheUpstreamFirstFailingServiceAsOriginOverNoisierSymptoms() {
        List<LogEventMessage> events = new ArrayList<>();
        events.add(event(db, "payments-db", 0, "pool exhausted: unable to acquire connection", "PSQLException", null, null));
        for (int i = 0; i < 30; i++) {
            events.add(event(payments, "payment-service", 3 + i, "Connection is not available, request timed out", "SQLTransientConnectionException", 500, "t" + i));
            events.add(event(gateway, "api-gateway", 4 + i, "upstream returned 502", null, 502, "t" + i));
        }

        var origins = RootCauseRanker.rank(events, graph);

        assertThat(origins.getFirst().service()).isEqualTo("payments-db");
        assertThat(origins.getFirst().reasons()).anyMatch(r -> r.contains("upstream dependency"));
        assertThat(origins.getLast().service()).isEqualTo("api-gateway");
    }

    @Test
    void usesTraceOrderWhenNoDependencyGraphIsDeclared() {
        ServiceRegistry.Graph empty = new ServiceRegistry.Graph(Map.of(), Map.of());
        List<LogEventMessage> events = List.of(
                event(gateway, "api-gateway", 5, "upstream timeout", null, 504, "t1"),
                event(payments, "payment-service", 1, "Redis timed out", "RedisCommandTimeoutException", 500, "t1"),
                event(gateway, "api-gateway", 9, "upstream timeout", null, 504, "t2"),
                event(payments, "payment-service", 6, "Redis timed out", "RedisCommandTimeoutException", 500, "t2"));

        assertThat(RootCauseRanker.rank(events, empty).getFirst().service()).isEqualTo("payment-service");
    }

    @Test
    void scoringIsExplainableAndMapsToSeverity() {
        var big = IncidentScorer.assess(Map.of("errorCount", 180, "http5xxCount", 120, "peakErrorsPerMinute", 60,
                "baselineRatio", 12.0, "dependents", 4), 5, MonitoredService.Criticality.CRITICAL);
        assertThat(big.severity()).isEqualTo(Incident.Severity.SEV1);
        assertThat(big.factors()).extracting(IncidentScorer.Factor::name)
                .contains("Error volume", "User impact", "Baseline deviation", "Blast radius", "Service criticality");
        assertThat(big.score()).isLessThanOrEqualTo(100);

        var small = IncidentScorer.assess(Map.of("errorCount", 6), 1, MonitoredService.Criticality.LOW);
        assertThat(small.severity()).isEqualTo(Incident.Severity.SEV4);
        assertThat(small.confidence()).isLessThan(big.confidence());
    }
}

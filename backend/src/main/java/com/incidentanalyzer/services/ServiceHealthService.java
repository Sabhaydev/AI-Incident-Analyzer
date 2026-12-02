package com.incidentanalyzer.services;

import com.incidentanalyzer.incidents.Incident;
import com.incidentanalyzer.incidents.IncidentRepository;
import com.incidentanalyzer.logs.LogEventRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Computes per-service health from recent log statistics and active incidents. */
@Service
public class ServiceHealthService {

    public enum Health { HEALTHY, DEGRADED, CRITICAL, IDLE }

    public record ServiceStats(long total, long errors, long http5xx, Double avgLatencyMs, Long p95LatencyMs,
                               double errorRate, int activeIncidents, Health health) {}

    private final LogEventRepository logs;
    private final IncidentRepository incidents;
    private final ServiceRegistry registry;

    public ServiceHealthService(LogEventRepository logs, IncidentRepository incidents, ServiceRegistry registry) {
        this.logs = logs;
        this.incidents = incidents;
        this.registry = registry;
    }

    public Map<UUID, ServiceStats> stats(Duration window) {
        Instant to = Instant.now();
        Instant from = to.minus(window);
        Map<UUID, Object[]> rows = new HashMap<>();
        for (Object[] r : logs.serviceStats(from, to)) rows.put((UUID) r[0], r);

        // Count incidents that touch each service (primary or affected), by highest active severity.
        Map<UUID, List<Incident>> active = new HashMap<>();
        for (Incident i : incidents.findByStatusIn(EnumSet.of(Incident.Status.OPEN, Incident.Status.ACKNOWLEDGED,
                Incident.Status.INVESTIGATING, Incident.Status.MITIGATED))) {
            String env = registry.find(i.getPrimaryServiceId()).map(MonitoredService::getEnvironment).orElse("prod");
            for (String name : i.getAffectedServices()) {
                active.computeIfAbsent(registry.resolve(name, env).getId(), k -> new ArrayList<>()).add(i);
            }
        }

        Map<UUID, ServiceStats> out = new HashMap<>();
        for (MonitoredService s : registry.allCached()) {
            Object[] r = rows.get(s.getId());
            long total = r == null ? 0 : ((Number) r[1]).longValue();
            long errors = r == null || r[2] == null ? 0 : ((Number) r[2]).longValue();
            long http5xx = r == null || r[3] == null ? 0 : ((Number) r[3]).longValue();
            Double avgLatency = r == null || r[4] == null ? null : Math.round(((Number) r[4]).doubleValue() * 10) / 10.0;
            Long p95 = null;
            if (avgLatency != null) {
                List<Integer> l = new ArrayList<>(logs.latencies(s.getId(), from, PageRequest.of(0, 5000)));
                if (!l.isEmpty()) {
                    l.sort(Integer::compare);
                    p95 = (long) l.get((int) Math.ceil(l.size() * 0.95) - 1);
                }
            }
            double rate = total == 0 ? 0 : (double) errors / total;
            List<Incident> inc = active.getOrDefault(s.getId(), List.of());
            boolean severe = inc.stream().anyMatch(i -> i.getSeverity() == Incident.Severity.SEV1 || i.getSeverity() == Incident.Severity.SEV2);
            Health h;
            if (total == 0 && inc.isEmpty()) h = Health.IDLE;
            else if (rate >= 0.25 || (severe && rate >= 0.05)) h = Health.CRITICAL;
            else if (rate >= 0.05 || !inc.isEmpty()) h = Health.DEGRADED;
            else h = Health.HEALTHY;
            out.put(s.getId(), new ServiceStats(total, errors, http5xx, avgLatency, p95, Math.round(rate * 10000) / 10000.0, inc.size(), h));
        }
        return out;
    }
}

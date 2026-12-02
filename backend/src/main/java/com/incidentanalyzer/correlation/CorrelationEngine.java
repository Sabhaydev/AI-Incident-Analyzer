package com.incidentanalyzer.correlation;

import com.incidentanalyzer.common.AppProperties;
import com.incidentanalyzer.detection.Candidate;
import com.incidentanalyzer.detection.DetectionRule;
import com.incidentanalyzer.detection.IncidentScorer;
import com.incidentanalyzer.incidents.Incident;
import com.incidentanalyzer.incidents.IncidentEvent.Relation;
import com.incidentanalyzer.incidents.IncidentEvents;
import com.incidentanalyzer.incidents.IncidentRepository;
import com.incidentanalyzer.incidents.IncidentService;
import com.incidentanalyzer.logs.LogEvent;
import com.incidentanalyzer.logs.LogEventRepository;
import com.incidentanalyzer.messaging.LogEventMessage;
import com.incidentanalyzer.services.MonitoredService;
import com.incidentanalyzer.services.ServiceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Groups events into incidents. For each new error it decides whether it belongs to an active incident
 * (shared trace, same fingerprint, same or neighbouring service within the correlation window). For each
 * detection candidate it either merges into a related incident or opens a new one, pulling in evidence from
 * dependency neighbours and shared traces and ranking the most likely origin.
 */
@Component
public class CorrelationEngine {

    private static final Logger log = LoggerFactory.getLogger(CorrelationEngine.class);
    private static final Set<LogEvent.Level> ERROR_LEVELS = EnumSet.of(LogEvent.Level.ERROR, LogEvent.Level.FATAL);
    private static final Set<LogEvent.Level> TRACE_LEVELS = EnumSet.of(LogEvent.Level.WARN, LogEvent.Level.ERROR, LogEvent.Level.FATAL);
    private static final int MAX_TRACKED_TRACES = 5_000;
    private static final Duration WEAK_MATCH_GAP = Duration.ofMinutes(2);
    private static final Duration CHAIN_LOOKBACK = Duration.ofMinutes(2);
    private static final UUID NO_INCIDENT = new UUID(0, 0);

    public record Link(UUID incidentId, LogEventMessage event, Relation relation, double score) {}

    /** In-memory index of an active incident used for fast matching on the ingestion hot path. */
    static final class ActiveIncident {
        final UUID id;
        final Set<UUID> services = ConcurrentHashMap.newKeySet();
        final Set<String> fingerprints = ConcurrentHashMap.newKeySet();
        final Set<String> traceIds = ConcurrentHashMap.newKeySet();
        volatile Instant startedAt;
        volatile Instant lastEventAt;
        /** Suspected origin service (falls back to the primary service): the anchor for topology matching. */
        volatile UUID origin;

        ActiveIncident(UUID id, Instant startedAt, Instant lastEventAt, UUID origin) {
            this.id = id;
            this.startedAt = startedAt;
            this.lastEventAt = lastEventAt;
            this.origin = origin;
            if (origin != null) services.add(origin);
        }

        /**
         * Indexes an attached event. Events linked only by topology (DEPENDENCY) extend the incident in time and
         * services but do not contribute traces/fingerprints: hub services (gateways) carry traffic for many
         * unrelated failures, and indexing their traces would chain those failures into this incident.
         */
        void absorb(LogEventMessage e, Relation relation) {
            services.add(e.serviceId());
            if (relation != Relation.DEPENDENCY) {
                fingerprints.add(e.fingerprint());
                if (e.traceId() != null && traceIds.size() < MAX_TRACKED_TRACES) traceIds.add(e.traceId());
            }
            if (e.timestamp().isAfter(lastEventAt)) lastEventAt = e.timestamp();
            if (e.timestamp().isBefore(startedAt)) startedAt = e.timestamp();
        }
    }

    private final Map<UUID, ActiveIncident> active = new ConcurrentHashMap<>();
    private final Duration window;
    private final ServiceRegistry registry;
    private final LogEventRepository logs;
    private final IncidentRepository incidents;
    private final IncidentService incidentService;

    public CorrelationEngine(AppProperties props, ServiceRegistry registry, LogEventRepository logs,
                             IncidentRepository incidents, IncidentService incidentService) {
        this.window = props.detection().correlationWindow();
        this.registry = registry;
        this.logs = logs;
        this.incidents = incidents;
        this.incidentService = incidentService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void loadActiveIncidents() {
        for (Incident i : incidents.findByStatusIn(activeStatuses())) {
            ActiveIncident a = new ActiveIncident(i.getId(), i.getStartedAt(), i.getLastEventAt(), originOf(i));
            if (i.getPrimaryServiceId() != null) a.services.add(i.getPrimaryServiceId());
            for (Object[] row : logs.fingerprintsAndTracesForIncident(i.getId())) {
                if (row[0] != null) a.fingerprints.add((String) row[0]);
                if (row[1] != null && a.traceIds.size() < MAX_TRACKED_TRACES) a.traceIds.add((String) row[1]);
            }
            i.getAffectedServices().forEach(name -> registry.find(i.getPrimaryServiceId()).ifPresent(p ->
                    a.services.add(registry.resolve(name, p.getEnvironment()).getId())));
            active.put(i.getId(), a);
        }
        log.info("Correlation engine tracking {} active incidents", active.size());
    }

    @TransactionalEventListener
    public void onStatusChanged(IncidentEvents.StatusChanged e) {
        if (!e.to().isActive()) {
            active.remove(e.incidentId());
        } else if (!active.containsKey(e.incidentId())) {
            incidents.findById(e.incidentId()).ifPresent(i -> {
                active.put(i.getId(), new ActiveIncident(i.getId(), i.getStartedAt(), Instant.now(), originOf(i)));
            });
        }
    }

    // ------------------------------------------------------------------ matching

    public Optional<Link> match(LogEventMessage e) {
        Link best = null;
        ServiceRegistry.Graph graph = registry.graph();
        for (ActiveIncident a : active.values()) {
            if (e.timestamp().isBefore(a.startedAt.minus(window)) || e.timestamp().isAfter(a.lastEventAt.plus(window))) continue;
            Relation rel = null;
            double score = 0;
            if (e.traceId() != null && a.traceIds.contains(e.traceId())) { rel = Relation.SAME_TRACE; score = 0.9; }
            else if (a.fingerprints.contains(e.fingerprint())) { rel = Relation.SAME_FINGERPRINT; score = 0.8; }
            else if (!e.timestamp().isAfter(a.lastEventAt.plus(WEAK_MATCH_GAP))) {
                // Weaker, topology-only matches must be close to the incident's latest activity and causally related
                // to its origin; "any neighbour" matching chains unrelated failures together through hub services.
                Relation topo = topologyRelation(a, e.serviceId(), graph, RootCauseRanker.looksLikeDependencyFailure(e));
                if (topo != null) { rel = topo; score = topo == Relation.CONTINUATION ? 0.7 : 0.55; }
            }
            if (rel != null && (best == null || score > best.score()
                    || (score == best.score() && a.lastEventAt.isAfter(active.get(best.incidentId()).lastEventAt)))) {
                best = new Link(a.id, e, rel, score);
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * CONTINUATION when the service is the incident's origin; DEPENDENCY when it sits upstream of the origin
     * (a deeper cause) or downstream of it (a symptom). A downstream service only counts as a symptom when its
     * errors read like a dependency failure: its own bugs (a NullPointerException after a deploy) are a separate
     * incident even if it happens to depend on a degraded service.
     */
    private static Relation topologyRelation(ActiveIncident a, UUID serviceId, ServiceRegistry.Graph graph,
                                             boolean dependencyFailure) {
        if (a.origin == null) return a.services.contains(serviceId) ? Relation.CONTINUATION : null;
        if (a.origin.equals(serviceId)) return Relation.CONTINUATION;
        if (graph.isUpstreamOf(serviceId, a.origin)) return Relation.DEPENDENCY;
        if (dependencyFailure && graph.isUpstreamOf(a.origin, serviceId)) return Relation.DEPENDENCY;
        return null;
    }

    public void attach(UUID incidentId, List<Link> links) {
        ActiveIncident a = active.get(incidentId);
        if (a != null) links.forEach(l -> a.absorb(l.event(), l.relation()));
        try {
            incidentService.attachEvents(incidentId, links, null);
        } catch (RuntimeException ex) {
            log.warn("Failed to attach {} events to incident {}: {}", links.size(), incidentId, ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ candidates

    public void handleCandidate(Candidate c) {
        Optional<ActiveIncident> related = findRelated(c);
        if (related.isPresent()) {
            ActiveIncident a = related.get();
            List<Link> links = c.events().stream()
                    .map(e -> new Link(a.id, e, e.serviceId().equals(a.origin) ? Relation.CONTINUATION : Relation.DEPENDENCY, 0.6))
                    .toList();
            links.forEach(l -> a.absorb(l.event(), l.relation()));
            incidentService.attachEvents(a.id, links, c.rule().label + " on " + c.service() + ": " + c.explanation());
            return;
        }
        createIncident(c);
    }

    /** Picks the active incident a candidate most plausibly belongs to: shared traces first, then causal topology. */
    private Optional<ActiveIncident> findRelated(Candidate c) {
        ServiceRegistry.Graph graph = registry.graph();
        Set<String> traces = c.events().stream().map(LogEventMessage::traceId).filter(t -> t != null).collect(Collectors.toSet());
        ActiveIncident best = null;
        int bestScore = 0;
        for (ActiveIncident a : active.values()) {
            if (c.firstEventAt().isAfter(a.lastEventAt.plus(WEAK_MATCH_GAP))) continue;
            int score = 0;
            if (traces.stream().anyMatch(a.traceIds::contains)) score += 3;
            long dependencyLike = c.events().stream().filter(RootCauseRanker::looksLikeDependencyFailure).count();
            Relation topo = topologyRelation(a, c.serviceId(), graph, dependencyLike * 2 >= c.events().size());
            if (topo == Relation.CONTINUATION) score += 3;
            else if (topo == Relation.DEPENDENCY) score += 2;
            // The service is already part of this incident (e.g. the latency rule re-firing while it is still slow).
            if (a.services.contains(c.serviceId())) score += 2;
            if (score > bestScore || (score == bestScore && score > 0 && a.lastEventAt.isAfter(best.lastEventAt))) {
                best = a;
                bestScore = score;
            }
        }
        return Optional.ofNullable(best);
    }

    private UUID originOf(Incident i) {
        if (i.getSignals() != null && i.getSignals().get("suspectedOrigin") instanceof Map<?, ?> o && o.get("service") != null) {
            String env = registry.find(i.getPrimaryServiceId()).map(MonitoredService::getEnvironment).orElse("prod");
            return registry.resolve(String.valueOf(o.get("service")), env).getId();
        }
        return i.getPrimaryServiceId();
    }

    private void createIncident(Candidate c) {
        ServiceRegistry.Graph graph = registry.graph();
        Instant from = c.firstEventAt().minus(window);
        Instant to = c.triggeredAt().plusSeconds(5);

        Map<UUID, LogEventMessage> evidence = new LinkedHashMap<>();
        Map<UUID, Relation> relations = new HashMap<>();
        Set<String> triggerFingerprints = new HashSet<>();
        for (LogEventMessage e : c.events()) {
            evidence.put(e.id(), e);
            relations.put(e.id(), Relation.TRIGGER);
            triggerFingerprints.add(e.fingerprint());
        }

        // Errors along the candidate's causal chain (its dependencies and dependents) shortly before the trigger.
        // Events that already belong to another active incident are left there.
        Set<UUID> neighbourhood = graph.causalChain(c.serviceId(), 4);
        Instant chainFrom = c.firstEventAt().minus(CHAIN_LOOKBACK.compareTo(window) < 0 ? CHAIN_LOOKBACK : window);
        List<UUID> otherIncidents = active.isEmpty() ? List.of(NO_INCIDENT) : List.copyOf(active.keySet());
        List<LogEvent> chain = new ArrayList<>(logs.findProblemsForServices(neighbourhood, chainFrom, to, ERROR_LEVELS, otherIncidents, PageRequest.of(0, 400)));
        // Warnings from dependencies matter too: a slow or evicting dependency often only warns while its callers fail.
        // Dependencies already tracked by another active incident are left to that incident.
        Set<UUID> dependencies = new HashSet<>(neighbourhood);
        dependencies.removeIf(id -> !graph.isUpstreamOf(id, c.serviceId())
                || active.values().stream().anyMatch(a -> a.services.contains(id)));
        if (!dependencies.isEmpty()) {
            chain.addAll(logs.findProblemsForServices(dependencies, chainFrom, to, EnumSet.of(LogEvent.Level.WARN), otherIncidents, PageRequest.of(0, 200)));
        }
        for (LogEvent le : chain) {
            if (evidence.containsKey(le.getId())) continue;
            LogEventMessage m = LogEventMessage.from(le, registry.nameOf(le.getServiceId()));
            evidence.put(m.id(), m);
            relations.put(m.id(), triggerFingerprints.contains(m.fingerprint()) ? Relation.SAME_FINGERPRINT
                    : m.serviceId().equals(c.serviceId()) ? Relation.CONTINUATION : Relation.DEPENDENCY);
        }

        // Anything that shares a trace with the trigger events, regardless of declared dependencies.
        Set<String> traces = c.events().stream().map(LogEventMessage::traceId).filter(t -> t != null).limit(500)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!traces.isEmpty()) {
            for (LogEvent le : logs.findProblemsForTraces(traces, from, to.plusSeconds(60), TRACE_LEVELS, PageRequest.of(0, 400))) {
                if (evidence.containsKey(le.getId())) continue;
                LogEventMessage m = LogEventMessage.from(le, registry.nameOf(le.getServiceId()));
                evidence.put(m.id(), m);
                relations.put(m.id(), Relation.SAME_TRACE);
            }
        }

        List<LogEventMessage> all = new ArrayList<>(evidence.values());
        List<RootCauseRanker.Origin> origins = RootCauseRanker.rank(all, graph);
        RootCauseRanker.Origin origin = origins.isEmpty() ? null : origins.getFirst();

        // Earliest few events of the most likely origin are flagged as root-cause candidates.
        if (origin != null) {
            all.stream().filter(e -> e.serviceId().equals(origin.serviceId()))
                    .sorted(Comparator.comparing(LogEventMessage::timestamp)).limit(3)
                    .forEach(e -> relations.put(e.id(), Relation.ROOT_CAUSE_CANDIDATE));
        }

        Map<String, Object> signals = buildSignals(c, all, origin, graph);
        List<String> affected = all.stream().map(LogEventMessage::service).distinct().sorted().toList();
        MonitoredService.Criticality criticality = maxCriticality(all);
        IncidentScorer.Assessment assessment = IncidentScorer.assess(signals, affected.size(), criticality);
        signals.put("scoreFactors", assessment.factorsAsMaps());

        String topFingerprint = c.events().stream()
                .collect(Collectors.groupingBy(LogEventMessage::fingerprint, Collectors.counting()))
                .entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        long recurrence = topFingerprint == null ? 0 : logs.countByFingerprintAndTimestampBefore(topFingerprint, from);
        if (recurrence > 0) {
            signals.put("recurrence", recurrence);
            assessment = IncidentScorer.assess(signals, affected.size(), criticality);
            signals.put("scoreFactors", assessment.factorsAsMaps());
        }

        Instant startedAt = all.stream().map(LogEventMessage::timestamp).min(Instant::compareTo).orElse(c.triggeredAt());
        Instant lastAt = all.stream().map(LogEventMessage::timestamp).max(Instant::compareTo).orElse(c.triggeredAt());

        List<Link> links = all.stream()
                .map(e -> new Link(null, e, relations.get(e.id()), relationScore(relations.get(e.id()))))
                .toList();

        IncidentService.NewIncident spec = new IncidentService.NewIncident(
                title(c, origin), c.serviceId(), startedAt, lastAt, c.rule().name(), topFingerprint, assessment,
                signals, affected, hypothesis(origin, affected), links, c.explanation());
        Incident created = incidentService.create(spec);

        ActiveIncident a = new ActiveIncident(created.getId(), startedAt, lastAt, origin != null ? origin.serviceId() : c.serviceId());
        links.forEach(l -> a.absorb(l.event(), l.relation()));
        active.put(created.getId(), a);
    }

    private Map<String, Object> buildSignals(Candidate c, List<LogEventMessage> all, RootCauseRanker.Origin origin,
                                             ServiceRegistry.Graph graph) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("rule", c.rule().name());
        s.put("ruleLabel", c.rule().label);
        s.put("explanation", c.explanation());
        s.put("errorCount", all.stream().filter(LogEventMessage::isError).count());
        s.put("fatalCount", all.stream().filter(e -> e.level() == LogEvent.Level.FATAL).count());
        s.put("http5xxCount", all.stream().filter(e -> e.httpStatus() != null && e.httpStatus() >= 500).count());
        Map<String, Long> minuteBuckets = all.stream().filter(LogEventMessage::isError)
                .collect(Collectors.groupingBy(e -> String.valueOf(e.timestamp().getEpochSecond() / 60), java.util.TreeMap::new, Collectors.counting()));
        s.put("minuteBuckets", minuteBuckets);
        s.put("peakErrorsPerMinute", minuteBuckets.values().stream().mapToLong(Long::longValue).max().orElse(0));
        if (c.measurements().get("baselineRatio") instanceof Number r && c.measurements().get("baselineErrorsPerMinute") instanceof Number b
                && b.doubleValue() > 0) {
            s.put("baselineRatio", r);
        }
        if (c.rule() == DetectionRule.LATENCY_P95) s.put("latencyP95Ms", c.measurements().get("latencyP95Ms"));
        s.put("measurements", c.measurements());
        if (origin != null) {
            s.put("dependents", graph.dependentCount(origin.serviceId()));
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("service", origin.service());
            o.put("score", origin.score());
            o.put("reasons", origin.reasons());
            o.put("firstEventId", origin.firstEvent().id());
            s.put("suspectedOrigin", o);
        }
        return s;
    }

    private MonitoredService.Criticality maxCriticality(List<LogEventMessage> all) {
        return all.stream().map(LogEventMessage::serviceId).distinct()
                .map(registry::find).flatMap(Optional::stream)
                .map(MonitoredService::getCriticality)
                .max(Comparator.comparingInt(cr -> cr.weight))
                .orElse(MonitoredService.Criticality.MEDIUM);
    }

    private static String title(Candidate c, RootCauseRanker.Origin origin) {
        String base = c.service() + ": " + c.rule().label;
        String exception = c.events().stream().map(LogEventMessage::exceptionType).filter(x -> x != null)
                .collect(Collectors.groupingBy(x -> x, Collectors.counting())).entrySet().stream()
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        if (exception != null) base += " (" + simpleName(exception) + ")";
        if (origin != null && !origin.serviceId().equals(c.serviceId())) base += " — suspected origin " + origin.service();
        return base.length() > 290 ? base.substring(0, 290) : base;
    }

    private static String hypothesis(RootCauseRanker.Origin origin, List<String> affected) {
        if (origin == null) return null;
        LogEventMessage f = origin.firstEvent();
        String what = f.exceptionType() != null ? simpleName(f.exceptionType()) + ": " + f.message() : f.message();
        if (what.length() > 240) what = what.substring(0, 240) + "…";
        return "Likely originates in " + origin.service() + " — first failure at " + f.timestamp() + ": " + what
                + (origin.reasons().isEmpty() ? "" : " (" + String.join("; ", origin.reasons()) + ")")
                + (affected.size() > 1 ? ". " + (affected.size() - 1) + " other service(s) show related failures." : ".");
    }

    private static String simpleName(String exceptionType) {
        int dot = exceptionType.lastIndexOf('.');
        return dot >= 0 ? exceptionType.substring(dot + 1) : exceptionType;
    }

    private static double relationScore(Relation r) {
        return switch (r) {
            case ROOT_CAUSE_CANDIDATE -> 1.0;
            case TRIGGER -> 0.85;
            case SAME_TRACE -> 0.8;
            case SAME_FINGERPRINT -> 0.75;
            case DEPENDENCY -> 0.6;
            case CONTINUATION -> 0.5;
        };
    }

    private static Set<Incident.Status> activeStatuses() {
        return EnumSet.of(Incident.Status.OPEN, Incident.Status.ACKNOWLEDGED, Incident.Status.INVESTIGATING, Incident.Status.MITIGATED);
    }

    public int activeCount() {
        return active.size();
    }
}

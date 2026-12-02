package com.incidentanalyzer.ai;

import com.incidentanalyzer.ai.AiServiceClient.AnalyzeRequest;
import com.incidentanalyzer.ai.AiServiceClient.AnalyzeResponse;
import com.incidentanalyzer.ai.AiServiceClient.EventDto;
import com.incidentanalyzer.ai.AiServiceClient.KnowledgeDto;
import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.auth.CurrentUser;
import com.incidentanalyzer.common.AppProperties;
import com.incidentanalyzer.common.BadRequestException;
import com.incidentanalyzer.common.LiveEventHub;
import com.incidentanalyzer.common.NotFoundException;
import com.incidentanalyzer.common.RateLimiter;
import com.incidentanalyzer.incidents.Incident;
import com.incidentanalyzer.incidents.IncidentEvent;
import com.incidentanalyzer.incidents.IncidentEventRepository;
import com.incidentanalyzer.incidents.IncidentEvents;
import com.incidentanalyzer.incidents.IncidentRepository;
import com.incidentanalyzer.incidents.IncidentService;
import com.incidentanalyzer.incidents.TimelineEntry;
import com.incidentanalyzer.knowledge.KnowledgeIndex;
import com.incidentanalyzer.knowledge.KnowledgeService;
import com.incidentanalyzer.logs.Fingerprinter;
import com.incidentanalyzer.logs.LogEvent;
import com.incidentanalyzer.logs.LogEventRepository;
import com.incidentanalyzer.services.MonitoredService;
import com.incidentanalyzer.services.ServiceRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Orchestrates incident analysis: selects evidence, retrieves knowledge, calls the AI service, validates the
 * output, and falls back to deterministic analysis when the AI layer is unavailable. Runs asynchronously so
 * ingestion and the UI never block on the model (spec §13).
 */
@Service
public class AnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);
    private static final List<IncidentEvent.Relation> PRIORITY = List.of(
            IncidentEvent.Relation.ROOT_CAUSE_CANDIDATE, IncidentEvent.Relation.TRIGGER, IncidentEvent.Relation.SAME_TRACE,
            IncidentEvent.Relation.SAME_FINGERPRINT, IncidentEvent.Relation.DEPENDENCY, IncidentEvent.Relation.CONTINUATION);

    private static final java.util.regex.Pattern ACTION_SECTION =
            java.util.regex.Pattern.compile("diagnos|mitigat|first action|approach|action items", java.util.regex.Pattern.CASE_INSENSITIVE);

    private final AiAnalysisRepository analyses;
    private final IncidentRepository incidents;
    private final IncidentEventRepository incidentEvents;
    private final IncidentService incidentService;
    private final LogEventRepository logs;
    private final KnowledgeService knowledge;
    private final ServiceRegistry registry;
    private final AiServiceClient ai;
    private final AuditService audit;
    private final LiveEventHub live;
    private final RateLimiter rateLimiter;
    private final AppProperties props;
    private final TransactionTemplate tx;
    private final java.util.concurrent.ScheduledExecutorService executor =
            Executors.newScheduledThreadPool(4, r -> new Thread(r, "ai-analysis"));
    private final MeterRegistry meters;

    public AnalysisService(AiAnalysisRepository analyses, IncidentRepository incidents, IncidentEventRepository incidentEvents,
                           IncidentService incidentService, LogEventRepository logs, KnowledgeService knowledge,
                           ServiceRegistry registry, AiServiceClient ai, AuditService audit, LiveEventHub live,
                           RateLimiter rateLimiter, AppProperties props, PlatformTransactionManager txManager, MeterRegistry meters) {
        this.analyses = analyses;
        this.incidents = incidents;
        this.incidentEvents = incidentEvents;
        this.incidentService = incidentService;
        this.logs = logs;
        this.knowledge = knowledge;
        this.registry = registry;
        this.ai = ai;
        this.audit = audit;
        this.live = live;
        this.rateLimiter = rateLimiter;
        this.props = props;
        this.meters = meters;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ requests

    @TransactionalEventListener
    public void onIncidentCreated(IncidentEvents.Created e) {
        if (props.ai().autoAnalyze()) {
            try {
                request(e.incidentId(), "system", props.ai().autoAnalyzeDelay());
            } catch (RuntimeException ex) {
                log.warn("Auto-analysis could not be scheduled for {}: {}", e.key(), ex.getMessage());
            }
        }
    }

    public AiAnalysis requestByUser(UUID incidentId) {
        rateLimiter.check("ai", String.valueOf(CurrentUser.email()), props.rateLimit().aiPerMinute());
        return request(incidentId, CurrentUser.email(), Duration.ZERO);
    }

    private record Submission(AiAnalysis analysis, boolean isNew) {}

    /**
     * Schedules an analysis. Automatic analyses wait a short delay so correlation can gather the cascade
     * (dependent-service failures arrive seconds after the trigger) before the model sees the evidence.
     */
    public AiAnalysis request(UUID incidentId, String requestedBy, Duration delay) {
        Submission scheduled = tx.execute(s -> {
            Incident incident = incidents.findById(incidentId).orElseThrow(() -> new NotFoundException("Incident", incidentId));
            var inFlight = analyses.findFirstByIncidentIdOrderByCreatedAtDesc(incidentId)
                    .filter(a -> a.getStatus() == AiAnalysis.Status.PENDING
                            && a.getCreatedAt().isAfter(Instant.now().minus(Duration.ofMinutes(3))));
            if (inFlight.isPresent()) return new Submission(inFlight.get(), false);
            AiAnalysis a = analyses.save(new AiAnalysis(incidentId, requestedBy));
            incidentService.recordTimeline(incidentId, TimelineEntry.Type.ANALYSIS_REQUESTED,
                    "system".equals(requestedBy) ? "AI assistant" : null,
                    "system".equals(requestedBy) ? "Automatic analysis started." : "Analysis requested.");
            audit.record("AI_ANALYSIS_REQUESTED", "Incident", incidentId.toString(), Map.of("key", incident.getKey(), "analysisId", a.getId()));
            return new Submission(a, true);
        });
        AiAnalysis pending = scheduled.analysis();
        if (scheduled.isNew()) {
            executor.schedule(() -> execute(pending.getId()), Math.max(0, delay.toMillis()), java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        live.publish("analysis", Map.of("incidentId", incidentId, "analysisId", pending.getId(), "status", pending.getStatus()));
        return pending;
    }

    // ------------------------------------------------------------------ execution

    void execute(UUID analysisId) {
        long start = System.nanoTime();
        AiAnalysis analysis = analyses.findById(analysisId).orElse(null);
        if (analysis == null || analysis.getStatus() != AiAnalysis.Status.PENDING) return;
        Incident incident = incidents.findById(analysis.getIncidentId()).orElse(null);
        if (incident == null) return;

        List<EventDto> events = List.of();
        List<KnowledgeDto> chunks = List.of();
        AnalysisResult result;
        String provider, model, promptVersion, error = null;
        boolean degraded;
        Integer in = null, out = null;
        try {
            events = selectEvidence(incident);
            chunks = retrieveKnowledge(incident, events);
            AnalyzeResponse resp = ai.analyze(new AnalyzeRequest(toDto(incident), events, chunks, graphFor(incident)));
            if (resp == null || resp.analysis() == null) throw new IllegalStateException("AI service returned no analysis");
            Set<String> eventIds = events.stream().map(EventDto::eventId).collect(Collectors.toSet());
            Map<String, String> sources = chunks.stream().collect(Collectors.toMap(KnowledgeDto::sourceId, KnowledgeDto::title, (a, b) -> a));
            result = AnalysisValidator.validate(resp.analysis(), eventIds, sources,
                    incident.getAffectedServices().stream().map(String::toLowerCase).toList());
            provider = resp.provider();
            model = resp.model();
            promptVersion = resp.promptVersion();
            degraded = Boolean.TRUE.equals(resp.degraded());
            in = resp.inputTokens();
            out = resp.outputTokens();
            if (resp.warnings() != null && !resp.warnings().isEmpty()) error = String.join("; ", resp.warnings());
        } catch (RuntimeException e) {
            log.warn("AI analysis failed for {}, using rule-based fallback: {}", incident.getKey(), e.toString());
            Counter.builder("analyzer.ai.failures").tag("reason", e.getClass().getSimpleName()).register(meters).increment();
            if (events.isEmpty()) {
                try { events = selectEvidence(incident); } catch (RuntimeException ignored) { }
            }
            result = RuleBasedAnalyzer.analyze(incident, events, chunks);
            provider = "rule-based";
            model = "deterministic-v1";
            promptVersion = "n/a";
            degraded = true;
            error = describe(e);
        }

        long latency = (System.nanoTime() - start) / 1_000_000;
        AnalysisResult r = result;
        String fProvider = provider, fModel = model, fPrompt = promptVersion, fError = error;
        boolean fDegraded = degraded;
        Integer fIn = in, fOut = out;
        int sourceCount = chunks.size();
        tx.executeWithoutResult(s -> {
            AiAnalysis a = analyses.findById(analysisId).orElseThrow();
            a.complete(r, fProvider, fModel, fPrompt, fDegraded, fError, latency, fIn, fOut);
            incidentService.recordTimeline(incident.getId(), TimelineEntry.Type.ANALYSIS_COMPLETED, "AI assistant",
                    (fDegraded ? "Degraded analysis (" + fProvider + ")" : "Analysis completed by " + fModel)
                            + " — confidence " + Math.round(r.confidence() * 100) + "%, " + r.evidence().size() + " evidence links, "
                            + r.sources().size() + " knowledge sources.");
            audit.recordSystem("AI_ANALYSIS_COMPLETED", "Incident", incident.getId().toString(), Map.of(
                    "analysisId", analysisId, "provider", fProvider, "model", fModel, "promptVersion", fPrompt,
                    "degraded", fDegraded, "retrievedChunks", sourceCount, "latencyMs", latency));
        });
        meters.timer("analyzer.ai.analysis.total", "provider", provider).record(Duration.ofMillis(latency));
        live.publish("analysis", Map.of("incidentId", incident.getId(), "analysisId", analysisId, "status", "COMPLETED"));
    }

    private List<EventDto> selectEvidence(Incident incident) {
        Map<UUID, IncidentEvent.Relation> relations = new HashMap<>();
        incidentEvents.findByIncidentId(incident.getId()).forEach(ie -> relations.put(ie.getLogEventId(), ie.getRelationType()));
        List<LogEvent> all = logs.findByIncident(incident.getId(), PageRequest.of(0, 2000));
        Map<String, Integer> perFingerprint = new HashMap<>();
        return all.stream()
                .sorted(Comparator.comparingInt((LogEvent e) -> PRIORITY.indexOf(relations.getOrDefault(e.getId(), IncidentEvent.Relation.CONTINUATION)))
                        .thenComparing(LogEvent::getTimestamp))
                .filter(e -> perFingerprint.merge(e.getFingerprint(), 1, Integer::sum) <= 3)
                .limit(props.ai().maxEvidenceEvents())
                .sorted(Comparator.comparing(LogEvent::getTimestamp))
                .map(e -> new EventDto(e.getId().toString(), e.getTimestamp(), registry.nameOf(e.getServiceId()), e.getLevel().name(),
                        e.getMessage().length() > 600 ? e.getMessage().substring(0, 600) : e.getMessage(),
                        e.getExceptionType(), e.getHttpStatus(), e.getEndpoint(), e.getTraceId(),
                        relations.getOrDefault(e.getId(), IncidentEvent.Relation.CONTINUATION).name()))
                .toList();
    }

    private List<KnowledgeDto> retrieveKnowledge(Incident incident, List<EventDto> events) {
        Set<String> parts = new LinkedHashSet<>();
        parts.add(incident.getTitle());
        events.stream().map(EventDto::exceptionType).filter(x -> x != null).distinct().limit(5).forEach(parts::add);
        events.stream().map(e -> Fingerprinter.template(e.message())).distinct().limit(6).forEach(parts::add);
        parts.addAll(incident.getAffectedServices());
        try {
            List<KnowledgeIndex.Hit> hits = knowledge.search(String.join(" ", parts), props.ai().retrievalTopK());
            Map<String, KnowledgeDto> out = new LinkedHashMap<>();
            hits.forEach(h -> out.put(h.chunk().id().toString(), new KnowledgeDto(h.chunk().id().toString(),
                    h.chunk().documentId().toString(), h.chunk().title(), h.chunk().content(), h.score())));
            // Symptom sections match error text best, but the model needs the matching runbook's action sections too.
            hits.stream().map(h -> h.chunk().documentId()).distinct().limit(2).forEach(docId -> {
                double parentScore = hits.stream().filter(h -> h.chunk().documentId().equals(docId))
                        .mapToDouble(KnowledgeIndex.Hit::score).max().orElse(0);
                knowledge.chunksOf(docId).stream()
                        .filter(c -> ACTION_SECTION.matcher(c.content().lines().findFirst().orElse("")).find())
                        .limit(2)
                        .forEach(c -> out.putIfAbsent(c.id().toString(), new KnowledgeDto(c.id().toString(),
                                docId.toString(), c.title(), c.content(), Math.round(parentScore * 900) / 1000.0)));
            });
            return new ArrayList<>(out.values());
        } catch (RuntimeException e) {
            log.warn("Knowledge retrieval failed, continuing without RAG context: {}", e.getMessage());
            return List.of();
        }
    }

    private List<AiServiceClient.ServiceEdge> graphFor(Incident incident) {
        ServiceRegistry.Graph g = registry.graph();
        String env = registry.find(incident.getPrimaryServiceId()).map(MonitoredService::getEnvironment).orElse("prod");
        List<AiServiceClient.ServiceEdge> edges = new ArrayList<>();
        for (String name : incident.getAffectedServices()) {
            UUID id = registry.resolve(name, env).getId();
            edges.add(new AiServiceClient.ServiceEdge(name, g.dependenciesOf(id).stream().map(registry::nameOf).sorted().toList()));
        }
        return edges;
    }

    private AiServiceClient.IncidentDto toDto(Incident i) {
        Map<String, Object> signals = new LinkedHashMap<>(i.getSignals() == null ? Map.of() : i.getSignals());
        signals.remove("scoreFactors");
        signals.remove("minuteBuckets");
        return new AiServiceClient.IncidentDto(i.getId().toString(), i.getKey(), i.getTitle(), i.getSeverity().name(),
                i.getStatus().name(), i.getStartedAt(), registry.nameOf(i.getPrimaryServiceId()), i.getAffectedServices(),
                signals, i.getRootCause());
    }

    // ------------------------------------------------------------------ human approval

    public AiAnalysis decide(UUID incidentId, UUID analysisId, int index, boolean approve, String note) {
        return tx.execute(s -> {
            AiAnalysis a = analyses.findById(analysisId).filter(x -> x.getIncidentId().equals(incidentId))
                    .orElseThrow(() -> new NotFoundException("Analysis", analysisId));
            List<Map<String, Object>> recs = new ArrayList<>(a.getRecommendations() == null ? List.of() : a.getRecommendations());
            if (index < 0 || index >= recs.size()) throw new BadRequestException("No recommendation at index " + index);
            Map<String, Object> rec = new LinkedHashMap<>(recs.get(index));
            if (!Boolean.TRUE.equals(rec.get("requiresApproval"))) throw new BadRequestException("This recommendation does not require approval");
            Map<String, Object> approval = new LinkedHashMap<>();
            approval.put("status", approve ? "APPROVED" : "REJECTED");
            approval.put("by", CurrentUser.displayName());
            approval.put("byEmail", CurrentUser.email());
            approval.put("at", Instant.now().toString());
            if (note != null && !note.isBlank()) approval.put("note", note.trim().length() > 1000 ? note.trim().substring(0, 1000) : note.trim());
            rec.put("approval", approval);
            recs.set(index, rec);
            a.setRecommendations(recs);
            incidentService.recordTimeline(incidentId,
                    approve ? TimelineEntry.Type.RECOMMENDATION_APPROVED : TimelineEntry.Type.RECOMMENDATION_REJECTED, null,
                    (approve ? "Approved" : "Rejected") + " recommendation: " + rec.get("action")
                            + (approve ? " (approval recorded — execution remains a manual, human action)" : ""));
            audit.record(approve ? "AI_RECOMMENDATION_APPROVED" : "AI_RECOMMENDATION_REJECTED", "Incident", incidentId.toString(),
                    Map.of("analysisId", analysisId, "index", index, "action", String.valueOf(rec.get("action")), "risk", String.valueOf(rec.get("risk"))));
            live.publish("analysis", Map.of("incidentId", incidentId, "analysisId", analysisId, "status", "UPDATED"));
            return a;
        });
    }

    /** Marks analyses stuck in PENDING (e.g. after a restart) as failed so the UI can offer a retry. */
    @Scheduled(fixedDelay = 60_000)
    void expireStale() {
        tx.executeWithoutResult(s -> analyses.findByStatusAndCreatedAtBefore(AiAnalysis.Status.PENDING, Instant.now().minus(Duration.ofMinutes(5)))
                .forEach(a -> a.fail("Analysis timed out")));
    }

    private static String describe(RuntimeException e) {
        String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (msg.length() > 300) msg = msg.substring(0, 300);
        if (e instanceof org.springframework.web.client.ResourceAccessException) return "AI service unreachable: " + msg;
        if (e instanceof AnalysisValidator.InvalidAnalysisException) return "Model output failed validation: " + msg;
        return "AI analysis failed: " + msg;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}

package com.incidentanalyzer.incidents;

import com.incidentanalyzer.ai.AiAnalysis;
import com.incidentanalyzer.ai.AiAnalysisRepository;
import com.incidentanalyzer.ai.AnalysisService;
import com.incidentanalyzer.common.PageResponse;
import com.incidentanalyzer.logs.LogEvent;
import com.incidentanalyzer.logs.LogEventRepository;
import com.incidentanalyzer.services.ServiceRegistry;
import com.incidentanalyzer.users.User;
import com.incidentanalyzer.users.UserRepository;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/incidents")
public class IncidentController {

    public record Person(UUID id, String displayName) {}

    public record IncidentSummary(UUID id, String key, String title, Incident.Severity severity, Incident.Status status,
                                  String primaryService, List<String> affectedServices, Instant startedAt, Instant lastEventAt,
                                  Instant resolvedAt, int eventCount, double score, Double confidence, Person assignee,
                                  String detectionRule, String ruleLabel, long durationSeconds) {}

    public record AnalysisDto(UUID id, AiAnalysis.Status status, String summary, String probableRootCause, String severity,
                              Double confidence, List<String> affectedServices, List<Map<String, Object>> evidence,
                              List<String> alternativeHypotheses, List<Map<String, Object>> recommendations,
                              List<Map<String, Object>> sources, String provider, String model, String promptVersion,
                              boolean degraded, String error, Long latencyMs, Integer inputTokens, Integer outputTokens,
                              String requestedBy, Instant createdAt) {}

    public record IncidentDetail(IncidentSummary incident, String rootCause, String resolutionSummary, String team,
                                 Map<String, Object> signals, Instant acknowledgedAt, Instant mitigatedAt, Instant closedAt,
                                 Set<Incident.Status> allowedTransitions, Map<String, Long> relationCounts,
                                 AnalysisDto latestAnalysis, long commentCount, List<IncidentSummary> similarIncidents) {}

    public record TimelineEventDto(UUID id, Instant timestamp, String service, LogEvent.Level level, String message,
                                   String exceptionType, Integer httpStatus, String endpoint, String traceId,
                                   String fingerprint, IncidentEvent.Relation relation, double score) {}

    public record ActivityDto(UUID id, TimelineEntry.Type type, String actor, String from, String to, String message, Instant at) {}

    public record TimelineDto(List<TimelineEventDto> events, List<ActivityDto> activity) {}

    public record CommentDto(UUID id, Person author, String body, Instant createdAt) {}

    public record CommentRequest(@NotBlank @Size(max = 10_000) String body) {}

    public record DecisionRequest(boolean approve, @Size(max = 1000) String note) {}

    private final IncidentRepository incidents;
    private final IncidentService service;
    private final IncidentEventRepository incidentEvents;
    private final TimelineRepository timeline;
    private final CommentRepository comments;
    private final LogEventRepository logs;
    private final AiAnalysisRepository analyses;
    private final AnalysisService analysisService;
    private final ServiceRegistry registry;
    private final UserRepository users;

    public IncidentController(IncidentRepository incidents, IncidentService service, IncidentEventRepository incidentEvents,
                              TimelineRepository timeline, CommentRepository comments, LogEventRepository logs,
                              AiAnalysisRepository analyses, AnalysisService analysisService, ServiceRegistry registry,
                              UserRepository users) {
        this.incidents = incidents;
        this.service = service;
        this.incidentEvents = incidentEvents;
        this.timeline = timeline;
        this.comments = comments;
        this.logs = logs;
        this.analyses = analyses;
        this.analysisService = analysisService;
        this.registry = registry;
        this.users = users;
    }

    @GetMapping
    public PageResponse<IncidentSummary> list(@RequestParam(required = false) List<Incident.Status> status,
                                              @RequestParam(required = false) List<Incident.Severity> severity,
                                              @RequestParam(required = false) UUID serviceId,
                                              @RequestParam(required = false) Boolean active,
                                              @RequestParam(required = false) String q,
                                              @RequestParam(defaultValue = "startedAt") String sort,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "25") int size) {
        Specification<Incident> spec = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (status != null && !status.isEmpty()) p.add(root.get("status").in(status));
            if (severity != null && !severity.isEmpty()) p.add(root.get("severity").in(severity));
            if (serviceId != null) p.add(cb.equal(root.get("primaryServiceId"), serviceId));
            if (Boolean.TRUE.equals(active)) p.add(root.get("status").in(activeStatuses()));
            if (Boolean.FALSE.equals(active)) p.add(cb.not(root.get("status").in(activeStatuses())));
            if (q != null && !q.isBlank()) {
                String t = q.trim();
                if (t.toUpperCase(Locale.ROOT).matches("INC-\\d+")) {
                    p.add(cb.equal(root.get("number"), Long.parseLong(t.substring(4))));
                } else {
                    p.add(cb.like(cb.lower(root.get("title")), "%" + t.toLowerCase(Locale.ROOT).replace("%", "") + "%"));
                }
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
        Sort order = switch (sort) {
            case "severity" -> Sort.by("severity").ascending().and(Sort.by("startedAt").descending());
            case "lastEventAt" -> Sort.by("lastEventAt").descending();
            case "score" -> Sort.by("score").descending();
            default -> Sort.by("startedAt").descending();
        };
        var result = incidents.findAll(spec, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), order));
        Map<UUID, Person> people = people(result.getContent().stream().map(Incident::getAssigneeId).collect(Collectors.toSet()));
        return PageResponse.of(result, i -> summary(i, people));
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (Incident.Status s : Incident.Status.values()) byStatus.put(s.name(), 0L);
        incidents.countByStatus().forEach(r -> byStatus.put(((Incident.Status) r[0]).name(), ((Number) r[1]).longValue()));
        Map<String, Long> bySeverity = new LinkedHashMap<>();
        for (Incident.Severity s : Incident.Severity.values()) bySeverity.put(s.name(), 0L);
        incidents.activeCountBySeverity(EnumSet.of(Incident.Status.RESOLVED, Incident.Status.CLOSED))
                .forEach(r -> bySeverity.put(((Incident.Severity) r[0]).name(), ((Number) r[1]).longValue()));
        List<Incident> recent = incidents.findByStartedAtAfter(Instant.now().minus(Duration.ofDays(30)));
        out.put("byStatus", byStatus);
        out.put("activeBySeverity", bySeverity);
        out.put("active", byStatus.entrySet().stream().filter(e -> Incident.Status.valueOf(e.getKey()).isActive()).mapToLong(Map.Entry::getValue).sum());
        out.put("last30Days", recent.size());
        out.put("mttaSeconds", avgSeconds(recent, Incident::getAcknowledgedAt));
        out.put("mttrSeconds", avgSeconds(recent, Incident::getResolvedAt));
        return out;
    }

    @GetMapping("/{id}")
    public IncidentDetail get(@PathVariable UUID id) {
        Incident i = service.get(id);
        Map<UUID, Person> people = people(i.getAssigneeId() == null ? Set.of() : Set.of(i.getAssigneeId()));
        Map<String, Long> relationCounts = incidentEvents.findByIncidentId(id).stream()
                .collect(Collectors.groupingBy(ie -> ie.getRelationType().name(), LinkedHashMap::new, Collectors.counting()));
        AnalysisDto latest = analyses.findFirstByIncidentIdOrderByCreatedAtDesc(id).map(this::analysisDto).orElse(null);
        List<IncidentSummary> similar = i.getFingerprint() == null ? List.of()
                : incidents.findByFingerprintAndIdNotOrderByStartedAtDesc(i.getFingerprint(), id).stream().limit(5)
                .map(x -> summary(x, Map.of())).toList();
        return new IncidentDetail(summary(i, people), i.getRootCause(), i.getResolutionSummary(), i.getTeam(), i.getSignals(),
                i.getAcknowledgedAt(), i.getMitigatedAt(), i.getClosedAt(), i.getStatus().allowedNext(), relationCounts,
                latest, comments.countByIncidentId(id), similar);
    }

    @PatchMapping("/{id}/status")
    public IncidentDetail changeStatus(@PathVariable UUID id, @RequestBody IncidentService.StatusChange req) {
        service.changeStatus(id, req);
        return get(id);
    }

    @PatchMapping("/{id}")
    public IncidentDetail update(@PathVariable UUID id, @RequestBody IncidentService.Update req) {
        service.update(id, req);
        return get(id);
    }

    @GetMapping("/{id}/timeline")
    public TimelineDto timeline(@PathVariable UUID id, @RequestParam(defaultValue = "500") int limit) {
        service.get(id);
        Map<UUID, IncidentEvent> links = incidentEvents.findByIncidentId(id).stream()
                .collect(Collectors.toMap(IncidentEvent::getLogEventId, Function.identity(), (a, b) -> a));
        List<TimelineEventDto> events = logs.findByIncident(id, PageRequest.of(0, Math.min(Math.max(limit, 1), 2000))).stream()
                .map(e -> {
                    IncidentEvent link = links.get(e.getId());
                    return new TimelineEventDto(e.getId(), e.getTimestamp(), registry.nameOf(e.getServiceId()), e.getLevel(),
                            e.getMessage(), e.getExceptionType(), e.getHttpStatus(), e.getEndpoint(), e.getTraceId(),
                            e.getFingerprint(), link == null ? null : link.getRelationType(), link == null ? 0 : link.getScore());
                }).toList();
        List<ActivityDto> activity = timeline.findByIncidentIdOrderByCreatedAtAsc(id).stream()
                .map(t -> new ActivityDto(t.getId(), t.getType(), t.getActorName(), t.getFromValue(), t.getToValue(), t.getMessage(), t.getCreatedAt()))
                .toList();
        return new TimelineDto(events, activity);
    }

    @GetMapping("/{id}/comments")
    public List<CommentDto> comments(@PathVariable UUID id) {
        List<Comment> list = comments.findByIncidentIdOrderByCreatedAtAsc(id);
        Map<UUID, Person> people = people(list.stream().map(Comment::getUserId).collect(Collectors.toSet()));
        return list.stream().map(c -> new CommentDto(c.getId(), people.get(c.getUserId()), c.getBody(), c.getCreatedAt())).toList();
    }

    @PostMapping("/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    public CommentDto addComment(@PathVariable UUID id, @Valid @RequestBody CommentRequest req) {
        Comment c = service.addComment(id, req.body());
        return new CommentDto(c.getId(), people(Set.of(c.getUserId())).get(c.getUserId()), c.getBody(), c.getCreatedAt());
    }

    // ------------------------------------------------------------------ AI analysis

    @PostMapping("/{id}/analyze")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AnalysisDto analyze(@PathVariable UUID id) {
        return analysisDto(analysisService.requestByUser(id));
    }

    @GetMapping("/{id}/analyses")
    public List<AnalysisDto> analyses(@PathVariable UUID id) {
        return analyses.findByIncidentIdOrderByCreatedAtDesc(id).stream().map(this::analysisDto).toList();
    }

    @PostMapping("/{id}/analyses/{analysisId}/recommendations/{index}/decision")
    public AnalysisDto decide(@PathVariable UUID id, @PathVariable UUID analysisId, @PathVariable int index,
                              @Valid @RequestBody DecisionRequest req) {
        return analysisDto(analysisService.decide(id, analysisId, index, req.approve(), req.note()));
    }

    // ------------------------------------------------------------------ mapping

    IncidentSummary summary(Incident i, Map<UUID, Person> people) {
        Instant end = i.getResolvedAt() != null ? i.getResolvedAt() : Instant.now();
        Object label = i.getSignals() == null ? null : i.getSignals().get("ruleLabel");
        return new IncidentSummary(i.getId(), i.getKey(), i.getTitle(), i.getSeverity(), i.getStatus(),
                registry.nameOf(i.getPrimaryServiceId()), i.getAffectedServices(), i.getStartedAt(), i.getLastEventAt(),
                i.getResolvedAt(), i.getEventCount(), i.getScore(), i.getConfidence(),
                i.getAssigneeId() == null ? null : people.getOrDefault(i.getAssigneeId(), new Person(i.getAssigneeId(), "Unknown")),
                i.getDetectionRule(), label == null ? i.getDetectionRule() : label.toString(),
                Math.max(0, Duration.between(i.getStartedAt(), end).toSeconds()));
    }

    private AnalysisDto analysisDto(AiAnalysis a) {
        List<Map<String, Object>> evidence = a.getEvidence();
        if (evidence != null && !evidence.isEmpty()) {
            List<UUID> ids = evidence.stream().map(e -> safeUuid(String.valueOf(e.get("eventId")))).filter(x -> x != null).toList();
            Map<UUID, LogEvent> events = logs.findAllById(ids).stream().collect(Collectors.toMap(LogEvent::getId, Function.identity()));
            evidence = evidence.stream().map(e -> {
                Map<String, Object> m = new LinkedHashMap<>(e);
                LogEvent le = events.get(safeUuid(String.valueOf(e.get("eventId"))));
                if (le != null) {
                    m.put("service", registry.nameOf(le.getServiceId()));
                    m.put("timestamp", le.getTimestamp());
                    m.put("level", le.getLevel());
                    m.put("message", le.getMessage());
                    m.put("exceptionType", le.getExceptionType());
                }
                return m;
            }).toList();
        }
        return new AnalysisDto(a.getId(), a.getStatus(), a.getSummary(), a.getProbableRootCause(), a.getSeverity(), a.getConfidence(),
                a.getAffectedServices(), evidence, a.getAlternativeHypotheses(), a.getRecommendations(), a.getSources(),
                a.getProvider(), a.getModel(), a.getPromptVersion(), a.isDegraded(), a.getError(), a.getLatencyMs(),
                a.getInputTokens(), a.getOutputTokens(), a.getRequestedBy(), a.getCreatedAt());
    }

    private Map<UUID, Person> people(Set<UUID> ids) {
        Set<UUID> clean = ids.stream().filter(x -> x != null).collect(Collectors.toSet());
        if (clean.isEmpty()) return Map.of();
        Map<UUID, Person> out = new HashMap<>();
        for (User u : users.findAllById(clean)) out.put(u.getId(), new Person(u.getId(), u.getDisplayName()));
        return out;
    }

    private static Long avgSeconds(List<Incident> list, Function<Incident, Instant> end) {
        var values = list.stream().filter(i -> end.apply(i) != null)
                .mapToLong(i -> Duration.between(i.getStartedAt(), end.apply(i)).toSeconds()).filter(s -> s >= 0).toArray();
        if (values.length == 0) return null;
        long sum = 0;
        for (long v : values) sum += v;
        return sum / values.length;
    }

    private static UUID safeUuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Set<Incident.Status> activeStatuses() {
        return EnumSet.of(Incident.Status.OPEN, Incident.Status.ACKNOWLEDGED, Incident.Status.INVESTIGATING, Incident.Status.MITIGATED);
    }
}

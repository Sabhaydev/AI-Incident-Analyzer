package com.incidentanalyzer.incidents;

import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.auth.CurrentUser;
import com.incidentanalyzer.common.BadRequestException;
import com.incidentanalyzer.common.NotFoundException;
import com.incidentanalyzer.correlation.CorrelationEngine.Link;
import com.incidentanalyzer.detection.IncidentScorer;
import com.incidentanalyzer.logs.LogEvent;
import com.incidentanalyzer.messaging.LogEventMessage;
import com.incidentanalyzer.services.MonitoredService;
import com.incidentanalyzer.services.ServiceRegistry;
import com.incidentanalyzer.users.User;
import com.incidentanalyzer.users.UserRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/** Incident persistence and lifecycle: creation from detection, evidence linking, status, assignment, notes. */
@Service
public class IncidentService {

    public record NewIncident(String title, UUID primaryServiceId, Instant startedAt, Instant lastEventAt, String rule,
                              String fingerprint, IncidentScorer.Assessment assessment, Map<String, Object> signals,
                              List<String> affectedServices, String rootCauseHypothesis, List<Link> evidence,
                              String explanation) {}

    public record StatusChange(Incident.Status status, String note, String resolutionSummary, String rootCause) {}

    public record Update(String title, Incident.Severity severity, UUID assigneeId, Boolean unassign) {}

    private final IncidentRepository incidents;
    private final IncidentEventRepository incidentEvents;
    private final TimelineRepository timeline;
    private final CommentRepository comments;
    private final UserRepository users;
    private final ServiceRegistry registry;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Counter createdCounter;

    public IncidentService(IncidentRepository incidents, IncidentEventRepository incidentEvents, TimelineRepository timeline,
                           CommentRepository comments, UserRepository users, ServiceRegistry registry, AuditService audit,
                           ApplicationEventPublisher events, MeterRegistry meters) {
        this.incidents = incidents;
        this.incidentEvents = incidentEvents;
        this.timeline = timeline;
        this.comments = comments;
        this.users = users;
        this.registry = registry;
        this.audit = audit;
        this.events = events;
        this.createdCounter = Counter.builder("analyzer.incidents.created").register(meters);
    }

    // ------------------------------------------------------------------ detection-driven

    @Transactional
    public Incident create(NewIncident n) {
        Incident i = new Incident(incidents.nextNumber(), n.title(), n.assessment().severity(), n.primaryServiceId(),
                n.startedAt(), n.rule(), n.fingerprint());
        i.setLastEventAt(n.lastEventAt());
        i.setScore(n.assessment().score());
        i.setConfidence(n.assessment().confidence());
        i.setSignals(new LinkedHashMap<>(n.signals()));
        i.setAffectedServices(new ArrayList<>(n.affectedServices()));
        i.setRootCause(n.rootCauseHypothesis());
        i.setEventCount(n.evidence().size());
        registry.find(n.primaryServiceId()).map(MonitoredService::getOwnerTeam).ifPresent(i::setTeam);
        incidents.save(i);

        incidentEvents.saveAll(n.evidence().stream()
                .map(l -> new IncidentEvent(i.getId(), l.event().id(), l.relation(), l.score()))
                .toList());

        timeline.save(new TimelineEntry(i.getId(), TimelineEntry.Type.CREATED, null, "Detection engine", null,
                i.getSeverity().name(), n.explanation() + " — " + n.evidence().size() + " correlated events across "
                + n.affectedServices().size() + " service(s)."));
        audit.recordSystem("INCIDENT_CREATED", "Incident", i.getId().toString(),
                Map.of("key", i.getKey(), "severity", i.getSeverity(), "rule", n.rule()));
        createdCounter.increment();
        events.publishEvent(new IncidentEvents.Created(i.getId(), i.getKey(), i.getSeverity().name()));
        return i;
    }

    @Transactional
    public void attachEvents(UUID incidentId, List<Link> links, String note) {
        Incident i = incidents.findById(incidentId).orElse(null);
        if (i == null || !i.getStatus().isActive() || links.isEmpty()) return;

        Set<UUID> ids = links.stream().map(l -> l.event().id()).collect(Collectors.toSet());
        Set<UUID> already = new HashSet<>(incidentEvents.findLinked(incidentId, ids));
        Map<UUID, Link> fresh = new LinkedHashMap<>();
        for (Link l : links) if (!already.contains(l.event().id())) fresh.putIfAbsent(l.event().id(), l);
        if (fresh.isEmpty() && note == null) return;

        incidentEvents.saveAll(fresh.values().stream()
                .map(l -> new IncidentEvent(incidentId, l.event().id(), l.relation(), l.score())).toList());

        List<LogEventMessage> added = fresh.values().stream().map(Link::event).toList();
        Map<String, Object> s = new LinkedHashMap<>(i.getSignals() == null ? Map.of() : i.getSignals());
        s.put("errorCount", num(s, "errorCount") + added.stream().filter(LogEventMessage::isError).count());
        s.put("fatalCount", num(s, "fatalCount") + added.stream().filter(e -> e.level() == LogEvent.Level.FATAL).count());
        s.put("http5xxCount", num(s, "http5xxCount") + added.stream().filter(e -> e.httpStatus() != null && e.httpStatus() >= 500).count());
        java.util.TreeMap<String, Long> buckets = new java.util.TreeMap<>();
        if (s.get("minuteBuckets") instanceof Map<?, ?> existing) {
            existing.forEach((k, v) -> buckets.put(String.valueOf(k), v instanceof Number n ? n.longValue() : 0L));
        }
        added.stream().filter(LogEventMessage::isError)
                .forEach(e -> buckets.merge(String.valueOf(e.timestamp().getEpochSecond() / 60), 1L, Long::sum));
        while (buckets.size() > 180) buckets.pollFirstEntry();
        s.put("minuteBuckets", buckets);
        s.put("peakErrorsPerMinute", Math.max(num(s, "peakErrorsPerMinute"),
                buckets.values().stream().mapToLong(Long::longValue).max().orElse(0)));

        Set<String> services = new TreeSet<>(i.getAffectedServices());
        Set<String> newServices = added.stream().map(LogEventMessage::service).filter(x -> !services.contains(x))
                .collect(Collectors.toCollection(TreeSet::new));
        services.addAll(newServices);

        MonitoredService.Criticality crit = services.stream()
                .map(name -> registry.find(i.getPrimaryServiceId()).map(p -> registry.resolve(name, p.getEnvironment())))
                .flatMap(Optional::stream).map(MonitoredService::getCriticality)
                .max(Comparator.comparingInt(c -> c.weight)).orElse(MonitoredService.Criticality.MEDIUM);
        IncidentScorer.Assessment a = IncidentScorer.assess(s, services.size(), crit);
        s.put("scoreFactors", a.factorsAsMaps());

        i.setSignals(s);
        i.setAffectedServices(new ArrayList<>(services));
        i.setEventCount(i.getEventCount() + fresh.size());
        added.stream().map(LogEventMessage::timestamp).max(Instant::compareTo)
                .filter(t -> t.isAfter(i.getLastEventAt())).ifPresent(i::setLastEventAt);
        if (a.score() > i.getScore()) i.setScore(a.score());
        if (i.getConfidence() == null || a.confidence() > i.getConfidence()) i.setConfidence(a.confidence());
        if (a.severity().isHigherThan(i.getSeverity())) {
            String from = i.getSeverity().name();
            i.setSeverity(a.severity());
            timeline.save(new TimelineEntry(i.getId(), TimelineEntry.Type.SEVERITY_CHANGED, null, "Detection engine", from,
                    a.severity().name(), "Auto-escalated as impact grew (score " + (int) a.score() + ")."));
        }
        i.touch();

        if (!newServices.isEmpty() || note != null) {
            String msg = (note != null ? note + ". " : "")
                    + (newServices.isEmpty() ? "" : "Newly affected: " + String.join(", ", newServices) + ". ")
                    + fresh.size() + " additional events correlated.";
            timeline.save(new TimelineEntry(i.getId(), TimelineEntry.Type.EVENTS_CORRELATED, null, "Correlation engine",
                    null, null, msg.trim()));
        }
        events.publishEvent(new IncidentEvents.Updated(i.getId()));
    }

    // ------------------------------------------------------------------ user-driven

    @Transactional
    public Incident changeStatus(UUID id, StatusChange req) {
        Incident i = get(id);
        Incident.Status from = i.getStatus();
        if (req.status() == null) throw new BadRequestException("status is required");
        if (from == req.status()) return i;
        if (!from.allowedNext().contains(req.status())) {
            throw new BadRequestException("Cannot move an incident from " + from + " to " + req.status()
                    + ". Allowed: " + from.allowedNext());
        }
        if (req.status() == Incident.Status.RESOLVED && isBlank(req.resolutionSummary()) && isBlank(i.getResolutionSummary())) {
            throw new BadRequestException("A resolution summary is required to resolve an incident");
        }
        i.transitionTo(req.status(), Instant.now());
        if (!isBlank(req.resolutionSummary())) i.setResolutionSummary(req.resolutionSummary().trim());
        if (!isBlank(req.rootCause())) i.setRootCause(req.rootCause().trim());
        if (i.getAssigneeId() == null && req.status() == Incident.Status.ACKNOWLEDGED && CurrentUser.id() != null) {
            i.setAssigneeId(CurrentUser.id());
        }
        timeline.save(new TimelineEntry(id, TimelineEntry.Type.STATUS_CHANGED, CurrentUser.id(), CurrentUser.displayName(),
                from.name(), req.status().name(), isBlank(req.note()) ? null : req.note().trim()));
        if (!isBlank(req.note())) comments.save(new Comment(id, CurrentUser.id(), req.note().trim()));
        audit.record("INCIDENT_STATUS_CHANGED", "Incident", id.toString(),
                Map.of("key", i.getKey(), "from", from, "to", req.status()));
        events.publishEvent(new IncidentEvents.StatusChanged(id, from, req.status()));
        events.publishEvent(new IncidentEvents.Updated(id));
        return i;
    }

    @Transactional
    public Incident update(UUID id, Update req) {
        Incident i = get(id);
        Map<String, Object> changes = new LinkedHashMap<>();
        if (!isBlank(req.title()) && !req.title().trim().equals(i.getTitle())) {
            i.setTitle(req.title().trim().length() > 290 ? req.title().trim().substring(0, 290) : req.title().trim());
            changes.put("title", i.getTitle());
        }
        if (req.severity() != null && req.severity() != i.getSeverity()) {
            String from = i.getSeverity().name();
            i.setSeverity(req.severity());
            timeline.save(new TimelineEntry(id, TimelineEntry.Type.SEVERITY_CHANGED, CurrentUser.id(), CurrentUser.displayName(),
                    from, req.severity().name(), "Severity changed manually."));
            changes.put("severity", req.severity());
        }
        if (Boolean.TRUE.equals(req.unassign()) && i.getAssigneeId() != null) {
            i.setAssigneeId(null);
            timeline.save(new TimelineEntry(id, TimelineEntry.Type.ASSIGNED, CurrentUser.id(), CurrentUser.displayName(),
                    null, null, "Unassigned."));
            changes.put("assignee", "none");
        } else if (req.assigneeId() != null && !req.assigneeId().equals(i.getAssigneeId())) {
            User u = users.findById(req.assigneeId()).orElseThrow(() -> new NotFoundException("User", req.assigneeId()));
            if (!u.isActive() || u.getRole() == User.Role.VIEWER) throw new BadRequestException("Incidents can only be assigned to active engineers or admins");
            i.setAssigneeId(u.getId());
            timeline.save(new TimelineEntry(id, TimelineEntry.Type.ASSIGNED, CurrentUser.id(), CurrentUser.displayName(),
                    null, u.getDisplayName(), "Assigned to " + u.getDisplayName() + "."));
            changes.put("assignee", u.getEmail());
        }
        if (!changes.isEmpty()) {
            audit.record("INCIDENT_UPDATED", "Incident", id.toString(), changes);
            events.publishEvent(new IncidentEvents.Updated(id));
        }
        return i;
    }

    @Transactional
    public Comment addComment(UUID id, String body) {
        Incident i = get(id);
        if (isBlank(body)) throw new BadRequestException("Comment body is required");
        String text = body.trim().length() > 10_000 ? body.trim().substring(0, 10_000) : body.trim();
        Comment c = comments.save(new Comment(i.getId(), CurrentUser.id(), text));
        timeline.save(new TimelineEntry(id, TimelineEntry.Type.COMMENT, CurrentUser.id(), CurrentUser.displayName(), null, null,
                text.length() > 280 ? text.substring(0, 280) + "…" : text));
        audit.record("INCIDENT_COMMENTED", "Incident", id.toString(), Map.of("key", i.getKey()));
        events.publishEvent(new IncidentEvents.Updated(id));
        return c;
    }

    @Transactional
    public void recordTimeline(UUID incidentId, TimelineEntry.Type type, String actor, String message) {
        timeline.save(new TimelineEntry(incidentId, type, CurrentUser.id(), actor != null ? actor : CurrentUser.displayName(),
                null, null, message));
    }

    public Incident get(UUID id) {
        return incidents.findById(id).orElseThrow(() -> new NotFoundException("Incident", id));
    }

    private static long num(Map<String, Object> m, String k) {
        return m.get(k) instanceof Number n ? n.longValue() : 0;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}

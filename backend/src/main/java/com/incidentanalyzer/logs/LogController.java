package com.incidentanalyzer.logs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.auth.CurrentUser;
import com.incidentanalyzer.common.AppProperties;
import com.incidentanalyzer.common.BadRequestException;
import com.incidentanalyzer.common.LiveEventHub;
import com.incidentanalyzer.common.NotFoundException;
import com.incidentanalyzer.common.PageResponse;
import com.incidentanalyzer.common.RateLimiter;
import com.incidentanalyzer.incidents.IncidentEvent;
import com.incidentanalyzer.logs.LogIngestionService.IngestResult;
import com.incidentanalyzer.messaging.IdempotencyStore;
import com.incidentanalyzer.services.ServiceRegistry;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class LogController {

    public record LogEventDto(UUID id, String eventId, Instant timestamp, String service, String environment,
                              LogEvent.Level level, String message, String exceptionType, String stackTrace,
                              String fingerprint, String traceId, String requestId, String host, String container,
                              Integer httpStatus, String endpoint, Integer latencyMs, Map<String, Object> metadata) {}

    public record FingerprintDto(String fingerprint, String service, long count, Instant lastSeen,
                                 String sampleMessage, String exceptionType, String template) {}

    private final LogIngestionService ingestion;
    private final LogEventRepository logs;
    private final QuarantinedEventRepository quarantine;
    private final ServiceRegistry registry;
    private final RateLimiter rateLimiter;
    private final IdempotencyStore idempotency;
    private final AppProperties props;
    private final ObjectMapper mapper;
    private final LiveEventHub live;
    private final AuditService audit;

    public LogController(LogIngestionService ingestion, LogEventRepository logs, QuarantinedEventRepository quarantine,
                         ServiceRegistry registry, RateLimiter rateLimiter, IdempotencyStore idempotency,
                         AppProperties props, ObjectMapper mapper, LiveEventHub live, AuditService audit) {
        this.ingestion = ingestion;
        this.logs = logs;
        this.quarantine = quarantine;
        this.registry = registry;
        this.rateLimiter = rateLimiter;
        this.idempotency = idempotency;
        this.props = props;
        this.mapper = mapper;
        this.live = live;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ ingestion

    @PostMapping("/logs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public IngestResult ingestOne(@RequestBody Map<String, Object> event, HttpServletRequest http) {
        rateLimit(http, 1);
        return ingestion.ingest(List.of(event), "api", null, null);
    }

    /** Accepts either a JSON array of events or {"events": [...], "service": "...", "environment": "..."}. */
    @PostMapping("/logs/batch")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public IngestResult ingestBatch(@RequestBody JsonNode body,
                                    @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                    HttpServletRequest http) {
        String key = scopedKey(idempotencyKey);
        var cached = idempotency.get(key, IngestResult.class);
        if (cached.isPresent()) return cached.get();

        JsonNode events = body.isArray() ? body : body.path("events");
        if (!events.isArray()) throw new BadRequestException("Expected a JSON array of events or an object with an 'events' array");
        if (events.size() > props.ingestion().maxBatchSize()) {
            throw new BadRequestException("Batch exceeds the maximum of " + props.ingestion().maxBatchSize() + " events");
        }
        rateLimit(http, events.size());
        List<Map<String, Object>> raw = new ArrayList<>(events.size());
        events.forEach(n -> raw.add(n.isObject() ? mapper.convertValue(n, Map.class) : Map.of("_unparsed", n.toString(), "_reason", "Event is not a JSON object")));
        String defService = body.isObject() ? textOrNull(body, "service") : null;
        String defEnv = body.isObject() ? textOrNull(body, "environment") : null;
        IngestResult result = ingestion.ingest(raw, "batch", defService, defEnv);
        idempotency.put(key, result);
        return result;
    }

    @PostMapping(value = "/logs/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public IngestResult upload(@RequestParam("file") MultipartFile file,
                               @RequestParam(value = "service", required = false) String service,
                               @RequestParam(value = "environment", required = false) String environment,
                               HttpServletRequest http) throws IOException {
        if (file.isEmpty()) throw new BadRequestException("Uploaded file is empty");
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        if (!(name.endsWith(".log") || name.endsWith(".json") || name.endsWith(".jsonl") || name.endsWith(".ndjson") || name.endsWith(".txt"))) {
            throw new BadRequestException("Supported log file types: .log, .txt, .json, .jsonl, .ndjson");
        }
        TextLogParser.Parsed parsed;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
            parsed = TextLogParser.parse(reader);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new BadRequestException("File is not valid JSON");
        }
        if (parsed.events().size() > props.ingestion().maxBatchSize() * 10) {
            throw new BadRequestException("File contains too many events");
        }
        rateLimit(http, parsed.events().size());
        IngestResult result = ingestion.ingest(parsed.events(), "upload", blankToNull(service), blankToNull(environment));
        audit.record("LOG_FILE_UPLOADED", "LogFile", file.getOriginalFilename(),
                Map.of("accepted", result.accepted(), "rejected", result.rejected(), "bytes", file.getSize()));
        return result;
    }

    // ------------------------------------------------------------------ search

    @GetMapping("/logs")
    public PageResponse<LogEventDto> search(@RequestParam(required = false) UUID serviceId,
                                            @RequestParam(required = false) List<LogEvent.Level> level,
                                            @RequestParam(required = false) String q,
                                            @RequestParam(required = false) String traceId,
                                            @RequestParam(required = false) String requestId,
                                            @RequestParam(required = false) String fingerprint,
                                            @RequestParam(required = false) UUID incidentId,
                                            @RequestParam(required = false) Integer minStatus,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "50") int size) {
        Specification<LogEvent> spec = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (serviceId != null) p.add(cb.equal(root.get("serviceId"), serviceId));
            if (level != null && !level.isEmpty()) p.add(root.get("level").in(level));
            if (q != null && !q.isBlank()) {
                String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("%", "\\%").replace("_", "\\_") + "%";
                p.add(cb.or(cb.like(cb.lower(root.get("message")), like, '\\'),
                        cb.like(cb.lower(root.get("exceptionType")), like, '\\'),
                        cb.like(cb.lower(root.get("endpoint")), like, '\\')));
            }
            if (traceId != null && !traceId.isBlank()) p.add(cb.equal(root.get("traceId"), traceId.trim()));
            if (requestId != null && !requestId.isBlank()) p.add(cb.equal(root.get("requestId"), requestId.trim()));
            if (fingerprint != null && !fingerprint.isBlank()) p.add(cb.equal(root.get("fingerprint"), fingerprint.trim()));
            if (minStatus != null) p.add(cb.greaterThanOrEqualTo(root.get("httpStatus"), minStatus));
            if (from != null) p.add(cb.greaterThanOrEqualTo(root.get("timestamp"), from));
            if (to != null) p.add(cb.lessThan(root.get("timestamp"), to));
            if (incidentId != null) {
                Subquery<UUID> sq = query.subquery(UUID.class);
                var ie = sq.from(IncidentEvent.class);
                sq.select(ie.get("logEventId")).where(cb.equal(ie.get("incidentId"), incidentId));
                p.add(root.get("id").in(sq));
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
        var pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200), Sort.by(Sort.Direction.DESC, "timestamp"));
        return PageResponse.of(logs.findAll(spec, pageable), this::toDto);
    }

    @GetMapping("/logs/{id}")
    public LogEventDto get(@PathVariable UUID id) {
        return logs.findById(id).map(this::toDto).orElseThrow(() -> new NotFoundException("Log event", id));
    }

    @GetMapping("/logs/fingerprints/top")
    public List<FingerprintDto> topFingerprints(@RequestParam(defaultValue = "24") int hours,
                                                @RequestParam(defaultValue = "10") int limit) {
        Instant from = Instant.now().minus(Duration.ofHours(Math.min(Math.max(hours, 1), 24 * 30)));
        return logs.topErrorFingerprints(from, PageRequest.of(0, Math.min(Math.max(limit, 1), 50))).stream().map(row -> {
            String fp = (String) row[0];
            LogEvent sample = logs.findFirstByFingerprintOrderByTimestampDesc(fp);
            return new FingerprintDto(fp, registry.nameOf((UUID) row[3]), ((Number) row[1]).longValue(), (Instant) row[2],
                    sample == null ? null : sample.getMessage(), sample == null ? null : sample.getExceptionType(),
                    sample == null ? null : Fingerprinter.template(sample.getMessage()));
        }).toList();
    }

    @GetMapping("/logs/quarantine")
    public PageResponse<QuarantinedEvent> quarantined(@RequestParam(defaultValue = "0") int page,
                                                      @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(quarantine.findAllByOrderByReceivedAtDesc(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200))), q -> q);
    }

    /** Live notifications (new logs, incidents, analyses) as Server-Sent Events. */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return live.subscribe();
    }

    // ------------------------------------------------------------------ helpers

    LogEventDto toDto(LogEvent e) {
        return new LogEventDto(e.getId(), e.getEventId(), e.getTimestamp(), registry.nameOf(e.getServiceId()),
                e.getEnvironment(), e.getLevel(), e.getMessage(), e.getExceptionType(), e.getStackTrace(),
                e.getFingerprint(), e.getTraceId(), e.getRequestId(), e.getHost(), e.getContainer(), e.getHttpStatus(),
                e.getEndpoint(), e.getLatencyMs(), e.getMetadata());
    }

    private void rateLimit(HttpServletRequest http, int events) {
        String who = CurrentUser.email() != null ? CurrentUser.email() : http.getRemoteAddr();
        rateLimiter.check("ingest", who, props.rateLimit().ingestionPerMinute(), Math.max(1, events));
    }

    private static String scopedKey(String key) {
        if (key == null || key.isBlank()) return null;
        if (key.length() > 200) throw new BadRequestException("Idempotency-Key is too long");
        return CurrentUser.email() + ':' + key;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || !v.isTextual() || v.asText().isBlank() ? null : v.asText();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}

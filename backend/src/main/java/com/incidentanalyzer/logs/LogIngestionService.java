package com.incidentanalyzer.logs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.incidentanalyzer.common.LiveEventHub;
import com.incidentanalyzer.common.Redactor;
import com.incidentanalyzer.messaging.LogEventMessage;
import com.incidentanalyzer.messaging.LogEventPipeline;
import com.incidentanalyzer.services.MonitoredService;
import com.incidentanalyzer.services.ServiceRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates, normalizes, redacts, de-duplicates and persists incoming events, quarantines invalid ones,
 * and hands the stored events to the detection pipeline after the transaction commits.
 */
@Service
public class LogIngestionService {

    public record Rejection(int index, String reason) {}

    public record IngestResult(int received, int accepted, int duplicates, int rejected, List<Rejection> rejections) {}

    private final LogNormalizer normalizer;
    private final LogEventRepository logs;
    private final QuarantinedEventRepository quarantine;
    private final ServiceRegistry registry;
    private final LogEventPipeline pipeline;
    private final LiveEventHub live;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final Counter acceptedCounter;
    private final Counter rejectedCounter;
    private final Counter duplicateCounter;

    public LogIngestionService(LogNormalizer normalizer, LogEventRepository logs, QuarantinedEventRepository quarantine,
                               ServiceRegistry registry, LogEventPipeline pipeline, LiveEventHub live,
                               TransactionTemplate tx, ObjectMapper mapper, MeterRegistry meters) {
        this.normalizer = normalizer;
        this.logs = logs;
        this.quarantine = quarantine;
        this.registry = registry;
        this.pipeline = pipeline;
        this.live = live;
        this.tx = tx;
        this.mapper = mapper;
        this.acceptedCounter = Counter.builder("analyzer.ingestion.events").tag("outcome", "accepted").register(meters);
        this.rejectedCounter = Counter.builder("analyzer.ingestion.events").tag("outcome", "rejected").register(meters);
        this.duplicateCounter = Counter.builder("analyzer.ingestion.events").tag("outcome", "duplicate").register(meters);
    }

    public IngestResult ingest(List<Map<String, Object>> rawEvents, String source, String defaultService, String defaultEnv) {
        List<Rejection> rejections = new ArrayList<>();
        List<QuarantinedEvent> quarantined = new ArrayList<>();
        Map<String, NormalizedLog> unique = new LinkedHashMap<>();
        int duplicates = 0;

        for (int i = 0; i < rawEvents.size(); i++) {
            Map<String, Object> raw = rawEvents.get(i);
            LogNormalizer.Result r;
            if (raw != null && raw.containsKey("_unparsed")) {
                r = new LogNormalizer.Result(null, String.valueOf(raw.get("_reason")));
            } else {
                r = normalizer.normalize(raw, defaultService, defaultEnv);
            }
            if (r.isRejected()) {
                rejections.add(new Rejection(i, r.rejectionReason()));
                quarantined.add(new QuarantinedEvent(source, r.rejectionReason(), toJson(raw)));
            } else if (unique.putIfAbsent(r.log().eventId(), r.log()) != null) {
                duplicates++;
            }
        }

        List<LogEvent> stored = new ArrayList<>();
        Map<java.util.UUID, String> serviceNames = new LinkedHashMap<>();
        int dupInDb = tx.execute(status -> {
            Set<String> existing = unique.isEmpty() ? Set.of() : new HashSet<>(logs.findExistingEventIds(unique.keySet()));
            for (NormalizedLog n : unique.values()) {
                if (existing.contains(n.eventId())) continue;
                MonitoredService svc = registry.resolve(n.service(), n.environment());
                serviceNames.put(svc.getId(), svc.getName());
                String fp = Fingerprinter.fingerprint(n.service(), n.exceptionType(), n.message());
                stored.add(new LogEvent(n, svc.getId(), fp));
            }
            logs.saveAll(stored);
            if (!quarantined.isEmpty()) quarantine.saveAll(quarantined);
            return existing.size();
        });
        duplicates += dupInDb;

        // Post-commit: hand off to detection and notify dashboards.
        List<LogEventMessage> messages = stored.stream()
                .map(e -> LogEventMessage.from(e, serviceNames.get(e.getServiceId())))
                .toList();
        stored.forEach(e -> registry.markSeen(e.getServiceId(), e.getTimestamp()));
        pipeline.publish(messages);

        acceptedCounter.increment(stored.size());
        rejectedCounter.increment(rejections.size());
        duplicateCounter.increment(duplicates);

        if (!stored.isEmpty()) {
            long errors = stored.stream().filter(e -> e.getLevel().isErrorOrWorse()).count();
            live.publish("logs", Map.of("count", stored.size(), "errors", errors,
                    "services", new HashSet<>(serviceNames.values())));
        }
        List<Rejection> shown = rejections.size() > 100 ? rejections.subList(0, 100) : rejections;
        return new IngestResult(rawEvents.size(), stored.size(), duplicates, rejections.size(), shown);
    }

    private String toJson(Object raw) {
        try {
            String json = mapper.writeValueAsString(raw);
            json = Redactor.redact(json);
            return json.length() > 8000 ? json.substring(0, 8000) : json;
        } catch (Exception e) {
            return Redactor.redact(String.valueOf(raw));
        }
    }
}

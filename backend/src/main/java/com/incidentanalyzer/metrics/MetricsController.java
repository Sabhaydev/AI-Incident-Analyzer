package com.incidentanalyzer.metrics;

import com.incidentanalyzer.ai.AiAnalysis;
import com.incidentanalyzer.ai.AiAnalysisRepository;
import com.incidentanalyzer.ai.AiServiceClient;
import com.incidentanalyzer.common.LiveEventHub;
import com.incidentanalyzer.correlation.CorrelationEngine;
import com.incidentanalyzer.incidents.IncidentRepository;
import com.incidentanalyzer.knowledge.KnowledgeIndex;
import com.incidentanalyzer.logs.LogEvent;
import com.incidentanalyzer.logs.LogEventRepository;
import com.incidentanalyzer.logs.QuarantinedEventRepository;
import com.incidentanalyzer.messaging.LogEventPipeline;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@RestController
@RequestMapping("/api/v1")
public class MetricsController {

    private final LogEventRepository logs;
    private final QuarantinedEventRepository quarantine;
    private final IncidentRepository incidents;
    private final AiAnalysisRepository analyses;
    private final AiServiceClient ai;
    private final KnowledgeIndex knowledge;
    private final LogEventPipeline pipeline;
    private final CorrelationEngine correlation;
    private final LiveEventHub live;
    private final JdbcTemplate jdbc;
    private final Instant startedAt = Instant.now();

    public MetricsController(LogEventRepository logs, QuarantinedEventRepository quarantine, IncidentRepository incidents,
                             AiAnalysisRepository analyses, AiServiceClient ai, KnowledgeIndex knowledge,
                             LogEventPipeline pipeline, CorrelationEngine correlation, LiveEventHub live, JdbcTemplate jdbc) {
        this.logs = logs;
        this.quarantine = quarantine;
        this.incidents = incidents;
        this.analyses = analyses;
        this.ai = ai;
        this.knowledge = knowledge;
        this.pipeline = pipeline;
        this.correlation = correlation;
        this.live = live;
        this.jdbc = jdbc;
    }

    @GetMapping("/metrics/summary")
    public Map<String, Object> summary(@RequestParam(defaultValue = "60") int windowMinutes) {
        int window = Math.min(Math.max(windowMinutes, 5), 24 * 60);
        Instant to = Instant.now();
        Instant from = to.minus(Duration.ofMinutes(window));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("windowMinutes", window);
        out.put("generatedAt", to);

        // ---- event volume and error rate series
        int bucketMinutes = window <= 60 ? 1 : window <= 360 ? 5 : 15;
        long bucketSeconds = bucketMinutes * 60L;
        TreeMap<Long, long[]> buckets = new TreeMap<>();
        long firstBucket = from.getEpochSecond() / bucketSeconds;
        long lastBucket = to.getEpochSecond() / bucketSeconds;
        for (long b = firstBucket; b <= lastBucket; b++) buckets.put(b, new long[3]);
        long total = 0, errors = 0, warns = 0;
        for (Object[] row : logs.timeline(from, to)) {
            Instant ts = (Instant) row[0];
            LogEvent.Level level = (LogEvent.Level) row[1];
            long[] b = buckets.computeIfAbsent(ts.getEpochSecond() / bucketSeconds, k -> new long[3]);
            b[0]++;
            total++;
            if (level.isErrorOrWorse()) { b[1]++; errors++; }
            if (level == LogEvent.Level.WARN) { b[2]++; warns++; }
        }
        List<Map<String, Object>> series = new ArrayList<>();
        buckets.forEach((b, v) -> {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("t", Instant.ofEpochSecond(b * bucketSeconds));
            p.put("total", v[0]);
            p.put("errors", v[1]);
            p.put("warnings", v[2]);
            series.add(p);
        });
        out.put("bucketMinutes", bucketMinutes);
        out.put("series", series);

        Map<String, Object> ingestion = new LinkedHashMap<>();
        ingestion.put("events", total);
        ingestion.put("errors", errors);
        ingestion.put("warnings", warns);
        ingestion.put("eventsPerMinute", Math.round(total * 10.0 / window) / 10.0);
        ingestion.put("errorRate", total == 0 ? 0 : Math.round(errors * 10000.0 / total) / 10000.0);
        ingestion.put("quarantined", quarantine.countByReceivedAtAfter(from));
        ingestion.put("pipeline", pipeline.mode());
        out.put("ingestion", ingestion);

        List<Integer> lat = new ArrayList<>(logs.allLatencies(from, PageRequest.of(0, 20_000)));
        Map<String, Object> latency = new LinkedHashMap<>();
        if (!lat.isEmpty()) {
            lat.sort(Integer::compare);
            latency.put("avgMs", Math.round(lat.stream().mapToInt(Integer::intValue).average().orElse(0)));
            latency.put("p50Ms", lat.get(lat.size() / 2));
            latency.put("p95Ms", lat.get((int) Math.ceil(lat.size() * 0.95) - 1));
            latency.put("p99Ms", lat.get((int) Math.ceil(lat.size() * 0.99) - 1));
            latency.put("samples", lat.size());
        }
        out.put("latency", latency);

        out.put("incidents", Map.of("active", correlation.activeCount(),
                "createdInWindow", incidents.findByStartedAtAfter(from).size()));

        List<AiAnalysis> recentAnalyses = analyses.findByCreatedAtAfter(to.minus(Duration.ofHours(24)));
        Map<String, Object> aiStats = new LinkedHashMap<>();
        Map<String, Object> aiHealth = ai.health();
        aiStats.put("serviceStatus", aiHealth == null ? "DOWN" : "UP");
        if (aiHealth != null) {
            aiStats.put("provider", aiHealth.get("provider"));
            aiStats.put("model", aiHealth.get("model"));
            aiStats.put("embeddingModel", aiHealth.get("embeddingModel"));
        }
        aiStats.put("analyses24h", recentAnalyses.size());
        aiStats.put("degraded24h", recentAnalyses.stream().filter(AiAnalysis::isDegraded).count());
        aiStats.put("avgLatencyMs", Math.round(recentAnalyses.stream().filter(a -> a.getLatencyMs() != null)
                .mapToLong(AiAnalysis::getLatencyMs).average().orElse(0)));
        aiStats.put("tokens24h", recentAnalyses.stream().mapToLong(a ->
                (a.getInputTokens() == null ? 0 : a.getInputTokens()) + (a.getOutputTokens() == null ? 0 : a.getOutputTokens())).sum());
        out.put("ai", aiStats);
        out.put("knowledge", Map.of("chunks", knowledge.size(), "embeddedChunks", knowledge.embeddedCount()));
        out.put("system", systemMetrics());
        return out;
    }

    /** Public, minimal health endpoint for load balancers and the login screen. */
    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> components = new LinkedHashMap<>();
        String db;
        try {
            jdbc.queryForObject("select 1", Integer.class);
            db = "UP";
        } catch (RuntimeException e) {
            db = "DOWN";
        }
        components.put("database", db);
        components.put("aiService", ai.health() == null ? "DEGRADED" : "UP");
        components.put("pipeline", pipeline.mode());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "UP".equals(db) ? "UP" : "DOWN");
        out.put("components", components);
        out.put("uptimeSeconds", Duration.between(startedAt, Instant.now()).toSeconds());
        return out;
    }

    private Map<String, Object> systemMetrics() {
        Map<String, Object> m = new LinkedHashMap<>();
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            m.put("cpuLoad", round(Math.max(0, sun.getCpuLoad())));
            m.put("processCpuLoad", round(Math.max(0, sun.getProcessCpuLoad())));
            long totalMem = sun.getTotalMemorySize();
            long freeMem = sun.getFreeMemorySize();
            m.put("memoryUsed", round(totalMem == 0 ? 0 : (double) (totalMem - freeMem) / totalMem));
            m.put("memoryTotalBytes", totalMem);
        }
        Runtime rt = Runtime.getRuntime();
        m.put("heapUsed", round((double) (rt.totalMemory() - rt.freeMemory()) / rt.maxMemory()));
        m.put("heapMaxBytes", rt.maxMemory());
        File root = new File(".").getAbsoluteFile();
        long totalDisk = root.getTotalSpace();
        m.put("diskUsed", round(totalDisk == 0 ? 0 : (double) (totalDisk - root.getUsableSpace()) / totalDisk));
        m.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        m.put("uptimeSeconds", Duration.between(startedAt, Instant.now()).toSeconds());
        m.put("liveSubscribers", live.subscriberCount());
        return m;
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}

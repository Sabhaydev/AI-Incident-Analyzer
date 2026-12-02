package com.incidentanalyzer.detection;

import com.incidentanalyzer.common.AppProperties;
import com.incidentanalyzer.correlation.CorrelationEngine;
import com.incidentanalyzer.messaging.LogEventMessage;
import com.incidentanalyzer.services.MonitoredService;
import com.incidentanalyzer.services.ServiceRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Streaming detection over normalized events. Keeps a sliding window per service (in event time, so replayed
 * or uploaded historical logs are evaluated correctly) and evaluates static, threshold and statistical rules.
 *
 * <p>Errors that belong to an already-active incident are attached to it by the correlation engine and do not
 * feed the window, which prevents one outage from opening dozens of duplicate incidents.
 */
@Component
public class DetectionEngine {

    private static final Logger log = LoggerFactory.getLogger(DetectionEngine.class);
    private static final int BASELINE_MINUTES = 30;

    private final AppProperties.Detection config;
    private final ServiceRegistry registry;
    private final CorrelationEngine correlation;
    private final Map<UUID, ServiceWindow> windows = new ConcurrentHashMap<>();
    private final MeterRegistry meters;

    public DetectionEngine(AppProperties props, ServiceRegistry registry, CorrelationEngine correlation, MeterRegistry meters) {
        this.config = props.detection();
        this.registry = registry;
        this.correlation = correlation;
        this.meters = meters;
    }

    /** Per-service sliding state. Only touched from {@link #process}, which is synchronized. */
    static final class ServiceWindow {
        final Deque<LogEventMessage> errors = new ArrayDeque<>();
        final Deque<long[]> latencies = new ArrayDeque<>(); // [epochMillis, latencyMs]
        final TreeMap<Long, int[]> minuteBuckets = new TreeMap<>(); // minute -> [total, errors]
        final Map<DetectionRule, Instant> lastFired = new EnumMap<>(DetectionRule.class);
    }

    public synchronized void process(List<LogEventMessage> batch) {
        List<LogEventMessage> sorted = new ArrayList<>(batch);
        sorted.sort(Comparator.comparing(LogEventMessage::timestamp));

        Map<UUID, List<CorrelationEngine.Link>> attachments = new LinkedHashMap<>();
        List<Candidate> candidates = new ArrayList<>();

        for (LogEventMessage e : sorted) {
            ServiceWindow w = windows.computeIfAbsent(e.serviceId(), k -> new ServiceWindow());
            Thresholds t = thresholdsFor(e.serviceId());
            recordBucket(w, e);

            if (e.latencyMs() != null) {
                w.latencies.addLast(new long[]{e.timestamp().toEpochMilli(), e.latencyMs()});
                evict(w.latencies, e.timestamp().minus(t.window()).toEpochMilli());
            }

            if (e.isError()) {
                var link = correlation.match(e);
                if (link.isPresent()) {
                    attachments.computeIfAbsent(link.get().incidentId(), k -> new ArrayList<>()).add(link.get());
                    continue;
                }
                w.errors.addLast(e);
                while (!w.errors.isEmpty() && w.errors.peekFirst().timestamp().isBefore(e.timestamp().minus(t.window()))) {
                    w.errors.pollFirst();
                }
                if (t.enabled()) {
                    Candidate c = evaluateErrorRules(e, w, t);
                    if (c != null) {
                        candidates.add(c);
                        w.errors.clear();
                    }
                }
            } else if (e.latencyMs() != null && t.enabled()) {
                Candidate c = evaluateLatency(e, w, t);
                if (c != null) candidates.add(c);
            }
        }

        attachments.forEach(correlation::attach);
        for (Candidate c : candidates) {
            Counter.builder("analyzer.detection.candidates").tag("rule", c.rule().name()).register(meters).increment();
            log.info("Detection rule {} fired for {}: {}", c.rule(), c.service(), c.explanation());
            correlation.handleCandidate(c);
        }
    }

    // ------------------------------------------------------------------ rules

    private Candidate evaluateErrorRules(LogEventMessage e, ServiceWindow w, Thresholds t) {
        Instant now = e.timestamp();
        double windowMinutes = Math.max(t.window().toSeconds() / 60.0, 1.0 / 60);
        int errors = w.errors.size();
        long fatal = w.errors.stream().filter(x -> x.level() == com.incidentanalyzer.logs.LogEvent.Level.FATAL).count();
        long http5xx = w.errors.stream().filter(x -> x.httpStatus() != null && x.httpStatus() >= 500).count();
        double baseline = baselineErrorsPerMinute(w, now);
        double perMinute = errors / windowMinutes;
        double ratio = baseline <= 0 ? perMinute : perMinute / baseline;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("windowSeconds", t.window().toSeconds());
        m.put("errorsInWindow", errors);
        m.put("errorsPerMinute", round(perMinute));
        m.put("baselineErrorsPerMinute", round(baseline));
        m.put("baselineRatio", round(ratio));
        m.put("http5xxInWindow", http5xx);
        m.put("fatalInWindow", fatal);

        if (e.level() == com.incidentanalyzer.logs.LogEvent.Level.FATAL && canFire(w, DetectionRule.FATAL_EVENT, now, t)) {
            return fire(w, DetectionRule.FATAL_EVENT, e, now, m, "FATAL event: " + abbreviate(e.message()));
        }
        if (http5xx >= t.http5xx() && canFire(w, DetectionRule.HTTP_5XX_SPIKE, now, t)) {
            return fire(w, DetectionRule.HTTP_5XX_SPIKE, e, now, m,
                    http5xx + " HTTP 5xx responses within " + human(t.window()) + " (threshold " + t.http5xx() + ")");
        }
        if (errors >= t.errorBurst() && canFire(w, DetectionRule.ERROR_BURST, now, t)) {
            return fire(w, DetectionRule.ERROR_BURST, e, now, m,
                    errors + " errors within " + human(t.window()) + " (threshold " + t.errorBurst() + ")");
        }
        Map<String, Integer> byFingerprint = new HashMap<>();
        w.errors.forEach(x -> byFingerprint.merge(x.fingerprint(), 1, Integer::sum));
        var top = byFingerprint.entrySet().stream().max(Map.Entry.comparingByValue());
        if (top.isPresent() && top.get().getValue() >= t.repeatedFingerprint() && canFire(w, DetectionRule.REPEATED_FINGERPRINT, now, t)) {
            m.put("fingerprint", top.get().getKey());
            m.put("fingerprintCount", top.get().getValue());
            return fire(w, DetectionRule.REPEATED_FINGERPRINT, e, now, m,
                    "Same failure repeated " + top.get().getValue() + " times within " + human(t.window()));
        }
        if (errors >= t.baselineMinErrors() && baseline > 0 && ratio >= t.baselineMultiplier()
                && canFire(w, DetectionRule.ERROR_RATE_BASELINE, now, t)) {
            return fire(w, DetectionRule.ERROR_RATE_BASELINE, e, now, m,
                    String.format("Error rate %.1f/min is %.1fx the %d-minute baseline (%.2f/min)", perMinute, ratio, BASELINE_MINUTES, baseline));
        }
        return null;
    }

    private Candidate evaluateLatency(LogEventMessage e, ServiceWindow w, Thresholds t) {
        if (w.latencies.size() < 20) return null;
        long[] values = w.latencies.stream().mapToLong(x -> x[1]).sorted().toArray();
        long p95 = values[(int) Math.ceil(values.length * 0.95) - 1];
        if (p95 < t.latencyP95Ms() || !canFire(w, DetectionRule.LATENCY_P95, e.timestamp(), t)) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("latencyP95Ms", p95);
        m.put("latencySamples", values.length);
        m.put("latencyThresholdMs", t.latencyP95Ms());
        w.lastFired.put(DetectionRule.LATENCY_P95, e.timestamp());
        return new Candidate(DetectionRule.LATENCY_P95, e.serviceId(), e.service(), e.timestamp(), List.of(e), m,
                "p95 latency " + p95 + " ms over " + values.length + " requests (threshold " + t.latencyP95Ms() + " ms)");
    }

    private Candidate fire(ServiceWindow w, DetectionRule rule, LogEventMessage e, Instant now, Map<String, Object> m, String why) {
        w.lastFired.put(rule, now);
        return new Candidate(rule, e.serviceId(), e.service(), now, List.copyOf(w.errors), m, why);
    }

    /** A rule fires at most once per window per service; correlation handles the rest. */
    private static boolean canFire(ServiceWindow w, DetectionRule rule, Instant now, Thresholds t) {
        Instant last = w.lastFired.get(rule);
        return last == null || !now.isBefore(last.plus(t.window()));
    }

    // ------------------------------------------------------------------ baseline

    private static void recordBucket(ServiceWindow w, LogEventMessage e) {
        long minute = e.timestamp().getEpochSecond() / 60;
        int[] b = w.minuteBuckets.computeIfAbsent(minute, k -> new int[2]);
        b[0]++;
        if (e.isError()) b[1]++;
        while (w.minuteBuckets.size() > BASELINE_MINUTES + 5) w.minuteBuckets.pollFirstEntry();
    }

    /** Mean errors/minute over the previous 30 minutes, excluding the current minute. Floor of 0.2. */
    static double baselineErrorsPerMinute(ServiceWindow w, Instant now) {
        long current = now.getEpochSecond() / 60;
        var history = w.minuteBuckets.subMap(current - BASELINE_MINUTES, true, current - 1, true);
        if (history.size() < 3) return 0; // not enough history to have an opinion
        double errors = history.values().stream().mapToInt(b -> b[1]).sum();
        return Math.max(errors / BASELINE_MINUTES, 0.2);
    }

    // ------------------------------------------------------------------ helpers

    private Thresholds thresholdsFor(UUID serviceId) {
        return registry.find(serviceId)
                .map(MonitoredService::getDetectionConfig)
                .map(cfg -> Thresholds.resolve(config, cfg))
                .orElseGet(() -> Thresholds.resolve(config, null));
    }

    private static void evict(Deque<long[]> d, long cutoff) {
        while (!d.isEmpty() && d.peekFirst()[0] < cutoff) d.pollFirst();
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static String human(Duration d) {
        long s = d.toSeconds();
        return s % 60 == 0 ? (s / 60) + " min" : s + " s";
    }

    private static String abbreviate(String s) {
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }

    /** Visible for the metrics endpoint: services currently tracked. */
    public int trackedServices() {
        return windows.size();
    }
}

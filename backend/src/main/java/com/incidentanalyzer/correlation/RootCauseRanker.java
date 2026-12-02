package com.incidentanalyzer.correlation;

import com.incidentanalyzer.messaging.LogEventMessage;
import com.incidentanalyzer.services.ServiceRegistry;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic causal ranking: prefers the service whose failures (a) sit upstream in the dependency graph,
 * (b) started first, (c) appear first within shared traces, and (d) look like infrastructure causes
 * (timeouts, refused connections, exhausted pools) rather than downstream symptoms (bare HTTP 500s).
 */
public final class RootCauseRanker {

    public record Origin(UUID serviceId, String service, LogEventMessage firstEvent, double score, List<String> reasons) {}

    private static final Pattern CAUSE_HINTS = Pattern.compile(
            "timeout|timed out|connection refused|connection reset|refused|pool exhausted|unable to acquire|"
                    + "too many connections|deadlock|out ?of ?memory|oom|disk full|no space left|certificate|ssl|dns|"
                    + "unreachable|unavailable|broken pipe|lock wait|evict|slow log|slow query|gc pause|heap", Pattern.CASE_INSENSITIVE);

    /** Messages that describe someone else's failure (propagated symptoms rather than causes). */
    private static final Pattern SYMPTOM_HINTS = Pattern.compile(
            "upstream|returned 5\\d\\d|responded 5\\d\\d|received 5\\d\\d|bad gateway|service unavailable from",
            Pattern.CASE_INSENSITIVE);

    private RootCauseRanker() {}

    public static List<Origin> rank(List<LogEventMessage> events, ServiceRegistry.Graph graph) {
        Map<UUID, List<LogEventMessage>> byService = events.stream()
                .collect(Collectors.groupingBy(LogEventMessage::serviceId));
        if (byService.isEmpty()) return List.of();

        // Earliness rank: earliest first-error gets the most points.
        List<UUID> byFirstSeen = byService.keySet().stream()
                .sorted(Comparator.comparing(id -> firstSeen(byService.get(id))))
                .toList();

        // Within shared traces, whose error shows up first?
        Map<UUID, Integer> traceFirsts = new HashMap<>();
        events.stream().filter(e -> e.traceId() != null)
                .collect(Collectors.groupingBy(LogEventMessage::traceId))
                .values().stream()
                .filter(list -> list.stream().map(LogEventMessage::serviceId).distinct().count() > 1)
                .forEach(list -> list.stream().min(Comparator.comparing(LogEventMessage::timestamp))
                        .ifPresent(first -> traceFirsts.merge(first.serviceId(), 1, Integer::sum)));

        Set<UUID> affected = byService.keySet();
        List<Origin> out = new ArrayList<>();
        int n = byFirstSeen.size();
        for (UUID svc : affected) {
            List<LogEventMessage> evs = byService.get(svc);
            List<String> reasons = new ArrayList<>();
            double score = 0;

            long upstreamOf = affected.stream().filter(o -> !o.equals(svc) && graph.isUpstreamOf(svc, o)).count();
            if (upstreamOf > 0) {
                score += 3.0 * upstreamOf;
                reasons.add("upstream dependency of " + upstreamOf + " other affected service" + (upstreamOf > 1 ? "s" : ""));
            }
            long downstreamOf = affected.stream().filter(o -> !o.equals(svc) && graph.isUpstreamOf(o, svc)).count();
            if (downstreamOf > 0) {
                score -= 1.5 * downstreamOf;
            }

            int rank = byFirstSeen.indexOf(svc);
            if (n > 1) {
                double earliness = 3.0 * (n - 1 - rank) / (n - 1);
                score += earliness;
                if (rank == 0) reasons.add("first service to fail (" + firstSeen(evs) + ")");
            }

            int tf = traceFirsts.getOrDefault(svc, 0);
            if (tf > 0) {
                score += Math.min(3, tf);
                reasons.add("fails first in " + tf + " shared trace" + (tf > 1 ? "s" : ""));
            }

            long hinted = evs.stream().filter(e -> CAUSE_HINTS.matcher(text(e)).find()).count();
            if (hinted > 0) {
                score += Math.min(3, 1 + hinted / 5.0);
                reasons.add("errors look causal (timeouts / connection / resource exhaustion)");
            }

            long symptomatic = evs.stream().filter(e -> SYMPTOM_HINTS.matcher(text(e)).find()).count();
            boolean onlySymptoms = evs.stream().allMatch(e -> e.exceptionType() == null && e.httpStatus() != null && e.httpStatus() >= 500);
            if (n > 1 && (onlySymptoms || symptomatic * 2 > evs.size())) {
                score -= 2;
                reasons.add("errors mostly report failures of other services");
            }

            LogEventMessage first = evs.stream().min(Comparator.comparing(LogEventMessage::timestamp)).orElseThrow();
            out.add(new Origin(svc, first.service(), first, Math.round(score * 100) / 100.0, reasons));
        }
        out.sort(Comparator.comparingDouble(Origin::score).reversed()
                .thenComparing(o -> o.firstEvent().timestamp()));
        return out;
    }

    private static Instant firstSeen(List<LogEventMessage> evs) {
        return evs.stream().map(LogEventMessage::timestamp).min(Instant::compareTo).orElse(Instant.MAX);
    }

    /** Connectivity-style failures: what a caller logs when something it depends on misbehaves. */
    private static final Pattern DEPENDENCY_HINTS = Pattern.compile(
            "timeout|timed out|connection refused|connection reset|refused|unable to acquire|not available|"
                    + "unreachable|unavailable|broken pipe|too many connections", Pattern.CASE_INSENSITIVE);

    /**
     * True when the error reads like a failing dependency (timeouts, refused connections, upstream 5xx) rather
     * than a fault of the service itself (NullPointerException, OutOfMemoryError).
     */
    static boolean looksLikeDependencyFailure(LogEventMessage e) {
        String t = text(e);
        return DEPENDENCY_HINTS.matcher(t).find() || SYMPTOM_HINTS.matcher(t).find();
    }

    private static String text(LogEventMessage e) {
        return (e.message() + ' ' + (e.exceptionType() == null ? "" : e.exceptionType())).toLowerCase(Locale.ROOT);
    }
}

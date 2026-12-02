package com.incidentanalyzer.ai;

import com.incidentanalyzer.ai.AiServiceClient.EventDto;
import com.incidentanalyzer.ai.AiServiceClient.KnowledgeDto;
import com.incidentanalyzer.incidents.Incident;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Deterministic analysis used when the AI service or model provider is unavailable (spec §13). It restates the
 * detection engine's evidence in the same schema as the model output and suggests standard first-response steps,
 * clearly marked as degraded.
 */
public final class RuleBasedAnalyzer {

    private record Playbook(String keyword, String action, String rationale, String risk) {}

    private static final List<Playbook> PLAYBOOKS = List.of(
            new Playbook("connection pool|unable to acquire|too many connections|hikari",
                    "Check database connection pool saturation and active/idle connection counts for the affected service",
                    "Pool exhaustion errors usually precede downstream timeouts and 5xx responses.", "LOW"),
            new Playbook("timeout|timed out",
                    "Inspect latency and health of the upstream dependency that is timing out (database, cache or downstream API)",
                    "Timeouts in an upstream dependency are a common origin of cascading failures.", "LOW"),
            new Playbook("connection refused|unreachable|unknownhost|dns",
                    "Verify the dependency endpoint is reachable (DNS, service discovery, network policy) from the failing service",
                    "Refused or unresolvable connections indicate the dependency is down or misrouted.", "LOW"),
            new Playbook("outofmemory|out of memory|oom|heap",
                    "Review memory usage and recent GC behaviour; capture a heap dump before any restart",
                    "Memory exhaustion causes cascading failures and is often triggered by a recent change or traffic spike.", "LOW"),
            new Playbook("deadlock|lock wait",
                    "Identify blocking queries/transactions in the database and the code paths that acquire the locks",
                    "Lock contention stalls request threads and surfaces as timeouts.", "LOW"),
            new Playbook("consumer lag|kafka|rebalance",
                    "Check consumer group lag and recent rebalances for the affected topics",
                    "Lagging consumers delay downstream processing and can trigger timeouts.", "LOW")
    );

    private RuleBasedAnalyzer() {}

    public static AnalysisResult analyze(Incident incident, List<EventDto> events, List<KnowledgeDto> knowledge) {
        Map<String, Object> signals = incident.getSignals() == null ? Map.of() : incident.getSignals();
        String origin = signals.get("suspectedOrigin") instanceof Map<?, ?> o && o.get("service") != null
                ? String.valueOf(o.get("service")) : null;

        String text = events.stream().map(e -> e.message() + " " + (e.exceptionType() == null ? "" : e.exceptionType()))
                .collect(Collectors.joining(" ")).toLowerCase(Locale.ROOT);

        Map<String, Long> exceptions = events.stream().filter(e -> e.exceptionType() != null)
                .collect(Collectors.groupingBy(EventDto::exceptionType, Collectors.counting()));
        String topException = exceptions.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);

        String summary = String.format(
                "%s detected %s affecting %d service(s): %s. %s errors were correlated (%s HTTP 5xx). %s",
                incident.getKey(), String.valueOf(signals.getOrDefault("ruleLabel", incident.getDetectionRule())).toLowerCase(Locale.ROOT),
                incident.getAffectedServices().size(), String.join(", ", incident.getAffectedServices()),
                signals.getOrDefault("errorCount", events.size()), signals.getOrDefault("http5xxCount", 0),
                origin != null ? "Failures appear to start in " + origin + "." : "No single origin could be isolated.");

        String rootCause = incident.getRootCause() != null ? incident.getRootCause()
                : topException != null ? "Repeated " + topException + " errors in " + String.join(", ", incident.getAffectedServices())
                : "Insufficient evidence for a specific root cause.";

        List<Map<String, Object>> evidence = events.stream()
                .sorted(Comparator.comparingInt((EventDto e) -> relationRank(e.relation())).thenComparing(EventDto::timestamp))
                .limit(6)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("eventId", e.eventId());
                    m.put("reason", describe(e));
                    return m;
                }).toList();

        List<String> alternatives = new ArrayList<>();
        if (origin != null && incident.getAffectedServices().size() > 1) {
            alternatives.add("The failures in " + origin + " may themselves be a symptom of a shared dependency (network, DNS, infrastructure) that is not instrumented.");
        }
        alternatives.add("A recent deployment or configuration change to " + incident.getAffectedServices().getFirst() + " could have introduced the errors.");

        List<Map<String, Object>> recs = new ArrayList<>();
        for (Playbook p : PLAYBOOKS) {
            if (java.util.regex.Pattern.compile(p.keyword()).matcher(text).find()) recs.add(rec(p.action(), p.rationale(), p.risk(), false));
            if (recs.size() >= 3) break;
        }
        recs.add(rec("Review deployments and configuration changes to the affected services in the hour before " + incident.getStartedAt(),
                "Most incidents correlate with a recent change.", "LOW", false));
        recs.add(rec("If a recent deployment correlates with the onset, roll it back after confirming with the service owner",
                "Rollback is the fastest mitigation for change-induced failures but changes production.", "MEDIUM", true));

        Map<String, KnowledgeDto> byDoc = knowledge.stream()
                .collect(Collectors.toMap(KnowledgeDto::documentId, Function.identity(), (a, b) -> a.score() >= b.score() ? a : b, LinkedHashMap::new));
        List<Map<String, Object>> sources = byDoc.values().stream().limit(3).map(k -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sourceId", k.sourceId());
            m.put("title", k.title());
            m.put("reason", "Retrieved by similarity to the incident's errors (score " + String.format("%.2f", k.score()) + ").");
            return m;
        }).toList();

        double confidence = Math.min(0.6, incident.getConfidence() == null ? 0.4 : incident.getConfidence() * 0.7);
        List<String> affected = new ArrayList<>(incident.getAffectedServices());
        return new AnalysisResult(summary, incident.getSeverity().name(), rootCause, Math.round(confidence * 100) / 100.0,
                affected, evidence, alternatives, recs, sources);
    }

    private static Map<String, Object> rec(String action, String rationale, String risk, boolean approval) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", action);
        m.put("rationale", rationale);
        m.put("risk", risk);
        m.put("requiresApproval", approval);
        m.put("approval", Map.of("status", approval ? "PENDING" : "NOT_REQUIRED"));
        return m;
    }

    private static int relationRank(String relation) {
        if (relation == null) return 9;
        return switch (relation) {
            case "ROOT_CAUSE_CANDIDATE" -> 0;
            case "TRIGGER" -> 1;
            case "SAME_TRACE" -> 2;
            default -> 3;
        };
    }

    private static String describe(EventDto e) {
        String rel = switch (e.relation() == null ? "" : e.relation()) {
            case "ROOT_CAUSE_CANDIDATE" -> "Earliest failure in the suspected origin service";
            case "TRIGGER" -> "Part of the error spike that triggered detection";
            case "SAME_TRACE" -> "Shares a trace with failing requests";
            case "DEPENDENCY" -> "Failure in a dependent/dependency service in the same window";
            default -> "Correlated failure";
        };
        return rel + " (" + e.service() + (e.exceptionType() != null ? ", " + e.exceptionType() : "")
                + (e.httpStatus() != null ? ", HTTP " + e.httpStatus() : "") + ").";
    }
}

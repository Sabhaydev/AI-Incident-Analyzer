package com.incidentanalyzer.ai;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Second line of defence on model output (the AI service validates too): enforces the schema, drops evidence and
 * citations that do not refer to inputs the model was actually given (grounding), clamps values, and forces
 * human approval on anything that could change production.
 */
public final class AnalysisValidator {

    public static class InvalidAnalysisException extends RuntimeException {
        public InvalidAnalysisException(String message) { super(message); }
    }

    private static final Set<String> SEVERITIES = Set.of("SEV1", "SEV2", "SEV3", "SEV4");
    private static final Set<String> RISKS = Set.of("LOW", "MEDIUM", "HIGH");
    private static final Pattern PRODUCTION_CHANGE = Pattern.compile(
            "\\b(restart|reboot|roll ?back|rollback|redeploy|deploy|scale|failover|fail over|delete|drop|truncate|kill|"
                    + "terminate|flush|purge|migrate|patch|disable|revoke|rotate|reset|drain|cordon|evict|promote)\\b",
            Pattern.CASE_INSENSITIVE);

    private AnalysisValidator() {}

    public static AnalysisResult validate(JsonNode a, Set<String> allowedEventIds, Map<String, String> allowedSources,
                                          List<String> knownServices) {
        if (a == null || !a.isObject()) throw new InvalidAnalysisException("analysis must be a JSON object");
        String summary = requiredText(a, "summary", 4000);
        String rootCause = requiredText(a, "probableRootCause", 4000);

        String severity = a.path("severity").asText("").toUpperCase(Locale.ROOT);
        if (!SEVERITIES.contains(severity)) throw new InvalidAnalysisException("severity must be one of " + SEVERITIES);

        if (!a.path("confidence").isNumber()) throw new InvalidAnalysisException("confidence must be a number");
        double confidence = Math.max(0, Math.min(1, a.path("confidence").asDouble()));

        List<String> affected = new ArrayList<>();
        a.path("affectedServices").forEach(n -> {
            String s = n.asText("").trim().toLowerCase(Locale.ROOT);
            if (!s.isEmpty() && knownServices.contains(s) && !affected.contains(s)) affected.add(s);
        });

        List<Map<String, Object>> evidence = new ArrayList<>();
        a.path("evidence").forEach(n -> {
            String id = n.path("eventId").asText("");
            if (allowedEventIds.contains(id) && evidence.stream().noneMatch(e -> id.equals(e.get("eventId")))) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("eventId", id);
                e.put("reason", truncate(n.path("reason").asText(""), 600));
                evidence.add(e);
            }
        });

        List<String> alternatives = new ArrayList<>();
        a.path("alternativeHypotheses").forEach(n -> {
            String s = n.isTextual() ? n.asText() : n.path("hypothesis").asText("");
            if (!s.isBlank() && alternatives.size() < 5) alternatives.add(truncate(s.trim(), 800));
        });

        List<Map<String, Object>> recs = new ArrayList<>();
        a.path("recommendations").forEach(n -> {
            String action = n.path("action").asText("").trim();
            if (action.isEmpty() || recs.size() >= 8) return;
            String risk = n.path("risk").asText("MEDIUM").toUpperCase(Locale.ROOT);
            if (!RISKS.contains(risk)) risk = "MEDIUM";
            boolean changesProduction = PRODUCTION_CHANGE.matcher(action).find();
            boolean requiresApproval = n.path("requiresApproval").asBoolean(true) || !"LOW".equals(risk) || changesProduction;
            if (changesProduction && "LOW".equals(risk)) risk = "MEDIUM";
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("action", truncate(action, 600));
            r.put("rationale", truncate(n.path("rationale").asText(""), 800));
            r.put("risk", risk);
            r.put("requiresApproval", requiresApproval);
            List<String> cites = new ArrayList<>();
            n.path("sourceIds").forEach(s -> { if (allowedSources.containsKey(s.asText())) cites.add(s.asText()); });
            if (!cites.isEmpty()) r.put("sourceIds", cites);
            r.put("approval", Map.of("status", requiresApproval ? "PENDING" : "NOT_REQUIRED"));
            recs.add(r);
        });

        List<Map<String, Object>> sources = new ArrayList<>();
        a.path("sources").forEach(n -> {
            String id = n.path("sourceId").asText("");
            if (allowedSources.containsKey(id) && sources.stream().noneMatch(s -> id.equals(s.get("sourceId")))) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("sourceId", id);
                s.put("title", allowedSources.get(id));
                s.put("reason", truncate(n.path("reason").asText(""), 400));
                sources.add(s);
            }
        });

        return new AnalysisResult(summary, severity, rootCause, Math.round(confidence * 100) / 100.0, affected, evidence,
                alternatives, recs, sources);
    }

    private static String requiredText(JsonNode a, String field, int max) {
        String v = a.path(field).asText("").trim();
        if (v.isEmpty()) throw new InvalidAnalysisException(field + " is required");
        return truncate(v, max);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}

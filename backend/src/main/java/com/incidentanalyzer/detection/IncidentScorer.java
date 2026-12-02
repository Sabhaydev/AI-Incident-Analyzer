package com.incidentanalyzer.detection;

import com.incidentanalyzer.incidents.Incident;
import com.incidentanalyzer.services.MonitoredService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transparent, rule-based incident scoring (0–100). Every point is attributed to a named factor so the UI can
 * show <em>why</em> an incident got its severity — the same explainability standard applied to the AI layer.
 */
public final class IncidentScorer {

    public record Factor(String name, String detail, int points) {}

    public record Assessment(double score, Incident.Severity severity, double confidence, List<Factor> factors) {
        public List<Map<String, Object>> factorsAsMaps() {
            return factors.stream().map(f -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", f.name());
                m.put("detail", f.detail());
                m.put("points", f.points());
                return m;
            }).toList();
        }
    }

    private IncidentScorer() {}

    /**
     * @param signals running counters kept on the incident: errorCount, fatalCount, http5xxCount,
     *                peakErrorsPerMinute, baselineRatio, latencyP95Ms, recurrence, dependents
     */
    public static Assessment assess(Map<String, Object> signals, int affectedServices, MonitoredService.Criticality criticality) {
        List<Factor> f = new ArrayList<>();
        long errors = num(signals, "errorCount");
        double perMinute = dbl(signals, "peakErrorsPerMinute");
        if (errors >= 100 || perMinute >= 50) f.add(new Factor("Error volume", errors + " errors, peak " + fmt(perMinute) + "/min", 25));
        else if (errors >= 30 || perMinute >= 15) f.add(new Factor("Error volume", errors + " errors, peak " + fmt(perMinute) + "/min", 18));
        else if (errors >= 10) f.add(new Factor("Error volume", errors + " errors", 10));
        else f.add(new Factor("Error volume", errors + " errors", 5));

        long fatal = num(signals, "fatalCount");
        if (fatal > 0) f.add(new Factor("Severity", fatal + " FATAL events", 20));

        long http5xx = num(signals, "http5xxCount");
        if (http5xx >= 20) f.add(new Factor("User impact", http5xx + " HTTP 5xx responses", 15));
        else if (http5xx > 0) f.add(new Factor("User impact", http5xx + " HTTP 5xx responses", 8));

        double ratio = dbl(signals, "baselineRatio");
        if (ratio >= 10) f.add(new Factor("Baseline deviation", fmt(ratio) + "x normal error rate", 15));
        else if (ratio >= 5) f.add(new Factor("Baseline deviation", fmt(ratio) + "x normal error rate", 10));
        else if (ratio >= 2) f.add(new Factor("Baseline deviation", fmt(ratio) + "x normal error rate", 5));

        if (affectedServices > 1) {
            f.add(new Factor("Blast radius", affectedServices + " services affected", Math.min(20, 5 * (affectedServices - 1))));
        }
        long dependents = num(signals, "dependents");
        if (dependents > 0) f.add(new Factor("Dependency position", dependents + " services depend on the origin", (int) Math.min(10, 2 * dependents)));

        if (criticality != null) {
            int pts = switch (criticality) { case CRITICAL -> 15; case HIGH -> 10; case MEDIUM -> 5; case LOW -> 0; };
            if (pts > 0) f.add(new Factor("Service criticality", criticality.name(), pts));
        }

        long p95 = num(signals, "latencyP95Ms");
        if (p95 > 0) f.add(new Factor("Latency", "p95 " + p95 + " ms", 8));

        long recurrence = num(signals, "recurrence");
        if (recurrence > 0) f.add(new Factor("Recurrence", "fingerprint seen " + recurrence + " times before", 5));

        int total = Math.min(100, f.stream().mapToInt(Factor::points).sum());
        Incident.Severity sev = total >= 70 ? Incident.Severity.SEV1 : total >= 50 ? Incident.Severity.SEV2
                : total >= 30 ? Incident.Severity.SEV3 : Incident.Severity.SEV4;
        long independent = f.stream().filter(x -> x.points() >= 8).count();
        double confidence = Math.min(0.95, 0.45 + 0.1 * independent);
        return new Assessment(total, sev, Math.round(confidence * 100) / 100.0, f);
    }

    private static long num(Map<String, Object> m, String k) {
        return m.get(k) instanceof Number n ? n.longValue() : 0;
    }

    private static double dbl(Map<String, Object> m, String k) {
        return m.get(k) instanceof Number n ? n.doubleValue() : 0;
    }

    private static String fmt(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.format("%.1f", v);
    }
}

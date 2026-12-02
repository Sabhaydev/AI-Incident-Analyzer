package com.incidentanalyzer.detection;

import com.incidentanalyzer.common.AppProperties;

import java.time.Duration;
import java.util.Map;

/** Effective thresholds for one service: global defaults overridden by the service's detection config. */
public record Thresholds(
        Duration window,
        int errorBurst,
        int http5xx,
        int repeatedFingerprint,
        double baselineMultiplier,
        int baselineMinErrors,
        int latencyP95Ms,
        boolean enabled
) {
    public static Thresholds resolve(AppProperties.Detection d, Map<String, Object> overrides) {
        Map<String, Object> o = overrides == null ? Map.of() : overrides;
        return new Thresholds(
                d.window(),
                intOr(o, "errorBurstThreshold", d.errorBurstThreshold()),
                intOr(o, "http5xxThreshold", d.http5xxThreshold()),
                intOr(o, "repeatedFingerprintThreshold", d.repeatedFingerprintThreshold()),
                o.get("baselineMultiplier") instanceof Number n ? n.doubleValue() : d.baselineMultiplier(),
                intOr(o, "baselineMinErrors", d.baselineMinErrors()),
                intOr(o, "latencyP95ThresholdMs", d.latencyP95ThresholdMs()),
                !(o.get("enabled") instanceof Boolean b) || b);
    }

    private static int intOr(Map<String, Object> o, String key, int fallback) {
        return o.get(key) instanceof Number n && n.intValue() > 0 ? n.intValue() : fallback;
    }
}

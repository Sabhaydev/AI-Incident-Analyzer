package com.incidentanalyzer.detection;

public enum DetectionRule {
    FATAL_EVENT("Fatal event"),
    HTTP_5XX_SPIKE("HTTP 5xx spike"),
    ERROR_BURST("Error burst"),
    REPEATED_FINGERPRINT("Repeated failure"),
    ERROR_RATE_BASELINE("Error rate above baseline"),
    LATENCY_P95("Latency degradation");

    public final String label;

    DetectionRule(String label) {
        this.label = label;
    }
}

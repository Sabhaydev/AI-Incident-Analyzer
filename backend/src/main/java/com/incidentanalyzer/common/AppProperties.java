package com.incidentanalyzer.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/** Typed view of the {@code app.*} configuration tree. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Cors cors,
        Security security,
        Seed seed,
        Toggle kafka,
        Toggle redis,
        RateLimit rateLimit,
        Ingestion ingestion,
        Detection detection,
        Ai ai,
        Retention retention,
        String vectorStore
) {
    public record Cors(List<String> allowedOrigins) {}

    public record Security(String jwtSecret, Duration accessTokenTtl, String ingestionApiKey) {}

    public record Seed(boolean enabled, String adminPassword, String engineerPassword, String viewerPassword) {}

    public record Toggle(boolean enabled) {}

    public record RateLimit(int ingestionPerMinute, int aiPerMinute, int loginPerMinute) {}

    public record Ingestion(int maxBatchSize, int maxMessageLength) {}

    public record Detection(
            Duration window,
            int errorBurstThreshold,
            int http5xxThreshold,
            int repeatedFingerprintThreshold,
            double baselineMultiplier,
            int baselineMinErrors,
            int latencyP95ThresholdMs,
            Duration correlationWindow
    ) {}

    public record Ai(String serviceUrl, Duration timeout, boolean autoAnalyze, Duration autoAnalyzeDelay,
                     int maxEvidenceEvents, int retrievalTopK) {}

    public record Retention(Duration logEvents) {}
}

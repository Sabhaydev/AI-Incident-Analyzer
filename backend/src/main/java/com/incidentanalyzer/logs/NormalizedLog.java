package com.incidentanalyzer.logs;

import java.time.Instant;
import java.util.Map;

/** Output of {@link LogNormalizer}: a validated, redacted event that is ready to persist. */
public record NormalizedLog(
        String eventId,
        Instant timestamp,
        String service,
        String environment,
        LogEvent.Level level,
        String message,
        String exceptionType,
        String stackTrace,
        String traceId,
        String requestId,
        String host,
        String container,
        Integer httpStatus,
        String endpoint,
        Integer latencyMs,
        Map<String, Object> metadata
) {}

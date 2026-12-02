package com.incidentanalyzer.messaging;

import com.incidentanalyzer.logs.LogEvent;

import java.time.Instant;
import java.util.UUID;

/** Compact form of a persisted log event, published to detection/correlation (topic {@code logs.normalized}). */
public record LogEventMessage(
        UUID id,
        Instant timestamp,
        UUID serviceId,
        String service,
        String environment,
        LogEvent.Level level,
        String message,
        String exceptionType,
        String fingerprint,
        String traceId,
        String requestId,
        Integer httpStatus,
        String endpoint,
        Integer latencyMs
) {
    public static LogEventMessage from(LogEvent e, String serviceName) {
        String msg = e.getMessage();
        return new LogEventMessage(e.getId(), e.getTimestamp(), e.getServiceId(), serviceName, e.getEnvironment(),
                e.getLevel(), msg.length() > 500 ? msg.substring(0, 500) : msg, e.getExceptionType(), e.getFingerprint(),
                e.getTraceId(), e.getRequestId(), e.getHttpStatus(), e.getEndpoint(), e.getLatencyMs());
    }

    public boolean isError() {
        return level.isErrorOrWorse() || (httpStatus != null && httpStatus >= 500);
    }
}

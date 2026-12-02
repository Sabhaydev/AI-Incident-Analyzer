package com.incidentanalyzer.detection;

import com.incidentanalyzer.messaging.LogEventMessage;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An incident candidate raised by a detection rule: the rule that fired, the triggering events and the
 * measurements that explain why (e.g. errors per minute vs. baseline).
 */
public record Candidate(
        DetectionRule rule,
        UUID serviceId,
        String service,
        Instant triggeredAt,
        List<LogEventMessage> events,
        Map<String, Object> measurements,
        String explanation
) {
    public Instant firstEventAt() {
        return events.stream().map(LogEventMessage::timestamp).min(Instant::compareTo).orElse(triggeredAt);
    }
}

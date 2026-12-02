package com.incidentanalyzer.messaging;

import java.util.List;

/**
 * Hand-off between ingestion and detection. The in-process implementation keeps local development
 * dependency-free; the Kafka implementation decouples ingestion bursts from detection (ADR-003).
 */
public interface LogEventPipeline {

    void publish(List<LogEventMessage> events);

    String mode();
}

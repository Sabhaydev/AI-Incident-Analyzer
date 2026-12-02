package com.incidentanalyzer.messaging;

import com.incidentanalyzer.detection.DetectionEngine;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Single-threaded, bounded queue in front of the detection engine. One consumer thread keeps detection
 * state consistent without locks; a full queue applies back-pressure to ingestion callers.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "false", matchIfMissing = true)
public class InProcessLogEventPipeline implements LogEventPipeline {

    private static final Logger log = LoggerFactory.getLogger(InProcessLogEventPipeline.class);

    private final DetectionEngine detection;
    private final ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(10_000);
    private final ExecutorService executor;

    public InProcessLogEventPipeline(DetectionEngine detection, MeterRegistry meters) {
        this.detection = detection;
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, queue,
                r -> new Thread(r, "detection-worker"), new ThreadPoolExecutor.CallerRunsPolicy());
        Gauge.builder("analyzer.pipeline.queue.depth", queue, ArrayBlockingQueue::size).register(meters);
    }

    @Override
    public void publish(List<LogEventMessage> events) {
        if (events.isEmpty()) return;
        try {
            executor.execute(() -> {
                try {
                    detection.process(events);
                } catch (RuntimeException e) {
                    log.error("Detection failed for batch of {} events", events.size(), e);
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("Detection pipeline is shutting down; {} events not analysed", events.size());
        }
    }

    @Override
    public String mode() {
        return "in-process";
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        executor.shutdown();
        executor.awaitTermination(10, TimeUnit.SECONDS);
    }
}

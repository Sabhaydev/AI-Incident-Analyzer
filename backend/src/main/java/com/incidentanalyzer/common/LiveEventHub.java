package com.incidentanalyzer.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fan-out of live updates (new logs, incidents, analyses) to connected dashboards via Server-Sent Events.
 * Payloads are small notifications; clients re-fetch details through the regular, authorized API.
 */
@Component
public class LiveEventHub {

    private static final Logger log = LoggerFactory.getLogger(LiveEventHub.class);
    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(30).toMillis());
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        send(emitter, "hello", Map.of("connected", true));
        return emitter;
    }

    public void publish(String type, Object payload) {
        for (SseEmitter emitter : emitters) {
            send(emitter, type, payload);
        }
    }

    public int subscriberCount() {
        return emitters.size();
    }

    @Scheduled(fixedRate = 20_000)
    void heartbeat() {
        publish("ping", Map.of("t", System.currentTimeMillis()));
    }

    private void send(SseEmitter emitter, String type, Object payload) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name(type).data(payload, MediaType.APPLICATION_JSON));
            }
        } catch (IOException | IllegalStateException e) {
            log.debug("Dropping SSE subscriber: {}", e.getMessage());
            emitters.remove(emitter);
        }
    }
}

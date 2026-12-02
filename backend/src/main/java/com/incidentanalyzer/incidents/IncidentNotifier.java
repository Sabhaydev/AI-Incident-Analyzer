package com.incidentanalyzer.incidents;

import com.incidentanalyzer.common.LiveEventHub;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Pushes committed incident changes to connected dashboards (throttled per incident). */
@Component
class IncidentNotifier {

    private final LiveEventHub live;
    private final Map<UUID, Long> lastSent = new ConcurrentHashMap<>();

    IncidentNotifier(LiveEventHub live) {
        this.live = live;
    }

    @TransactionalEventListener
    void created(IncidentEvents.Created e) {
        live.publish("incident", Map.of("type", "created", "incidentId", e.incidentId(), "key", e.key(), "severity", e.severity()));
    }

    @TransactionalEventListener
    void updated(IncidentEvents.Updated e) {
        long now = System.currentTimeMillis();
        Long prev = lastSent.put(e.incidentId(), now);
        if (prev != null && now - prev < 1500) return;
        live.publish("incident", Map.of("type", "updated", "incidentId", e.incidentId()));
    }
}

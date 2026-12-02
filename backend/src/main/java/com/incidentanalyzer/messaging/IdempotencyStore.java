package com.incidentanalyzer.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.incidentanalyzer.common.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived store for {@code Idempotency-Key} responses so a retried batch upload returns the original
 * result instead of being processed twice. Uses Redis when enabled, otherwise process memory.
 */
@Component
public class IdempotencyStore {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyStore.class);
    private static final Duration TTL = Duration.ofHours(24);

    private record Entry(String json, Instant expiresAt) {}

    private final Map<String, Entry> local = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public IdempotencyStore(ObjectProvider<StringRedisTemplate> redis, AppProperties props, ObjectMapper mapper) {
        this.redis = props.redis().enabled() ? redis.getIfAvailable() : null;
        this.mapper = mapper;
    }

    public <T> Optional<T> get(String key, Class<T> type) {
        if (key == null) return Optional.empty();
        try {
            String json = null;
            if (redis != null) {
                json = redis.opsForValue().get("idem:" + key);
            } else {
                Entry e = local.get(key);
                if (e != null && e.expiresAt().isAfter(Instant.now())) json = e.json();
            }
            return json == null ? Optional.empty() : Optional.of(mapper.readValue(json, type));
        } catch (Exception e) {
            log.warn("Idempotency lookup failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public void put(String key, Object value) {
        if (key == null) return;
        try {
            String json = mapper.writeValueAsString(value);
            if (redis != null) {
                redis.opsForValue().set("idem:" + key, json, TTL);
            } else {
                local.put(key, new Entry(json, Instant.now().plus(TTL)));
            }
        } catch (Exception e) {
            log.warn("Idempotency store failed: {}", e.getMessage());
        }
    }

    @Scheduled(fixedRate = 600_000)
    void evict() {
        Instant now = Instant.now();
        local.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
    }
}

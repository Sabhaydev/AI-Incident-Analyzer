package com.incidentanalyzer.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Component
@ConditionalOnProperty(name = "app.redis.enabled", havingValue = "false", matchIfMissing = true)
public class InMemoryRateLimiter implements RateLimiter {

    private final ConcurrentHashMap<String, AtomicInteger> counters = new ConcurrentHashMap<>();

    @Override
    public void check(String bucket, String key, int limitPerMinute, int cost) {
        long minute = System.currentTimeMillis() / 60_000;
        String k = bucket + ':' + key + ':' + minute;
        int count = counters.computeIfAbsent(k, x -> new AtomicInteger()).addAndGet(cost);
        if (count > limitPerMinute) {
            throw new RateLimitExceededException(60 - (System.currentTimeMillis() / 1000) % 60);
        }
    }

    @Scheduled(fixedRate = 60_000)
    void evictOldWindows() {
        long minute = System.currentTimeMillis() / 60_000;
        counters.keySet().removeIf(k -> Long.parseLong(k.substring(k.lastIndexOf(':') + 1)) < minute);
    }
}

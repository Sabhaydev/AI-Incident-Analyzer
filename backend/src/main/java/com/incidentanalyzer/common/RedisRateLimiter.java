package com.incidentanalyzer.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true")
public class RedisRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);
    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void check(String bucket, String key, int limitPerMinute, int cost) {
        long minute = System.currentTimeMillis() / 60_000;
        String k = "rl:" + bucket + ':' + key + ':' + minute;
        Long count;
        try {
            count = redis.opsForValue().increment(k, cost);
            if (count != null && count == cost) redis.expire(k, Duration.ofSeconds(70));
        } catch (RuntimeException e) {
            // Fail open: rate limiting must never take ingestion down when Redis is unavailable.
            log.warn("Redis rate limiter unavailable, allowing request: {}", e.getMessage());
            return;
        }
        if (count != null && count > limitPerMinute) {
            throw new RateLimitExceededException(60 - (System.currentTimeMillis() / 1000) % 60);
        }
    }
}

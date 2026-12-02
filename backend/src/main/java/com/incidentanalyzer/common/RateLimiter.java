package com.incidentanalyzer.common;

/** Fixed-window rate limiter. Implementations: in-memory (single node) or Redis (shared across nodes). */
public interface RateLimiter {

    /**
     * Records one hit for {@code key} in {@code bucket} and throws {@link RateLimitExceededException}
     * when the per-minute {@code limitPerMinute} is exceeded.
     */
    default void check(String bucket, String key, int limitPerMinute) {
        check(bucket, key, limitPerMinute, 1);
    }

    /** Weighted variant: a batch of N events consumes N units of the per-minute budget. */
    void check(String bucket, String key, int limitPerMinute, int cost);
}

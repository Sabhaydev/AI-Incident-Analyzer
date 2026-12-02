# Runbook: latency degradation and timeouts

## When to use

p95 latency above SLO (auth 300ms, orders 1.5s, catalog 400ms) or gateway 504 responses.

## Approach

1. Identify the slowest hop: compare each service's latency with the latency of its dependencies for the same window.
2. Check shared infrastructure: redis-cache memory and slow log, database CPU and locks, node CPU throttling.
3. Look for retry amplification: callers retrying on timeout multiply load on the slow dependency.

## auth-service specifics

auth-service performs one Redis GET per token request for session lookup. `RedisCommandTimeoutException` indicates redis-cache is slow or evicting keys. Check `INFO memory` (used_memory vs maxmemory) and the Redis slow log. Mitigation: scale redis-cache memory or flush expired session keys (requires approval); reduce gateway retries for `/api/auth/login`.

## catalog-service deployments

catalog-service releases ship pricing rules as configuration. A `NullPointerException` in `PriceEngine` right after a deployment almost always means a missing pricing rule in the new release's configuration; roll back the release (requires approval) and restore the rule.

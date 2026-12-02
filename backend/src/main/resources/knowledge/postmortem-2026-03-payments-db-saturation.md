# Postmortem INC-0942: payments-db connection saturation (March 2026)

**Duration:** 47 minutes · **Severity:** SEV1 · **Impact:** 18% of checkout attempts failed.

## Summary

A batch reconciliation job started during peak traffic and held long `SELECT ... FOR UPDATE` transactions on `payment_intents`. Card authorisation requests queued behind the locks, payment-service exhausted its HikariCP pool (30s acquisition timeouts) and PgBouncer reached `max_client_conn`. order-service and api-gateway returned 502s to customers.

## Timeline

- 14:02 reconciliation job starts (scheduled, unchanged for months).
- 14:06 PgBouncer pool utilisation passes 90%.
- 14:09 first `Connection is not available, request timed out` in payment-service; 5xx alert fires.
- 14:21 on-call identifies lock waits in `pg_locks` and long transactions from the reconciliation job.
- 14:31 job paused, oldest sessions terminated with approval; recovery begins.
- 14:49 error rate back to baseline.

## Root cause

Lock contention from the reconciliation job, not database capacity. Restarting payment-service (tried at 14:15) made things worse by creating a reconnect storm.

## Action items

- Move reconciliation to the read replica and outside peak hours (done).
- Add a `lock_timeout` of 5s for payment-service transactions (done).
- Alert on PgBouncer waiting clients above 20 for 2 minutes (done).
- Runbook updated: do not restart payment-service as a first response to pool exhaustion.

# Runbook: payments-db connection pool exhaustion

Owner: payments team · Severity guide: SEV1 when card authorisation is failing for more than 5% of requests.

## Symptoms

- payments-db (PgBouncer) logs `no more connections allowed (max_client_conn)` or `pool payments/app exhausted`.
- PostgreSQL logs `remaining connection slots are reserved for non-replication superuser connections`.
- payment-service logs `SQLTransientConnectionException: HikariPool-1 - Connection is not available, request timed out after 30000ms`.
- Downstream: order-service reports `PaymentClientException`, api-gateway returns 502 on `/api/orders`.

## Likely causes

1. Long-running transactions holding connections, usually `SELECT ... FOR UPDATE` on `payment_intents` blocked by a lock.
2. A traffic spike (marketing campaign, retry storm) exceeding pool capacity (50 server connections).
3. A recent payment-service deployment that leaks connections (missing `close()` in a new code path).

## Diagnosis

1. Check active vs. waiting clients: `SHOW POOLS;` on PgBouncer. Waiting > 0 for more than a minute confirms exhaustion.
2. Find long transactions: `SELECT pid, now() - xact_start AS age, state, query FROM pg_stat_activity ORDER BY age DESC LIMIT 20;`
3. Look for lock waits: `SELECT * FROM pg_locks WHERE NOT granted;`
4. Compare request rate on payment-service with the previous day to rule out a traffic spike.
5. Check the deployment log for payment-service changes in the last 2 hours.

## Mitigation (requires incident commander approval)

- Terminate the oldest idle-in-transaction sessions with `pg_terminate_backend(pid)`. This is a production change: get approval first.
- Temporarily raise `default_pool_size` on PgBouncer from 50 to 80 if the database CPU is below 60%.
- If a deployment correlates with the onset, roll back payment-service to the previous version.
- Enable the payment-service circuit breaker to fail fast and protect the database.

## Verification

- PgBouncer waiting clients return to 0; HikariCP `pending` metric below 5.
- payment-service 5xx rate under 0.5% for 10 minutes.

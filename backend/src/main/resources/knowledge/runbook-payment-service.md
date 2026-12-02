# Runbook: payment-service

payment-service authorises and captures card payments. It depends on payments-db (PostgreSQL via PgBouncer) and fraud-service. order-service calls it synchronously during checkout.

## Key dashboards and signals

- HTTP 5xx rate on `POST /payments` (alert above 2% for 5 minutes).
- HikariCP pool: active, idle, pending connections. Pending above 10 means the database is the bottleneck.
- fraud-service latency; timeouts there are degraded gracefully with a default risk score.

## Common failure modes

### Database connectivity

Errors mentioning `HikariPool`, `SQLTransientConnectionException` or `Connection is not available` point to payments-db. Follow the payments-db connection pool runbook. Do not restart payment-service first: restarting increases connection churn and makes pool exhaustion worse.

### Fraud-service degradation

`TimeoutException` from the fraud client is non-fatal; payments continue with default scoring. Only escalate if fraud-service is fully unavailable for more than 15 minutes.

### Card network errors

Errors with `AcquirerDeclinedException` or `GatewayTimeout` from the card network are external; check the provider status page and switch to the secondary acquirer (requires approval).

## Safe first actions

- Confirm scope: which endpoints, which percentage of requests, since when.
- Check recent deployments and feature-flag changes.
- Communicate in #inc-payments and page the payments on-call for SEV1/SEV2.

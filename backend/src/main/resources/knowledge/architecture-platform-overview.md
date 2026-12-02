# Architecture overview: commerce platform

## Request path

web-frontend → api-gateway → {auth-service, catalog-service, order-service}. order-service orchestrates checkout and calls payment-service, inventory-service and notification-service. payment-service depends on payments-db (PostgreSQL behind PgBouncer) and fraud-service. auth-service, catalog-service and inventory-service share redis-cache.

## Criticality

- CRITICAL: api-gateway, payment-service, payments-db. Any outage blocks revenue.
- HIGH: web-frontend, order-service, auth-service, redis-cache.
- MEDIUM: catalog-service, inventory-service, fraud-service. LOW: notification-service.

## Resilience patterns

- Timeouts: gateway 5s for auth, 30s for orders; payment-service database acquisition timeout 30s (HikariCP).
- Circuit breakers on order-service → payment-service and order-service → inventory-service.
- notification-service is asynchronous and must never fail checkout.

## Redis

redis-cache stores sessions (auth-service), product pages (catalog-service) and reservation locks (inventory-service). Memory above 95% triggers key eviction, which shows up as session lookups timing out in auth-service and as login latency at the gateway.

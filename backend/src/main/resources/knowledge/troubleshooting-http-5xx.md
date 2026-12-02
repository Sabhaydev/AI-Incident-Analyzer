# Troubleshooting HTTP 5xx errors across the platform

## Read the status code

- **500**: unhandled exception inside the service. Look at the stack trace and exception type.
- **502**: the gateway or a caller received an invalid response from an upstream. The failing service is usually *downstream* of the one logging the 502.
- **503**: the service is unavailable or shedding load (circuit breaker open, readiness failing, connection refused).
- **504**: upstream timeout. Find which dependency is slow; the error is a symptom.

## Separate symptoms from causes

In a cascading failure, every caller logs errors. The root cause is typically the **most upstream** dependency that fails **first**. Use trace ids to follow a failing request across services: the earliest error in a trace is usually closest to the cause. Gateways and frontends are almost never the root cause when their errors only mirror upstream failures.

## Checklist

1. When did the error rate start? Correlate with deployments, config changes and traffic.
2. Which services are failing, and how are they connected in the dependency graph?
3. What is the first error in time, and what exception does it carry?
4. Are there infrastructure signals (database connections, cache evictions, node pressure)?
5. Is the problem growing, stable or recovering?

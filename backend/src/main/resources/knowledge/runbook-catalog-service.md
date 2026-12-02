# Runbook: catalog-service

catalog-service serves product pages and prices. It depends on redis-cache and is called by api-gateway for `/api/catalog/*`.
Pricing rules ship as configuration inside each release.

## Symptoms

- `NullPointerException` in `PriceEngine.price` ("Cannot invoke PriceRule.apply because rule is null") right after a deployment.
- api-gateway logs `Upstream error: GET /api/catalog/products -> catalog-service returned 500`.
- Product pages fail while checkout for items already in the cart keeps working.

## Diagnosis

1. Compare the onset with the deployment log: a new catalog-service release in the minutes before the first error is the usual trigger.
2. Check which pricing rules the new release loaded (`/actuator/configprops`) against the previous release.
3. Confirm the failure is per-product (missing rule) rather than global (redis-cache unavailable) by sampling failing product ids.

## Mitigation

- Roll back catalog-service to the previous release (production change, requires approval).
- If rollback is not possible, restore the missing pricing rule through the configuration pipeline (requires approval).
- Enable the static price fallback flag for affected categories while the fix ships (requires approval).

## Verification

- 5xx rate on `/api/catalog/products` returns below 0.5% for 10 minutes.
- No new `NullPointerException` fingerprints from `PriceEngine`.

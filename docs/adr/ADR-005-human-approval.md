# ADR-005: Human approval for remediation; the platform never executes actions

- **Status:** Accepted
- **Date:** 2026-10-09

## Context

AI recommendations can be wrong, and a log line can contain adversarial text (prompt injection). Automated
remediation (restarts, rollbacks, scaling) in production is high-risk.

## Decision

- The platform has **no execution capability**: no shell, database or infrastructure access from the model or
  from the analysis pipeline.
- Every recommendation carries `risk` (LOW/MEDIUM/HIGH) and `requiresApproval`. Both validation layers force
  `requiresApproval=true` and at least MEDIUM risk for anything that changes production (restart, rollback, scale,
  failover, terminate, flush, config changes…). Data-destroying actions (drop/truncate/delete data) are removed.
- Approve/Reject is a recorded decision (who, when, note) stored with the analysis, written to the incident timeline
  and to the audit trail (`AI_RECOMMENDATION_APPROVED/REJECTED`). Engineers still perform the change through their
  normal tooling.

## Consequences

- Clear accountability and a full post-incident record of what was suggested, approved and by whom.
- Autonomous remediation (P3 in the build priority) stays out of scope until guardrails and evaluation are mature.

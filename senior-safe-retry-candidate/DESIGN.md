# Final Design and As Built — Safe Retry

Complete this after the initial-design checkpoint. Keep the architecture description and as-built update together under **800 words**, excluding the diagram and table. Preserve `DESIGN-INITIAL.md` unchanged so an evaluator can compare intent with implementation.

## 1. Final architecture and invariants

Summarize the implemented request-to-database path. Include a small diagram with the trust and transaction boundaries. State the invariants actually enforced and identify whether each is enforced by Java, PostgreSQL, or both.
The retry flow is implemented from the React UI through the Spring Boot API to PostgreSQL.

The authenticated tenant is derived from the bearer token on the server. The browser does not provide a tenant ID.
Invariants:
A tenant can retry only its own task.
A task can transition to RETRY_QUEUED only from FAILED_RETRYABLE.
The expected version must match the locked task version.
One tenant/idempotency key represents one logical retry request.
Reusing the same key with a different fingerprint returns IDEMPOTENCY_KEY_REUSED.
Task, retry attempt, audit event, and outbox record commit atomically.
Concurrent retries of the same task cannot both succeed.
Database uniqueness provides the final arbitration for duplicate idempotency keys.
Correctness is enforced by both Java validation and PostgreSQL constraints/locking.

## 2. API, data model, and concurrency

- Final validation and response behavior:
Invalid requests return 400, missing authentication returns 401, missing/cross-tenant tasks return 404, stale versions and non-retryable tasks return 409.
- Idempotency scope, fingerprint, and replay behavior:
Idempotency keys are unique within the authenticated tenant. The fingerprint contains tenant ID, workflow ID, task ID, and expected version and is SHA-256 hashed. An identical request replays the original result with 200 and replayed=true.
- Task lock/conditional update and version rule:
The retry path obtains a pessimistic write lock on the task and then checks the expected version. The successful retry increments the version by one.
- Tables, foreign keys, unique constraints, and important indexes:
Existing retry, audit, and outbox tables are preserved. A unique index on (tenant_id, idempotency_key) prevents duplicate logical retries under concurrent requests.
- Additive V3–V99 migrations and canonical-table/default compatibility:
The idempotency constraint is introduced using an additive migration. Supplied V1 and V2 migrations remain unchanged.
- Transaction and rollback boundary:
Task update, retry attempt, audit event, and outbox insertion occur in one transaction. An exception after outbox insertion causes the complete transaction to roll back.

## 3. Mitigations as built

Reference concrete code, migrations, tests, metrics, or recovery actions. Mark planned-but-unimplemented controls honestly.

| Failure                                                       | Prevention as built                                                        | Detection                          | Recovery/residual risk                              | Evidence                                            |
| ------------------------------------------------------------- | -------------------------------------------------------------------------- | ---------------------------------- | --------------------------------------------------- | --------------------------------------------------- |
| Simultaneous retries, using either the same or different keys | Task row pessimistic lock + version validation + DB idempotency constraint | 409 response / test assertions     | Client can retry with latest version                | `RetryService`, `TaskRepository`, concurrency tests |
| Same tenant key reused with a different fingerprint           | SHA-256 request fingerprint comparison                                     | `IDEMPOTENCY_KEY_REUSED` 409       | Client must use a new key for a new logical request | `RetryService`, API tests                           |
| Exception at `afterOutboxInserted()`                          | Single database transaction                                                | Test verifies exception            | Entire transaction rolls back                       | failure-injection contract test                     |
| Cross-tenant or workflow/task mismatch                        | Server-derived tenant + locked tenant-scoped task lookup                   | Safe `TASK_NOT_FOUND` 404          | No cross-tenant information exposed                 | `RetryService`, contract tests                      |
| Older task-list response arrives after a newer retry response | Frontend version-aware merge                                               | UI state/version assertion         | Older response is ignored                           | `App.jsx`, frontend test                            |
| Migration succeeds but application rollout fails              | Additive migration preserves existing schema and canonical columns         | Migration/application smoke checks | Roll forward or restore application compatibility   | V3 migration and deployment plan                    |


## 4. Observability, deployment, and rollback

- Metrics/alerts and correlation fields:
Retry success, conflict, idempotency replay, and unexpected error rates should be monitored. Logs should use request/task/attempt correlation identifiers where available.
- Sensitive data that must not be logged:
Bearer tokens, credentials, database credentials, raw authentication material, SQL containing sensitive values, and cross-tenant data must not be logged.
- Migration/mixed-version deployment order:
Apply additive schema migrations before deploying code that depends on them. The V3 migration is backward-compatible with the supplied canonical columns.
- Smoke check and rollback path:
Verify application health, task listing, successful retry, replay, stale-version conflict, and database row counts after deployment.
- Treatment of committed outbox records during rollback:
A committed outbox record remains durable. Application rollback must preserve the outbox contract and ensure the message is eventually processed rather than deleting committed work.

## 5. Plan versus reality

- Initial-design commit: <ACTUAL_INITIAL_DESIGN_COMMIT_SHA>
- Important differences from `DESIGN-INITIAL.md` and why: The final implementation added deterministic concurrency test hooks and a database uniqueness constraint to provide stronger race protection and deterministic verification.
- Rejected approach/trade-off: Application-only exists checks were not considered sufficient because concurrent requests can pass the check simultaneously. Database uniqueness and task locking were therefore used as correctness mechanisms.
- Highest remaining risk: End-to-end production behavior depends on correct outbox consumption and operational monitoring beyond this assignment's transaction boundary.
- First next step before production: Run the complete backend, PostgreSQL integration, frontend, and Compose verification suite and review migration behavior with the deployment process.

## 6. Verification record

- Repository baseline, initial-design, base-at-2:50, and change-at-3:25 commit SHAs (the evaluator records the administrative final SHA):
- Session mode, active blocks, and total active time (also recorded in `SESSION_LOG.md`):
- Backend command and actual result:
- PostgreSQL integration command and actual result:
- Frontend test/build commands and actual results:
- Compose command and actual result:
- Added dependencies and justification, or `None`:
- Incomplete or unverified requirements:

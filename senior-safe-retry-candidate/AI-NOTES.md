# AI Use Notes

AI use or non-use is not scored. Correctness, verification, and your understanding are scored equally either way.

- AI used: yes
- Tools used: ChatGPT
- Areas where AI assisted:
    - Reviewed the supplied retry assignment.
    - Suggested implementation approaches for idempotency and concurrency.
    - Assisted with Spring transaction and PostgreSQL locking design.
    - Assisted with React retry state handling and stale-response protection.
    - Assisted with test-case design.

- Important suggestion accepted:
    - Use a PostgreSQL unique constraint on `(tenant_id, idempotency_key)` as the final idempotency race protection.
    - Use pessimistic task locking to serialize concurrent retries.
    - Keep task, retry attempt, audit, and outbox writes in one transaction.

- Suggestion rejected or corrected:
    - Application-level idempotency checks alone were not treated as sufficient because they are vulnerable to concurrent races.
    - Real sleeps were not used for concurrency coordination.

- How generated code and documentation were verified:
    - Reviewed the implementation against the published assignment contract.
    - Reviewed the retry transaction boundary and concurrency behavior.
    - Ran the available verification commands locally and recorded only actual results.

- Known unverified areas:
    - `<list anything that was genuinely not verified>`
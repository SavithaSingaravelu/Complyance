create unique index ux_retry_attempts_tenant_idempotency_key
    on retry_attempts (tenant_id, idempotency_key);
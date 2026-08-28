package com.complyance.assignment.retry.application;

import com.complyance.assignment.retry.domain.AuditEventEntity;
import com.complyance.assignment.retry.domain.AuditEventRepository;
import com.complyance.assignment.retry.domain.OutboxMessageEntity;
import com.complyance.assignment.retry.domain.OutboxMessageRepository;
import com.complyance.assignment.retry.domain.RetryAttemptEntity;
import com.complyance.assignment.retry.domain.RetryAttemptRepository;
import com.complyance.assignment.retry.domain.RetryConflictException;
import com.complyance.assignment.retry.domain.TaskEntity;
import com.complyance.assignment.retry.domain.TaskNotFoundException;
import com.complyance.assignment.retry.domain.TaskRepository;
import com.complyance.assignment.retry.domain.TaskStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RetryService {

    private static final Pattern IDEMPOTENCY_KEY_PATTERN =
            Pattern.compile(
                    "[A-Za-z0-9][A-Za-z0-9._:-]{7,119}");

    private final TaskRepository taskRepository;
    private final RetryAttemptRepository retryAttemptRepository;
    private final AuditEventRepository auditEventRepository;
    private final OutboxMessageRepository outboxMessageRepository;

    private final RetryFailureInjector failureInjector;
    private final RetryConcurrencyHook concurrencyHook;

    private final TransactionTemplate transactionTemplate;

    public RetryService(
            TaskRepository taskRepository,
            RetryAttemptRepository retryAttemptRepository,
            AuditEventRepository auditEventRepository,
            OutboxMessageRepository outboxMessageRepository,
            RetryFailureInjector failureInjector,
            RetryConcurrencyHook concurrencyHook,
            org.springframework.transaction.PlatformTransactionManager transactionManager) {

        this.taskRepository = taskRepository;
        this.retryAttemptRepository = retryAttemptRepository;
        this.auditEventRepository = auditEventRepository;
        this.outboxMessageRepository = outboxMessageRepository;
        this.failureInjector = failureInjector;
        this.concurrencyHook = concurrencyHook;

        this.transactionTemplate =
                new TransactionTemplate(transactionManager);
    }

    public RetryOutcome retry(RetryCommand command) {

        validate(command);

        /*
         * Fast idempotency lookup.
         */
        var existing =
                retryAttemptRepository
                        .findByTenantIdAndIdempotencyKey(
                                command.tenantId(),
                                command.idempotencyKey());

        if (existing.isPresent()) {
            return replayOrReject(
                    existing.get(),
                    command);
        }

        try {

            /*
             * Everything from task update through outbox
             * creation happens in one transaction.
             */
            return transactionTemplate.execute(
                    status -> accept(command));

        } catch (DataIntegrityViolationException race) {

            /*
             * Two requests may race on the unique
             * tenant + idempotency key constraint.
             *
             * The loser re-reads the committed attempt.
             */
            return transactionTemplate.execute(
                    status ->
                            retryAttemptRepository
                                    .findByTenantIdAndIdempotencyKey(
                                            command.tenantId(),
                                            command.idempotencyKey())
                                    .map(attempt ->
                                            replayOrReject(
                                                    attempt,
                                                    command))
                                    .orElseThrow(() -> race));
        }
    }

    private RetryOutcome accept(
            RetryCommand command) {

        /*
         * Second idempotency check inside
         * the transaction.
         */
        var existing =
                retryAttemptRepository
                        .findByTenantIdAndIdempotencyKey(
                                command.tenantId(),
                                command.idempotencyKey());

        if (existing.isPresent()) {
            return replayOrReject(
                    existing.get(),
                    command);
        }

        concurrencyHook.beforeTaskLock(command);

        /*
         * Critical concurrency point.
         *
         * PESSIMISTIC_WRITE locks the task row.
         */
        TaskEntity task =
                taskRepository
                        .findForRetry(
                                command.taskId(),
                                command.tenantId())
                        .orElseThrow(
                                TaskNotFoundException::new);

        /*
         * Re-check idempotency after obtaining
         * the task lock.
         */
        existing =
                retryAttemptRepository
                        .findByTenantIdAndIdempotencyKey(
                                command.tenantId(),
                                command.idempotencyKey());

        if (existing.isPresent()) {
            return replayOrReject(
                    existing.get(),
                    command);
        }

        /*
         * Prevent cross-workflow access.
         */
        if (!task.getWorkflowId()
                .equals(command.workflowId())) {

            throw new TaskNotFoundException();
        }

        /*
         * Optimistic version check.
         */
        if (task.getVersion()
                != command.expectedVersion()) {

            throw RetryConflictException.staleVersion(
                    command.expectedVersion(),
                    task.getVersion());
        }

        /*
         * Only FAILED_RETRYABLE tasks can be retried.
         */
        if (task.getStatus()
                != TaskStatus.FAILED_RETRYABLE) {

            throw RetryConflictException.notRetryable(
                    task.getStatus());
        }

        concurrencyHook
                .afterTaskLockBeforeWrites(command);

        Instant now = Instant.now();

        String attemptId =
                UUID.randomUUID().toString();

        String fingerprint =
                fingerprint(command);

        int acceptedVersion =
                command.expectedVersion() + 1;

        /*
         * 1. Update task.
         */
        task.queueRetry(now);

        taskRepository.saveAndFlush(task);

        /*
         * 2. Create retry attempt.
         */
        RetryAttemptEntity attempt =
                new RetryAttemptEntity(
                        attemptId,
                        command.tenantId(),
                        task.getWorkflowId(),
                        task.getId(),
                        task.getTitle(),
                        TaskStatus.RETRY_QUEUED,
                        acceptedVersion,
                        command.idempotencyKey(),
                        fingerprint,
                        now);

        retryAttemptRepository.save(attempt);

        /*
         * 3. Audit event.
         */
        auditEventRepository.save(
                new AuditEventEntity(
                        UUID.randomUUID().toString(),
                        command.tenantId(),
                        task.getId(),
                        attemptId,
                        "TASK_RETRY_QUEUED",
                        now));

        /*
         * 4. Outbox message.
         */
        outboxMessageRepository.save(
                new OutboxMessageEntity(
                        UUID.randomUUID().toString(),
                        command.tenantId(),
                        task.getId(),
                        attemptId,
                        "TASK_RETRY_REQUESTED",
                        "{\"taskId\":\""
                                + task.getId()
                                + "\",\"attemptId\":\""
                                + attemptId
                                + "\"}",
                        now));

        /*
         * IMPORTANT:
         *
         * This is deliberately the last operation.
         *
         * If the failure injector throws,
         * the entire transaction rolls back:
         *
         * task
         * retry attempt
         * audit
         * outbox
         */
        failureInjector.afterOutboxInserted();

        return new RetryOutcome(
                task.getId(),
                task.getWorkflowId(),
                task.getTitle(),
                task.getStatus(),
                task.getVersion(),
                attemptId,
                false);
    }

    private RetryOutcome replayOrReject(
            RetryAttemptEntity attempt,
            RetryCommand command) {

        String currentFingerprint =
                fingerprint(command);

        /*
         * Same idempotency key but different
         * request parameters.
         */
        if (!attempt
                .getRequestFingerprint()
                .equals(currentFingerprint)) {

            throw RetryConflictException
                    .reusedKey();
        }

        /*
         * Same key + same fingerprint =
         * idempotent replay.
         */
        return new RetryOutcome(
                attempt.getTaskId(),
                attempt.getWorkflowId(),
                attempt.getTaskTitle(),
                attempt.getAcceptedStatus(),
                attempt.getAcceptedVersion(),
                attempt.getId(),
                true);
    }

    private static void validate(
            RetryCommand command) {

        if (command == null
                || isBlank(command.tenantId())
                || isBlank(command.workflowId())
                || isBlank(command.taskId())
                || command.expectedVersion() < 0
                || command.idempotencyKey() == null
                || !IDEMPOTENCY_KEY_PATTERN
                .matcher(command.idempotencyKey())
                .matches()) {

            throw new com.complyance.assignment.retry.domain
                    .InvalidRetryRequestException(
                    "Retry request validation failed");
        }
    }

    private static boolean isBlank(
            String value) {

        return value == null
                || value.isBlank();
    }

    private static String fingerprint(
            RetryCommand command) {

        String canonical =
                command.tenantId()
                        + "\n"
                        + command.workflowId()
                        + "\n"
                        + command.taskId()
                        + "\n"
                        + command.expectedVersion();

        try {

            byte[] digest =
                    MessageDigest
                            .getInstance("SHA-256")
                            .digest(
                                    canonical.getBytes(
                                            StandardCharsets.UTF_8));

            return HexFormat
                    .of()
                    .formatHex(digest);

        } catch (NoSuchAlgorithmException impossible) {

            throw new IllegalStateException(
                    "SHA-256 is unavailable",
                    impossible);
        }
    }
}
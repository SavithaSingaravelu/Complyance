package com.complyance.assignment.retry.application;

public interface RetryConcurrencyHook {

    default void beforeTaskLock(RetryCommand command) {
    }

    default void afterTaskLockBeforeWrites(RetryCommand command) {
    }
}
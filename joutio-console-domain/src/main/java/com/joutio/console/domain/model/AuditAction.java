package com.joutio.console.domain.model;

/**
 * Action d'exploitation auditée.
 */
public enum AuditAction {
    RETRY_DLQ_SEQUENCE,
    DELETE_DLQ_SEQUENCE,
    CLEAR_DLQ,
    PAUSE_PROCESSOR,
    START_PROCESSOR,
    RESET_PROCESSOR,
    REPLAY_PROCESSOR,
    SPLIT_SEGMENT,
    MERGE_SEGMENT,
    RELEASE_SEGMENT,
    RETRY_DLQ,
    CANCEL_SCHEDULED_EVENT
}

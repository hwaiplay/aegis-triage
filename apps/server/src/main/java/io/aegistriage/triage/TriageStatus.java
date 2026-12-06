package io.aegistriage.triage;

public enum TriageStatus {

    RECEIVED,
    DUPLICATED,
    ANALYZED,
    PENDING_APPROVAL,
    APPROVED,
    REJECTED,
    FALLBACK_COMPLETED
}

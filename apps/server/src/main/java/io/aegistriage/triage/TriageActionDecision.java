package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(name = "TH_TRIAGE_ACTION_DECISION")
class TriageActionDecision {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_ACTION_DECISION_SN")
    Long id;

    @Column(name = "TRIAGE_EVENT_SN", nullable = false)
    Long eventId;

    @Column(name = "TRIAGE_ANALYSIS_SN", nullable = false)
    Long analysisId;

    @Column(name = "ANALYSIS_VERSION_CNT", nullable = false)
    long analysisVersion;

    @Column(name = "TRIAGE_ACTION_SN", nullable = false)
    Long actionId;

    @Column(name = "ACTOR_ID", nullable = false, length = 64)
    String actorId;

    @Column(name = "DECISION_CD", nullable = false, length = 16)
    String decision;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "ACTION_HASH_CN", nullable = false, columnDefinition = "CHAR(64)")
    String actionHash;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "IDEMPOTENCY_KEY_HASH_CN", nullable = false, columnDefinition = "CHAR(64)")
    String keyHash;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "REQUEST_HASH_CN", nullable = false, columnDefinition = "CHAR(64)")
    String requestHash;

    @Column(name = "REQUEST_HASH_VERSION_CD", nullable = false, length = 24)
    String hashVersion;

    @Column(name = "REASON_CN", nullable = false, columnDefinition = "TEXT")
    String reason;

    @Column(name = "EVENT_VERSION_CNT", nullable = false)
    long eventVersion;

    @Column(name = "ACTION_VERSION_CNT", nullable = false)
    long actionVersion;

    @Column(name = "EXECUTION_STATUS_CD", nullable = false, length = 32)
    String executionStatus;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "RETAIN_UNTIL_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant retainUntil;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant decidedAt;

    protected TriageActionDecision() {
    }
}

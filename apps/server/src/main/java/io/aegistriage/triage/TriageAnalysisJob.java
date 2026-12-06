package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 분석 영속 전용. 변경은 같은 패키지의 트랜잭션 조정자에서만 수행.
@Entity
@Table(name = "CT_TRIAGE_ANALYSIS_JOB")
class TriageAnalysisJob {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_ANALYSIS_JOB_SN")
    Long id;

    @Column(name = "TRIAGE_EVENT_SN", nullable = false)
    Long eventId;

    @Column(name = "STATUS_CD", nullable = false, length = 16)
    String status;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "EXECUTION_REQUEST_ID", columnDefinition = "CHAR(36)")
    String executionId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "CLAIM_EXPIRES_DT", columnDefinition = "DATETIME(6)")
    Instant claimExpiresAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "DEADLINE_DT", columnDefinition = "DATETIME(6)")
    Instant deadline;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "CONFIG_SNAPSHOT_CN", columnDefinition = "JSON")
    String snapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "CONTEXT_CN", columnDefinition = "JSON")
    String context;

    @Column(name = "ATTEMPT_CNT", nullable = false)
    int attemptCount;

    @Column(name = "LAST_ERROR_CD", length = 64)
    String reason;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "RETAIN_UNTIL_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant retainUntil;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    long version;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant createdAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LAST_UPDT_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant updatedAt;

    protected TriageAnalysisJob() {
    }
}

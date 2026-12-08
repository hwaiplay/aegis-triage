package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@DynamicUpdate
@Table(name = "CT_TRIAGE_ACTION_EXECUTION")
class TriageActionExecution {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_ACTION_EXECUTION_SN")
    Long id;

    @Column(name = "TRIAGE_ACTION_SN", nullable = false)
    Long actionId;

    @Column(name = "TRIAGE_EVENT_SN", nullable = false)
    Long eventId;

    @Column(name = "TRIAGE_ANALYSIS_SN", nullable = false)
    Long analysisId;

    @Column(name = "ANALYSIS_VERSION_CNT", nullable = false)
    long analysisVersion;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "ACTION_HASH_CN", nullable = false, columnDefinition = "CHAR(64)")
    String actionHash;

    @Column(name = "TRIAGE_ACTION_DECISION_SN", nullable = false)
    Long decisionId;

    @Column(name = "DECISION_CD", nullable = false, length = 16)
    String decision;

    @Column(name = "STATUS_CD", nullable = false, length = 16)
    String status;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "RUN_ID_CN", columnDefinition = "CHAR(36)")
    String runId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LEASE_UNTIL_DT", columnDefinition = "DATETIME(6)")
    Instant leaseUntil;

    @Column(name = "ERROR_CD", length = 64)
    String error;

    @Column(name = "EXTERNAL_ISSUE_SN")
    Long issueNumber;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    long version;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "RETAIN_UNTIL_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant retainUntil;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant createdAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LAST_UPDT_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant updatedAt;

    protected TriageActionExecution() {
    }
}

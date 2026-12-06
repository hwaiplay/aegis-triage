package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 분석 영속 전용. 변경은 같은 패키지의 트랜잭션 조정자에서만 수행.
@Entity
@Table(name = "TB_TRIAGE_AI_BUDGET")
class TriageAiBudget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_AI_BUDGET_SN")
    Long id;

    @Column(name = "SCOPE_CD", nullable = false, length = 16)
    String scope;

    @Column(name = "PERIOD_CD", nullable = false, length = 8)
    String period;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "PERIOD_STARTED_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant periodStartedAt;

    @Column(name = "LIMIT_AMT", nullable = false, precision = 18, scale = 8)
    BigDecimal limit;

    @Column(name = "RESERVED_AMT", nullable = false, precision = 18, scale = 8)
    BigDecimal reserved;

    @Column(name = "SPENT_AMT", nullable = false, precision = 18, scale = 8)
    BigDecimal spent;

    @Column(name = "CALL_CNT", nullable = false)
    long callCount;

    @Column(name = "TRIAGE_ANALYSIS_JOB_SN")
    Long activeJobId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "ACTIVE_EXECUTION_ID", columnDefinition = "CHAR(36)")
    String activeExecutionId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "CLAIM_EXPIRES_DT", columnDefinition = "DATETIME(6)")
    Instant claimExpiresAt;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    long version;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant createdAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LAST_UPDT_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant updatedAt;

    protected TriageAiBudget() {
    }
}

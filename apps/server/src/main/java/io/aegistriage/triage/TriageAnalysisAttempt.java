package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
@Table(name = "CT_TRIAGE_ANALYSIS_ATTEMPT")
class TriageAnalysisAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_ANALYSIS_ATTEMPT_SN")
    Long id;

    @Column(name = "TRIAGE_ANALYSIS_JOB_SN", nullable = false)
    Long jobId;

    @Column(name = "ATTEMPT_CNT", nullable = false)
    int number;

    @Column(name = "STATUS_CD", nullable = false, length = 16)
    String status;

    @Column(name = "DAY_BUDGET_SN", nullable = false)
    Long dayBudgetId;

    @Column(name = "MONTH_BUDGET_SN", nullable = false)
    Long monthBudgetId;

    @Column(name = "RESERVATION_AMT", nullable = false, precision = 18, scale = 8)
    BigDecimal reservation;

    @Convert(converter = YesNoConverter.class)
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "GENERATION_STARTED_YN", nullable = false, columnDefinition = "CHAR(1)")
    boolean generationStarted;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "CLIENT_REQUEST_ID", nullable = false, columnDefinition = "CHAR(36)")
    String clientRequestId;

    @Column(name = "EXTERNAL_REQUEST_ID", length = 128)
    String providerRequestId;

    @Column(name = "EXTERNAL_RESPONSE_ID", length = 128)
    String responseId;

    @Column(name = "RETURNED_MODEL_NM", length = 128)
    String returnedModel;

    @Column(name = "INPUT_TOKEN_CNT")
    Long inputTokens;

    @Column(name = "OUTPUT_TOKEN_CNT")
    Long outputTokens;

    @Column(name = "ACTUAL_COST_AMT", precision = 18, scale = 8)
    BigDecimal actualCost;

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

    protected TriageAnalysisAttempt() {
    }
}

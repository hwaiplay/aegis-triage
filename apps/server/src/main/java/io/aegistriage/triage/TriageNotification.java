package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 분석 영속 전용. 변경은 같은 패키지의 트랜잭션 조정자에서만 수행.
@Entity
@Table(name = "CT_TRIAGE_NOTIFICATION")
class TriageNotification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_NOTIFICATION_SN")
    Long id;

    @Column(name = "TRIAGE_EVENT_SN", nullable = false)
    Long eventId;

    @Column(name = "TRIAGE_ANALYSIS_SN", nullable = false)
    Long analysisId;

    @Column(name = "KIND_CD", nullable = false, length = 16)
    String kind;

    @Column(name = "TARGET_REFERENCE_CN", nullable = false, length = 64)
    String target;

    @Column(name = "STATUS_CD", nullable = false, length = 16)
    String status;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "RETAIN_UNTIL_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant retainUntil;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant createdAt;

    protected TriageNotification() {
    }
}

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

@Entity
@Table(name = "TB_TRIAGE_NOTIFICATION_GATE")
class TriageNotificationGate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_NOTIFICATION_GATE_SN")
    Long id;

    @Column(name = "TARGET_REFERENCE_CN", nullable = false, length = 64)
    String target;

    @Column(name = "TRIAGE_NOTIFICATION_SN")
    Long notificationId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "EXECUTION_ID", columnDefinition = "CHAR(36)")
    String executionId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "CLAIM_EXPIRES_DT", columnDefinition = "DATETIME(6)")
    Instant lease;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "NEXT_ALLOWED_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant nextAllowed;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    long version;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant createdAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LAST_UPDT_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant updatedAt;

    protected TriageNotificationGate() {
    }
}

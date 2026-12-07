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
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.type.SqlTypes;

// 고정 제안은 불변이며 사람의 결정은 실행 상태·버전·보관·수정 시각만 갱신.
@Entity
@DynamicUpdate
@Table(name = "CT_TRIAGE_ACTION")
class TriageAction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_ACTION_SN")
    Long id;

    @Column(name = "TRIAGE_EVENT_SN", nullable = false)
    Long eventId;

    @Column(name = "TRIAGE_ANALYSIS_SN", nullable = false)
    Long analysisId;

    @Column(name = "ANALYSIS_VERSION_CNT", nullable = false)
    long analysisVersion;

    @Column(name = "ACTION_TYPE_CD", nullable = false, length = 32)
    String type;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ACTION_SNAPSHOT_CN", nullable = false, columnDefinition = "JSON")
    String snapshot;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "ACTION_HASH_CN", nullable = false, columnDefinition = "CHAR(64)")
    String hash;

    @Column(name = "EXECUTION_STATUS_CD", nullable = false, length = 32)
    String executionStatus;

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

    protected TriageAction() {
    }
}

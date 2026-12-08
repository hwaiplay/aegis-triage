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
@Table(name = "TM_TRIAGE_ACTION_TARGET")
class TriageActionTarget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_ACTION_TARGET_SN")
    Long id;

    @Column(name = "TARGET_REFERENCE_CN", nullable = false, length = 64)
    String targetRef;

    @Column(name = "PROVIDER_CD", nullable = false, length = 16)
    String provider;

    @Column(name = "DESTINATION_ID_CN", nullable = false, length = 160)
    String destinationId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "REGISTRY_REVISION_CN", nullable = false, columnDefinition = "CHAR(64)")
    String revision;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)")
    Instant createdAt;

    protected TriageActionTarget() {
    }
}

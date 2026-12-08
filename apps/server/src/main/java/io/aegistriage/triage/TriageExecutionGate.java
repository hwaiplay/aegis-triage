package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@DynamicUpdate
@Table(name = "TB_TRIAGE_EXECUTION_GATE")
class TriageExecutionGate {

    @Id
    @Column(name = "TRIAGE_EXECUTION_GATE_SN")
    Long id;

    @Column(name = "ACTIVE_EXECUTION_SN")
    Long activeId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LEASE_UNTIL_DT", columnDefinition = "DATETIME(6)")
    Instant leaseUntil;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "NEXT_PERMIT_DT", columnDefinition = "DATETIME(6)")
    Instant nextPermit;

    @Column(name = "UTC_DAY_DT")
    LocalDate day;

    @Column(name = "PERMIT_CNT", nullable = false)
    int count;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    long version;

    protected TriageExecutionGate() {
    }
}

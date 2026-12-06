package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "TB_TRIAGE_FINGERPRINT")
public class TriageFingerprint {

    public static final Duration COOLDOWN = Duration.ofSeconds(600);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_FINGERPRINT_SN")
    private Long id;

    @Column(name = "TRIAGE_SOURCE_SN", nullable = false, updatable = false)
    private Long sourceId;

    @Column(name = "FINGERPRINT_VERSION_CD", nullable = false, length = 16, updatable = false)
    private String algorithmVersion;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "FINGERPRINT_CN", nullable = false, columnDefinition = "CHAR(64)", updatable = false)
    private String hash;

    @Column(name = "TRIAGE_EVENT_SN")
    private Long representativeId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "COOLDOWN_STARTED_DT", nullable = false, columnDefinition = "DATETIME(6)", updatable = false)
    private Instant startedAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "EXPIRES_DT", nullable = false, columnDefinition = "DATETIME(6)", updatable = false)
    private Instant expiresAt;

    @Column(name = "OCCURRENCE_CNT", nullable = false)
    private long occurrenceCount;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "RETAIN_UNTIL_DT", nullable = false, columnDefinition = "DATETIME(6)")
    private Instant retainUntil;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    private long version;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)", updatable = false)
    private Instant createdAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LAST_UPDT_DT", nullable = false, columnDefinition = "DATETIME(6)")
    private Instant updatedAt;

    protected TriageFingerprint() {
    }

    public static TriageFingerprint open(Long sourceId, String algorithmVersion, String hash, Instant now) {

        TriageFingerprint group = new TriageFingerprint();
        group.sourceId = Objects.requireNonNull(sourceId);
        group.algorithmVersion = Objects.requireNonNull(algorithmVersion);
        group.hash = Objects.requireNonNull(hash);
        group.startedAt = now.truncatedTo(ChronoUnit.MICROS);
        group.expiresAt = group.startedAt.plus(COOLDOWN);
        group.retainUntil = group.startedAt.plus(30, ChronoUnit.DAYS);
        group.occurrenceCount = 1;
        group.createdAt = group.startedAt;
        group.updatedAt = group.startedAt;
        return group;
    }

    public void connectRepresentative(TriageEvent event) {

        if (representativeId != null || event.getId() == null || !id.equals(event.getFingerprintId())
                || !sourceId.equals(event.getSource().getId()) || event.getStatus() != TriageStatus.RECEIVED) {
            throw new IllegalStateException("Invalid fingerprint representative connection");
        }
        representativeId = event.getId();
    }

    public void recordOccurrence(Instant now) {

        if (representativeId == null || !isActiveAt(now)) {
            throw new IllegalStateException("Fingerprint group is not active");
        }
        occurrenceCount = Math.addExact(occurrenceCount, 1);
        Instant deadline = now.plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS);
        retainUntil = deadline.isAfter(retainUntil) ? deadline : retainUntil;
        updatedAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    public boolean isActiveAt(Instant now) {

        return !now.isBefore(startedAt) && now.isBefore(expiresAt);
    }

    public void recordAnalysis(Instant now) {

        Instant deadline = now.plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS);
        retainUntil = deadline.isAfter(retainUntil) ? deadline : retainUntil;
        updatedAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    public Long getId() {

        return id;
    }

    public Long getSourceId() {

        return sourceId;
    }

    public Long getRepresentativeId() {

        return representativeId;
    }

    public long getOccurrenceCount() {

        return occurrenceCount;
    }

    public void recordApprovalRequest(Instant now, Instant minimumRetention) {

        recordAnalysis(now);
        retainUntil = minimumRetention.isAfter(retainUntil) ? minimumRetention : retainUntil;
    }

    public Instant getRetainUntil() {

        return retainUntil;
    }

    public Instant getExpiresAt() {

        return expiresAt;
    }

    public long getVersion() {

        return version;
    }
}

package io.aegistriage.triage;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "CT_TRIAGE_EVENT")
public class TriageEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_EVENT_SN")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "TRIAGE_SOURCE_SN",
            nullable = false,
            updatable = false,
            foreignKey = @ForeignKey(name = "FK_CT_TRIAGE_EVENT_TM_TRIAGE_SOURCE"))
    private TriageSource source;

    @Column(name = "SOURCE_EVENT_ID", nullable = false, length = 128, updatable = false)
    private String sourceEventId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "EVENT_ID_ORIGIN_CD", nullable = false, length = 16, updatable = false)
    private EventIdOrigin idOrigin;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "EVENT_TYPE_CD", nullable = false, length = 24, updatable = false)
    private TriageEventType eventType;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "HTTP_STATUS_CD", columnDefinition = "CHAR(3)", updatable = false)
    private String httpStatus;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "PAYLOAD_HASH_CN", nullable = false, columnDefinition = "CHAR(64)", updatable = false)
    private String payloadHash;

    @Column(name = "PAYLOAD_HASH_VERSION_CD", nullable = false, length = 16, updatable = false)
    private String payloadHashVersion;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "OCCURRED_DT", nullable = false, columnDefinition = "DATETIME(6)", updatable = false)
    private Instant occurredAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "SANITIZED_PAYLOAD_CN", nullable = false, columnDefinition = "JSON", updatable = false)
    private String sanitizedPayload;

    @Convert(converter = YesNoConverter.class)
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "TRUNCATED_YN", nullable = false, columnDefinition = "CHAR(1)")
    private boolean truncated;

    @Column(name = "TRIAGE_FINGERPRINT_SN")
    private Long fingerprintId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "STATUS_CD", nullable = false, length = 32)
    private TriageStatus status;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "RETAIN_UNTIL_DT", nullable = false, columnDefinition = "DATETIME(6)")
    private Instant retainUntil;

    @Version
    @Column(name = "VERSION_CNT", nullable = false)
    private long version;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)", updatable = false)
    private Instant receivedAt;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "LAST_UPDT_DT", nullable = false, columnDefinition = "DATETIME(6)")
    private Instant updatedAt;

    protected TriageEvent() {
    }

    // 인증과 마스킹을 마친 내부 데이터 전용 생성 경계
    public static TriageEvent receive(
            TriageSource source,
            String sourceEventId,
            EventIdOrigin idOrigin,
            TriageEventType eventType,
            String httpStatus,
            String payloadHash,
            String payloadHashVersion,
            Instant occurredAt,
            String sanitizedPayload,
            boolean truncated,
            Instant receivedAt) {

        TriageEvent event = new TriageEvent();
        event.source = Objects.requireNonNull(source);
        event.sourceEventId = Objects.requireNonNull(sourceEventId);
        event.idOrigin = Objects.requireNonNull(idOrigin);
        event.eventType = Objects.requireNonNull(eventType);
        event.httpStatus = httpStatus;
        event.payloadHash = Objects.requireNonNull(payloadHash);
        event.payloadHashVersion = Objects.requireNonNull(payloadHashVersion);
        event.occurredAt = Objects.requireNonNull(occurredAt).truncatedTo(ChronoUnit.MICROS);
        event.sanitizedPayload = Objects.requireNonNull(sanitizedPayload);
        event.truncated = truncated;
        event.status = TriageStatus.RECEIVED;
        event.receivedAt = Objects.requireNonNull(receivedAt).truncatedTo(ChronoUnit.MICROS);
        event.updatedAt = event.receivedAt;
        event.retainUntil = event.receivedAt.plus(30, ChronoUnit.DAYS);
        return event;
    }

    public void connectBeforeReceipt(TriageFingerprint group) {

        if (id != null || fingerprintId != null || !source.getId().equals(group.getSourceId())) {
            throw new IllegalStateException("Fingerprint must be connected before event insertion");
        }
        fingerprintId = Objects.requireNonNull(group.getId());
    }

    public void markDuplicated(Instant now) {

        if (id == null || fingerprintId == null || status != TriageStatus.RECEIVED || version != 0) {
            throw new IllegalStateException("Only a newly received event can be duplicated");
        }
        status = TriageStatus.DUPLICATED;
        updatedAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    public void finishAnalysis(boolean fallback, Instant now) {

        if (id == null || status != TriageStatus.RECEIVED) {
            throw new IllegalStateException("Only a received representative can finish analysis");
        }
        status = fallback ? TriageStatus.FALLBACK_COMPLETED : TriageStatus.ANALYZED;
        updatedAt = now.truncatedTo(ChronoUnit.MICROS);
        Instant deadline = updatedAt.plus(30, ChronoUnit.DAYS);
        retainUntil = deadline.isAfter(retainUntil) ? deadline : retainUntil;
    }

    public void requestApproval(Instant now, Instant minimumRetention) {

        if (id == null || status != TriageStatus.ANALYZED) {
            throw new IllegalStateException("Only an analyzed event can request approval");
        }
        status = TriageStatus.PENDING_APPROVAL;
        updatedAt = now.truncatedTo(ChronoUnit.MICROS);
        Instant deadline = updatedAt.plus(30, ChronoUnit.DAYS);
        deadline = minimumRetention.isAfter(deadline) ? minimumRetention : deadline;
        retainUntil = deadline.isAfter(retainUntil) ? deadline : retainUntil;
    }

    public Long getId() {

        return id;
    }

    public void decide(boolean approved, Instant now, Instant minimumRetention) {

        if (status != TriageStatus.PENDING_APPROVAL) {
            throw new IllegalStateException("Only a pending event can receive an operator decision");
        }
        status = approved ? TriageStatus.APPROVED : TriageStatus.REJECTED;
        updatedAt = now.truncatedTo(ChronoUnit.MICROS);
        Instant deadline = updatedAt.plus(30, ChronoUnit.DAYS);
        retainUntil = deadline.isAfter(retainUntil) ? deadline : retainUntil;
        retainUntil = minimumRetention.isAfter(retainUntil) ? minimumRetention : retainUntil;
    }

    public Long getFingerprintId() {

        return fingerprintId;
    }

    public TriageSource getSource() {

        return source;
    }

    public String getSourceEventId() {

        return sourceEventId;
    }

    public EventIdOrigin getIdOrigin() {

        return idOrigin;
    }

    public String getPayloadHash() {

        return payloadHash;
    }

    public String getPayloadHashVersion() {

        return payloadHashVersion;
    }

    public TriageStatus getStatus() {

        return status;
    }

    public Instant getOccurredAt() {

        return occurredAt;
    }

    public String getSanitizedPayload() {

        return sanitizedPayload;
    }

    public boolean isTruncated() {

        return truncated;
    }

    public Instant getReceivedAt() {

        return receivedAt;
    }

    public Instant getRetainUntil() {

        return retainUntil;
    }

    public long getVersion() {

        return version;
    }

}

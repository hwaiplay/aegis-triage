package io.aegistriage.triage;

import jakarta.persistence.Column;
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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(name = "TH_TRIAGE_EVENT_STATE")
public class TriageEventState {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TRIAGE_EVENT_STATE_SN")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "TRIAGE_EVENT_SN",
            nullable = false,
            updatable = false,
            foreignKey = @ForeignKey(name = "FK_TH_TRIAGE_EVENT_STATE_CT_TRIAGE_EVENT"))
    private TriageEvent event;

    @Column(name = "EVENT_VERSION_CNT", nullable = false, updatable = false)
    private long eventVersion;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "PREVIOUS_STATUS_CD", nullable = true, length = 32, updatable = false)
    private TriageStatus previousStatus;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "STATUS_CD", nullable = false, length = 32, updatable = false)
    private TriageStatus status;

    @Column(name = "REASON_CD", nullable = false, length = 64, updatable = false)
    private String reasonCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "ACTOR_TYPE_CD", nullable = false, length = 16, updatable = false)
    private ActorType actorType;

    @Column(name = "ACTOR_ID", nullable = false, length = 64, updatable = false)
    private String actorId;

    @Column(name = "TRIAGE_ACTION_DECISION_SN", updatable = false)
    private Long actionDecisionId;

    @JdbcTypeCode(SqlTypes.TIMESTAMP)
    @Column(name = "FRST_REGIST_DT", nullable = false, columnDefinition = "DATETIME(6)", updatable = false)
    private Instant createdAt;

    protected TriageEventState() {
    }

    public static TriageEventState received(TriageEvent event) {

        if (event.getStatus() != TriageStatus.RECEIVED || event.getVersion() != 0) {
            throw new IllegalArgumentException("최초 접수 이벤트만 초기 이력을 만들 수 있습니다.");
        }
        TriageEventState state = new TriageEventState();
        state.event = Objects.requireNonNull(event);
        state.eventVersion = 0;
        state.status = TriageStatus.RECEIVED;
        state.reasonCode = "EVENT_RECEIVED";
        state.actorType = ActorType.SYSTEM;
        state.actorId = "triage-server";
        state.createdAt = event.getReceivedAt().truncatedTo(ChronoUnit.MICROS);
        return state;
    }

    public static TriageEventState duplicated(TriageEvent event, Instant now) {

        if (event.getStatus() != TriageStatus.DUPLICATED || event.getVersion() != 1) {
            throw new IllegalStateException("Duplicated history requires the flushed first transition");
        }
        TriageEventState state = new TriageEventState();
        state.event = event;
        state.eventVersion = event.getVersion();
        state.previousStatus = TriageStatus.RECEIVED;
        state.status = TriageStatus.DUPLICATED;
        state.reasonCode = "FINGERPRINT_DUPLICATED";
        state.actorType = ActorType.SYSTEM;
        state.actorId = "triage-server";
        state.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        return state;
    }

    public static TriageEventState analysisFinished(TriageEvent event, String reason, Instant now) {

        if ((event.getStatus() != TriageStatus.ANALYZED && event.getStatus() != TriageStatus.FALLBACK_COMPLETED)
                || event.getVersion() < 1 || !reason.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new IllegalStateException("Analysis history requires a flushed valid transition");
        }
        TriageEventState state = new TriageEventState();
        state.event = event;
        state.eventVersion = event.getVersion();
        state.previousStatus = TriageStatus.RECEIVED;
        state.status = event.getStatus();
        state.reasonCode = reason;
        state.actorType = ActorType.SYSTEM;
        state.actorId = "triage-analysis";
        state.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        return state;
    }

    public Long getId() {

        return id;
    }

    public static TriageEventState approvalRequested(TriageEvent event, Instant now) {

        if (event.getStatus() != TriageStatus.PENDING_APPROVAL || event.getVersion() < 2) {
            throw new IllegalStateException("Approval request history requires the flushed transition");
        }
        TriageEventState state = new TriageEventState();
        state.event = event;
        state.eventVersion = event.getVersion();
        state.previousStatus = TriageStatus.ANALYZED;
        state.status = TriageStatus.PENDING_APPROVAL;
        state.reasonCode = "APPROVAL_REQUESTED";
        state.actorType = ActorType.SYSTEM;
        state.actorId = "triage-approval";
        state.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        return state;
    }

    public long getEventVersion() {

        return eventVersion;
    }

    static TriageEventState decided(TriageEvent event, long decisionId, String actorId, Instant now) {

        if ((event.getStatus() != TriageStatus.APPROVED && event.getStatus() != TriageStatus.REJECTED)
                || event.getVersion() < 3) {
            throw new IllegalStateException("Decision history requires a flushed decision");
        }
        TriageEventState state = new TriageEventState();
        state.event = event;
        state.eventVersion = event.getVersion();
        state.previousStatus = TriageStatus.PENDING_APPROVAL;
        state.status = event.getStatus();
        state.reasonCode = "OPERATOR_" + event.getStatus().name();
        state.actorType = ActorType.OPERATOR;
        state.actorId = actorId;
        state.actionDecisionId = decisionId;
        state.createdAt = now;
        return state;
    }

    public TriageStatus getPreviousStatus() {

        return previousStatus;
    }

    public TriageStatus getStatus() {

        return status;
    }

    public Instant getCreatedAt() {

        return createdAt;
    }

}

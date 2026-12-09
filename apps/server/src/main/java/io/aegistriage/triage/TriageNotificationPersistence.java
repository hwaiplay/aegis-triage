package io.aegistriage.triage;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 알림 발송 허가와 결과만 저장. 외부 요청은 이 경계 밖에서 수행. */
@Repository
@Profile("db")
public class TriageNotificationPersistence {

    private final EntityManager entityManager;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public TriageNotificationPersistence(EntityManager entityManager, PlatformTransactionManager manager, Clock clock) {

        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(manager);
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<Long> candidates(long afterId) {

        return entityManager.createQuery("select notification.id from TriageNotification notification "
                + "where notification.status = 'PENDING' and notification.id > :after "
                + "order by notification.id", Long.class).setParameter("after", afterId)
                .setMaxResults(10).getResultList();
    }

    public void recoverExpired() {

        transactions.executeWithoutResult(transaction -> {
            TriageNotificationGate gate = gate();
            Instant now = now();
            if (gate.notificationId != null && !gate.lease.isAfter(now)) {
                Locked locked = lock(gate.notificationId);
                if (locked != null && "RUNNING".equals(locked.notification.status)
                        && gate.executionId.equals(locked.notification.executionId)) {
                    complete(locked.notification, "UNKNOWN", "LEASE_EXPIRED", now, null);
                }
                release(gate, now.plusSeconds(1), now);
            }
        });
    }

    public Claim claim(long id, Duration leaseDuration) {

        return transactions.execute(transaction -> {
            TriageNotificationGate gate = gate();
            Instant now = now();
            if (gate.notificationId != null || gate.nextAllowed.isAfter(now)) {
                return null;
            }
            Locked locked = lock(id);
            if (locked == null) {
                return null;
            }
            TriageNotification notification = locked.notification;
            if (!"PENDING".equals(notification.status)
                    || notification.nextAttempt != null && notification.nextAttempt.isAfter(now)) {
                return null;
            }
            String blocked = blocked(locked, now);
            if (blocked != null || notification.attemptCount >= 3) {
                complete(notification, "FAILED", blocked == null ? "ATTEMPTS_EXHAUSTED" : blocked, now, null);
                return null;
            }
            TriageAnalysis analysis = entityManager.find(TriageAnalysis.class, notification.analysisId);
            List<TriageAction> actions = entityManager.createQuery("select action from TriageAction action "
                    + "where action.eventId = :event", TriageAction.class)
                    .setParameter("event", locked.event.getId()).setLockMode(LockModeType.PESSIMISTIC_READ)
                    .setMaxResults(1).getResultList();
            TriageAction action = actions.isEmpty() ? null : actions.getFirst();
            boolean fallback = "FALLBACK".equals(notification.kind);
            if (analysis == null || !analysis.eventId.equals(locked.event.getId())
                    || !analysis.kind.equals(fallback ? "FALLBACK" : "AI")
                    || fallback && locked.event.getStatus() != TriageStatus.FALLBACK_COMPLETED
                    || !fallback && (action == null || !action.analysisId.equals(analysis.id)
                        || action.analysisVersion != analysis.analysisVersion
                        || !List.of(TriageStatus.PENDING_APPROVAL, TriageStatus.APPROVED, TriageStatus.REJECTED)
                            .contains(locked.event.getStatus()))) {
                complete(notification, "FAILED", "STORED_NOTIFICATION_INVALID", now, null);
                return null;
            }
            TriageAnalysisJob job = entityManager.find(TriageAnalysisJob.class, analysis.jobId);
            notification.status = "RUNNING";
            notification.executionId = UUID.randomUUID().toString();
            notification.lease = now.plus(leaseDuration);
            notification.nextAttempt = null;
            notification.error = null;
            notification.updatedAt = now;
            gate.notificationId = notification.id;
            gate.executionId = notification.executionId;
            gate.lease = notification.lease;
            gate.updatedAt = now;
            entityManager.flush();
            return new Claim(notification.id, locked.event.getId(), notification.executionId, notification.version,
                    notification.lease, notification.attemptCount, new Message(notification.kind,
                        locked.source.getServiceName(), locked.source.getEnvironmentCode(),
                        locked.event.getStatus().name(), locked.event.getVersion(), locked.event.getOccurredAt(),
                        locked.group == null ? 1 : locked.group.getOccurrenceCount(), analysis.id,
                        analysis.analysisVersion, analysis.result, analysis.reason,
                        job == null ? null : job.context, job == null ? null : job.snapshot,
                        action == null ? null : action.id, action == null ? null : action.version,
                        action == null ? null : action.snapshot, action == null ? null : action.hash),
                    notification.payload, notification.payloadHash);
        });
    }

    public Claim freeze(Claim claim, String payload) {

        if (payload == null || !StandardCharsets.UTF_8.newEncoder().canEncode(payload)
                || payload.getBytes(StandardCharsets.UTF_8).length > 16384) {
            throw new IllegalArgumentException("INVALID_NOTIFICATION_PAYLOAD");
        }
        return transactions.execute(transaction -> {
            TriageNotificationGate gate = gate();
            Locked locked = lock(claim.notificationId());
            if (!current(gate, locked, claim, now())) {
                return null;
            }
            TriageNotification notification = locked.notification;
            if (notification.payload == null) {
                notification.payload = payload;
                notification.payloadHash = hash(payload);
                notification.updatedAt = now();
                entityManager.flush();
            }
            return new Claim(claim.notificationId(), claim.eventId(), claim.executionId(),
                    notification.version,
                    claim.lease(), claim.attemptCount(), claim.message(), notification.payload, notification.payloadHash);
        });
    }

    public static String hash(String payload) {

        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE");
        }
    }

    public Claim authorize(Claim claim) {

        return transactions.execute(transaction -> {
            TriageNotificationGate gate = gate();
            Locked locked = lock(claim.notificationId());
            Instant now = now();
            if (!current(gate, locked, claim, now)) {
                return null;
            }
            String blocked = blocked(locked, now);
            if (blocked != null) {
                complete(locked.notification, "FAILED", blocked, now, null);
                release(gate, now.plusSeconds(1), now);
                return null;
            }
            TriageNotification notification = locked.notification;
            if (notification.payload == null || !hash(notification.payload).equals(notification.payloadHash)) {
                complete(notification, "FAILED", "STORED_NOTIFICATION_INVALID", now, null);
                release(gate, now.plusSeconds(1), now);
                return null;
            }
            notification.attemptCount++;
            notification.sendStarted = now;
            notification.updatedAt = now;
            gate.nextAllowed = now.plusSeconds(1);
            gate.updatedAt = now;
            entityManager.flush();
            return new Claim(notification.id, claim.eventId(), claim.executionId(), notification.version,
                    notification.lease, notification.attemptCount, claim.message(),
                    notification.payload, notification.payloadHash);
        });
    }

    public boolean finish(Claim claim, Outcome outcome) {

        return Boolean.TRUE.equals(transactions.execute(transaction -> {
            TriageNotificationGate gate = gate();
            Locked locked = lock(claim.notificationId());
            Instant now = now();
            if (!current(gate, locked, claim, now)) {
                return false;
            }
            TriageNotification notification = locked.notification;
            boolean retry = outcome.kind() == Result.RETRY && notification.attemptCount < 3;
            Instant next = retry ? now.plus(outcome.retryAfter()) : null;
            String status = retry ? "PENDING" : outcome.kind() == Result.SENT ? "SENT"
                    : outcome.kind() == Result.UNKNOWN ? "UNKNOWN" : "FAILED";
            complete(notification, status, outcome.kind() == Result.SENT ? null : outcome.reasonCode(), now, next);
            // 결과 정산 이후에도 1초 여유를 둬 지연된 첫 POST와 다음 POST의 간격을 보장.
            Instant gateNext = now.plusSeconds(1);
            if (outcome.kind() == Result.RETRY) {
                Instant providerNext = now.plus(outcome.retryAfter());
                gateNext = providerNext.isAfter(gateNext) ? providerNext : gateNext;
            }
            release(gate, gateNext, now);
            entityManager.flush();
            return true;
        }));
    }

    private String blocked(Locked locked, Instant now) {

        if (!locked.source.isEnabled() || locked.source.getDisabledAt() != null) {
            return "SOURCE_DISABLED";
        }
        Instant retained = locked.group == null ? locked.event.getRetainUntil() : locked.group.getRetainUntil();
        if (!retained.isAfter(now)) {
            return "EVENT_EXPIRED";
        }
        if (locked.group != null && !locked.event.getId().equals(locked.group.getRepresentativeId())
                || locked.event.getStatus() == TriageStatus.DUPLICATED) {
            return "STORED_NOTIFICATION_INVALID";
        }
        return null;
    }

    private boolean current(TriageNotificationGate gate, Locked locked, Claim claim, Instant now) {

        return locked != null && claim.notificationId() == locked.notification.id
                && claim.executionId().equals(gate.executionId)
                && Long.valueOf(claim.notificationId()).equals(gate.notificationId)
                && "RUNNING".equals(locked.notification.status)
                && claim.executionId().equals(locked.notification.executionId)
                && claim.version() == locked.notification.version
                && locked.notification.lease.isAfter(now) && gate.lease.isAfter(now);
    }

    private TriageNotificationGate gate() {

        return entityManager.createQuery("select gate from TriageNotificationGate gate "
                + "where gate.target = 'operator-review'", TriageNotificationGate.class)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getSingleResult();
    }

    private Locked lock(long id) {

        TriageNotification found = entityManager.find(TriageNotification.class, id);
        if (found == null) {
            return null;
        }
        TriageEvent initial = entityManager.find(TriageEvent.class, found.eventId);
        if (initial == null) {
            return null;
        }
        TriageSource source = entityManager.find(TriageSource.class, initial.getSource().getId(),
                LockModeType.PESSIMISTIC_WRITE);
        entityManager.refresh(source, LockModeType.PESSIMISTIC_WRITE);
        TriageFingerprint group = initial.getFingerprintId() == null ? null
                : entityManager.find(TriageFingerprint.class, initial.getFingerprintId(),
                    LockModeType.PESSIMISTIC_WRITE);
        if (group != null) {
            entityManager.refresh(group, LockModeType.PESSIMISTIC_WRITE);
        }
        entityManager.detach(initial);
        TriageEvent event = entityManager.find(TriageEvent.class, found.eventId, LockModeType.PESSIMISTIC_WRITE);
        if (event == null) {
            return null;
        }
        entityManager.refresh(event, LockModeType.PESSIMISTIC_WRITE);
        entityManager.detach(found);
        TriageNotification notification = entityManager.find(TriageNotification.class, id,
                LockModeType.PESSIMISTIC_WRITE);
        return notification == null ? null : new Locked(source, group, event, notification);
    }

    private void complete(TriageNotification notification, String status, String reason, Instant now, Instant next) {

        notification.status = status;
        notification.error = reason;
        notification.sentAt = "SENT".equals(status) ? now : null;
        notification.executionId = null;
        notification.lease = null;
        notification.nextAttempt = next;
        notification.updatedAt = now;
    }

    private void release(TriageNotificationGate gate, Instant next, Instant now) {

        gate.notificationId = null;
        gate.executionId = null;
        gate.lease = null;
        gate.nextAllowed = next.isAfter(gate.nextAllowed) ? next : gate.nextAllowed;
        gate.updatedAt = now;
    }

    private Instant now() {

        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private record Locked(TriageSource source, TriageFingerprint group, TriageEvent event,
            TriageNotification notification) {
    }

    public record Message(String kind, String service, String environment, String eventStatus, long eventVersion,
            Instant occurredAt, long occurrenceCount, long analysisId, long analysisVersion,
            String resultJson, String reasonCode, String contextJson, String configJson,
            Long actionId, Long actionVersion, String actionJson, String actionHash) {
    }

    public record Claim(long notificationId, long eventId, String executionId, long version,
            Instant lease, int attemptCount, Message message, String payloadJson, String payloadHash) {

        public Claim(long notificationId, long eventId, String executionId, long version,
                Instant lease, int attemptCount, Message message) {

            this(notificationId, eventId, executionId, version, lease, attemptCount, message, null, null);
        }
    }

    public enum Result { SENT, FAILED, UNKNOWN, RETRY }

    public record Outcome(Result kind, String reasonCode, Duration retryAfter) {

        public Outcome {

            if (kind == null || reasonCode != null && !reasonCode.matches("[A-Z_]{1,64}")
                    || kind == Result.RETRY && (retryAfter == null || retryAfter.toSeconds() < 1
                        || retryAfter.toSeconds() > 300)) {
                throw new IllegalArgumentException("INVALID_DELIVERY_OUTCOME");
            }
        }
    }
}

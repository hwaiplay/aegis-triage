package io.aegistriage.triage;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 외부 쓰기 허가·결과만 짧게 커밋. 네트워크 요청과 전체 재시도 없음. */
@Repository
@Profile("db")
public class TriageExecutionPersistence {

    private final EntityManager entityManager;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public TriageExecutionPersistence(EntityManager entityManager, PlatformTransactionManager manager, Clock clock) {

        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(manager);
        this.clock = clock;
    }

    public boolean register(String targetRef, String provider, String destination, String revision) {

        return Boolean.TRUE.equals(transactions.execute(transaction -> {
            List<TriageActionTarget> rows = targets(targetRef);
            if (!rows.isEmpty()) {
                return matches(rows.getFirst(), provider, destination, revision);
            }
            TriageActionTarget target = new TriageActionTarget();
            target.targetRef = targetRef;
            target.provider = provider;
            target.destinationId = destination;
            target.revision = revision;
            target.createdAt = now();
            entityManager.persist(target);
            entityManager.flush();
            return true;
        }));
    }

    @Transactional(readOnly = true)
    public boolean registered(String targetRef, String provider, String destination, String revision) {

        List<TriageActionTarget> rows = targets(targetRef);
        return rows.size() == 1 && matches(rows.getFirst(), provider, destination, revision);
    }

    @Transactional(readOnly = true)
    public List<Long> candidates() {

        return entityManager.createQuery("select execution.id from TriageActionExecution execution "
                + "where execution.status='WAITING' or (execution.status='RUNNING' "
                + "and execution.leaseUntil<=:now) order by case when execution.status='RUNNING' then 0 else 1 end, "
                + "execution.id", Long.class)
                .setParameter("now", now()).setMaxResults(10).getResultList();
    }

    public Permit claim(long id, Authority authority, Duration lease, int dailyLimit, Predicate<Review> validator) {

        return transactions.execute(transaction -> {
            Locked locked = lock(id);
            if (locked == null) {
                return null;
            }
            var execution = locked.execution();
            Instant now = now();
            if ("RUNNING".equals(execution.status)) {
                if (!execution.leaseUntil.isAfter(now)) {
                    finish(locked, "UNKNOWN", "LEASE_EXPIRED", null, false, now);
                }
                return null;
            }
            if (!"WAITING".equals(execution.status)) {
                return null;
            }
            TriageEvent event = locked.event();
            TriageSource source = locked.source();
            TriageAction action = locked.action();
            TriageActionDecision decision = entityManager.find(TriageActionDecision.class, execution.decisionId);
            TriageAnalysis analysis = entityManager.find(TriageAnalysis.class, execution.analysisId,
                    LockModeType.PESSIMISTIC_READ);
            TriageAnalysisJob job = analysis == null ? null : entityManager.find(TriageAnalysisJob.class, analysis.jobId);
            String reason = null;
            if (!authority.enabled() || !authority.sources().contains(source.getSourceCode())
                    || !"SADARI".equals(source.getProjectCode()) || !"prod".equals(source.getEnvironmentCode())
                    || !source.isEnabled() || source.getDisabledAt() != null) {
                reason = "AUTHORITY_REVOKED";
            } else if (!retention(locked).isAfter(now)) {
                reason = "RETENTION_EXPIRED";
            } else if (decision != null && !authority.actorId().equals(decision.actorId)) {
                reason = "ACTOR_AUTHORITY_REVOKED";
            } else if (locked.group() == null || event.getStatus() != TriageStatus.APPROVED
                    || !event.getId().equals(locked.group().getRepresentativeId())
                    || !"WAITING".equals(action.executionStatus)
                    || action.version != 1 || decision == null || !"APPROVED".equals(decision.decision)
                    || !decision.eventId.equals(event.getId()) || !decision.actionId.equals(action.id)
                    || !decision.actionHash.equals(action.hash) || !execution.actionHash.equals(action.hash)
                    || analysis == null || !"AI".equals(analysis.kind) || job == null
                    || !validator.test(new Review(event.getId(), analysis.id, analysis.analysisVersion,
                        analysis.result, job.context, job.snapshot, action.snapshot, action.hash))) {
                reason = "ACTION_NOT_ELIGIBLE";
            }
            TriageExecutionGate gate = gate();
            if (reason != null) {
                finish(locked, "FAILED", reason, null, false, now);
                return null;
            }
            if (gate.activeId != null || gate.nextPermit != null && gate.nextPermit.isAfter(now)) {
                return null;
            }
            var day = now.atOffset(ZoneOffset.UTC).toLocalDate();
            if (gate.day != null && day.isBefore(gate.day)) {
                finish(locked, "FAILED", "CLOCK_ROLLBACK", null, false, now);
                return null;
            }
            if (gate.day == null || day.isAfter(gate.day)) {
                gate.day = day;
                gate.count = 0;
            }
            if (gate.count >= dailyLimit) {
                finish(locked, "FAILED", "DAILY_LIMIT", null, false, now);
                return null;
            }
            execution.status = "RUNNING";
            execution.runId = UUID.randomUUID().toString();
            execution.leaseUntil = now.plus(lease);
            execution.updatedAt = now;
            action.executionStatus = "RUNNING";
            action.updatedAt = now;
            gate.activeId = execution.id;
            gate.leaseUntil = execution.leaseUntil;
            gate.count++;
            entityManager.flush();
            return new Permit(execution.id, event.getId(), execution.runId, execution.version,
                    execution.leaseUntil, action.snapshot, action.hash);
        });
    }

    public boolean complete(Permit permit, Result result) {

        if (result == null || !Set.of("SUCCEEDED", "FAILED", "UNKNOWN").contains(result.status())
                || result.reason() == null || !result.reason().matches("[A-Z_]{1,64}")
                || ("SUCCEEDED".equals(result.status())
                    ? result.issueNumber() == null || result.issueNumber() <= 0 : result.issueNumber() != null)) {
            throw new IllegalArgumentException("INVALID_EXECUTION_RESULT");
        }
        return Boolean.TRUE.equals(transactions.execute(transaction -> {
            Locked locked = lock(permit.id());
            if (locked == null) {
                return false;
            }
            TriageActionExecution execution = locked.execution();
            if (!"RUNNING".equals(execution.status) || !permit.runId().equals(execution.runId)
                    || permit.version() != execution.version) {
                return false;
            }
            Instant now = now();
            if (!execution.leaseUntil.isAfter(now)) {
                finish(locked, "UNKNOWN", "LEASE_EXPIRED", null, false, now);
                return false;
            }
            finish(locked, result.status(), result.reason(), result.issueNumber(),
                    !"UNKNOWN".equals(result.status()), now);
            return true;
        }));
    }

    @Transactional(readOnly = true)
    public View view(long eventId) {

        List<TriageActionExecution> rows = entityManager.createQuery("select execution from TriageActionExecution "
                + "execution where execution.eventId=:event", TriageActionExecution.class)
                .setParameter("event", eventId).setMaxResults(1).getResultList();
        if (rows.isEmpty()) {
            return null;
        }
        var value = rows.getFirst();
        return new View(value.id, value.version, value.status, value.error, value.issueNumber,
                value.updatedAt, value.runId);
    }

    private Locked lock(long id) {

        TriageActionExecution found = entityManager.find(TriageActionExecution.class, id);
        if (found == null) {
            return null;
        }
        long eventId = found.eventId;
        long analysisId = found.analysisId;
        entityManager.detach(found);
        TriageEvent earlier = entityManager.find(TriageEvent.class, eventId);
        if (earlier == null) {
            return null;
        }
        TriageSource source = entityManager.find(TriageSource.class, earlier.getSource().getId(),
                LockModeType.PESSIMISTIC_WRITE);
        entityManager.refresh(source, LockModeType.PESSIMISTIC_WRITE);
        TriageFingerprint group = earlier.getFingerprintId() == null ? null : entityManager.find(
                TriageFingerprint.class, earlier.getFingerprintId(), LockModeType.PESSIMISTIC_WRITE);
        if (group != null) {
            entityManager.refresh(group, LockModeType.PESSIMISTIC_WRITE);
        }
        entityManager.detach(earlier);
        TriageEvent event = entityManager.find(TriageEvent.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        if (event == null) {
            return null;
        }
        entityManager.refresh(event, LockModeType.PESSIMISTIC_WRITE);
        entityManager.find(TriageAnalysis.class, analysisId, LockModeType.PESSIMISTIC_READ);
        List<TriageAction> actions = entityManager.createQuery("select action from TriageAction action "
                + "where action.eventId=:event", TriageAction.class).setParameter("event", eventId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        TriageActionExecution execution = entityManager.find(TriageActionExecution.class, id,
                LockModeType.PESSIMISTIC_WRITE);
        return actions.size() == 1 && execution != null
                ? new Locked(source, group, event, actions.getFirst(), execution) : null;
    }

    private void finish(Locked locked, String status, String error, Long issue, boolean confirmed, Instant now) {

        var execution = locked.execution();
        var action = locked.action();
        execution.status = status;
        execution.error = error;
        execution.issueNumber = issue;
        execution.updatedAt = now;
        action.executionStatus = status;
        action.updatedAt = now;
        if (confirmed) {
            Instant retain = now.plus(30, ChronoUnit.DAYS);
            retain = retention(locked).isAfter(retain) ? retention(locked) : retain;
            // 그룹 하한이 사건 묶음의 권위 기준. 승인 상태/사건 버전/감사 불변.
            if (locked.group() != null) {
                locked.group().recordApprovalRequest(now, retain);
            }
            action.retainUntil = retain;
            execution.retainUntil = retain;
        }
        TriageExecutionGate gate = gate();
        if (execution.id.equals(gate.activeId)) {
            gate.activeId = null;
            gate.leaseUntil = null;
            gate.nextPermit = now.plusSeconds(1);
        }
        entityManager.flush();
    }

    private TriageExecutionGate gate() {

        TriageExecutionGate gate = entityManager.find(TriageExecutionGate.class, 1L, LockModeType.PESSIMISTIC_WRITE);
        if (gate == null) {
            throw new IllegalStateException("EXECUTION_GATE_MISSING");
        }
        entityManager.refresh(gate, LockModeType.PESSIMISTIC_WRITE);
        return gate;
    }

    private Instant retention(Locked locked) {

        Instant retain = locked.group() == null ? locked.event().getRetainUntil() : locked.group().getRetainUntil();
        return locked.action().retainUntil.isAfter(retain) ? locked.action().retainUntil : retain;
    }

    private List<TriageActionTarget> targets(String ref) {

        return entityManager.createQuery("select target from TriageActionTarget target where target.targetRef=:ref",
                TriageActionTarget.class).setParameter("ref", ref).getResultList();
    }

    private boolean matches(TriageActionTarget target, String provider, String destination, String revision) {

        return target.provider.equals(provider) && target.destinationId.equals(destination)
                && target.revision.equals(revision);
    }

    private Instant now() {

        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private record Locked(TriageSource source, TriageFingerprint group, TriageEvent event,
            TriageAction action, TriageActionExecution execution) {
    }

    public record Authority(String actorId, boolean enabled, Set<String> sources) {

        public Authority {

            sources = Set.copyOf(sources);
            if (actorId == null || !actorId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")) {
                throw new IllegalArgumentException("INVALID_EXECUTION_AUTHORITY");
            }
        }
    }

    public record Review(long eventId, long analysisId, long analysisVersion, String resultJson,
            String contextJson, String configJson, String actionJson, String actionHash) {
    }

    public record Permit(long id, long eventId, String runId, long version, Instant deadline,
            String snapshotJson, String actionHash) {
    }

    public record Result(String status, String reason, Long issueNumber) {
    }

    public record View(long executionId, long version, String status, String reasonCode,
            Long issueNumber, Instant updatedAt, String requestRef) {
    }
}

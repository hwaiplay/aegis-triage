package io.aegistriage.triage;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 사람의 결정만 원자 저장하는 짧은 DB 경계. 외부 실행과 자동 재시도 없음. */
@Repository
@Profile("db")
public class TriageDecisionPersistence {

    private final EntityManager entityManager;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public TriageDecisionPersistence(EntityManager entityManager, PlatformTransactionManager manager, Clock clock) {

        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(manager);
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public void authorize(long eventId, Authority authority) {

        permission(authority, null);
        TriageEvent event = entityManager.find(TriageEvent.class, eventId);
        if (event == null) {
            throw new Failure(Kind.NOT_FOUND);
        }
        permission(authority, event.getSource());
    }

    public Receipt decide(Command command, Authority authority, Predicate<Review> validator) {

        try {
            return transactions.execute(transaction -> decideLocked(command, authority, validator));
        } catch (RuntimeException exception) {
            // 다른 출처의 같은 전역 키 경합도 전체 롤백 뒤 안전한 충돌로 반환.
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && (sql.getErrorCode() == 1062 || sql.getErrorCode() == 1213)) {
                    throw new Failure(Kind.CONFLICT);
                }
            }
            throw exception;
        }
    }

    private Receipt decideLocked(Command command, Authority authority, Predicate<Review> validator) {

        permission(authority, null);
        TriageEvent found = entityManager.find(TriageEvent.class, command.eventId());
        if (found == null) {
            throw new Failure(Kind.NOT_FOUND);
        }
        TriageSource source = entityManager.find(TriageSource.class, found.getSource().getId(),
                LockModeType.PESSIMISTIC_WRITE);
        entityManager.refresh(source, LockModeType.PESSIMISTIC_WRITE);
        permission(authority, source);
        TriageFingerprint group = found.getFingerprintId() == null ? null
                : entityManager.find(TriageFingerprint.class, found.getFingerprintId(), LockModeType.PESSIMISTIC_WRITE);
        if (group != null) {
            entityManager.refresh(group, LockModeType.PESSIMISTIC_WRITE);
        }
        entityManager.detach(found);
        TriageEvent event = entityManager.find(TriageEvent.class, command.eventId(), LockModeType.PESSIMISTIC_WRITE);
        if (event == null) {
            throw new Failure(Kind.NOT_FOUND);
        }
        entityManager.refresh(event, LockModeType.PESSIMISTIC_WRITE);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant retain = group == null ? event.getRetainUntil() : group.getRetainUntil();
        if (!retain.isAfter(now)) {
            throw new Failure(Kind.CONFLICT);
        }
        List<TriageAnalysis> analyses = entityManager.createQuery("select analysis from TriageAnalysis analysis "
                + "where analysis.eventId=:event", TriageAnalysis.class).setParameter("event", event.getId())
                .setLockMode(LockModeType.PESSIMISTIC_READ).getResultList();
        List<TriageAction> actions = entityManager.createQuery("select action from TriageAction action "
                + "where action.eventId=:event", TriageAction.class).setParameter("event", event.getId())
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        List<TriageActionDecision> prior = entityManager.createQuery("select decision from TriageActionDecision decision "
                + "where decision.actorId=:actor and decision.keyHash=:key", TriageActionDecision.class)
                .setParameter("actor", authority.actorId()).setParameter("key", command.keyHash())
                .setLockMode(LockModeType.PESSIMISTIC_READ).getResultList();
        if (!prior.isEmpty()) {
            TriageActionDecision decision = prior.getFirst();
            if (decision.eventId != command.eventId() || !decision.decision.equals(command.decision())) {
                throw new Failure(Kind.CONFLICT);
            }
            if (!command.hashes().containsKey(decision.hashVersion)) {
                throw new Failure(Kind.UNAVAILABLE);
            }
            if (!decision.requestHash.equals(command.hashes().get(decision.hashVersion))) {
                throw new Failure(Kind.CONFLICT);
            }
            return receipt(decision, true);
        }
        if (event.getStatus() != TriageStatus.PENDING_APPROVAL || event.getVersion() != command.expectedVersion()
                || group != null && !event.getId().equals(group.getRepresentativeId())
                || analyses.size() != 1 || actions.size() != 1) {
            throw new Failure(Kind.CONFLICT);
        }
        TriageAnalysis analysis = analyses.getFirst();
        TriageAction action = actions.getFirst();
        if (!analysis.kind.equals("AI") || action.id != command.actionId()
                || analysis.analysisVersion != command.analysisVersion()
                || action.analysisVersion != analysis.analysisVersion || !action.analysisId.equals(analysis.id)
                || !"NOT_REQUESTED".equals(action.executionStatus) || action.version != 0) {
            throw new Failure(Kind.CONFLICT);
        }
        TriageAnalysisJob job = entityManager.find(TriageAnalysisJob.class, analysis.jobId);
        boolean approved = command.decision().equals("APPROVED");
        if (job == null || !validator.test(new Review(event.getId(), analysis.id, analysis.analysisVersion,
                analysis.result, job.context, job.snapshot, action.snapshot, action.hash, approved))) {
            throw new Failure(Kind.CONFLICT);
        }
        if (approved && (!source.isEnabled() || source.getDisabledAt() != null)) {
            throw new Failure(Kind.CONFLICT);
        }
        String replayHash = TriageReplayGuard.decisionHash(authority.actorId(), command.keyHash());
        if (TriageReplayGuard.exists(entityManager, "DECISION", replayHash)) {
            throw new Failure(Kind.CONFLICT);
        }
        TriageReplayGuard.reserve(entityManager, "DECISION", replayHash, source.getId(), event.getId(), now);
        retain = now.plus(30, ChronoUnit.DAYS).isAfter(retain) ? now.plus(30, ChronoUnit.DAYS) : retain;
        retain = event.getRetainUntil().isAfter(retain) ? event.getRetainUntil() : retain;
        retain = action.retainUntil.isAfter(retain) ? action.retainUntil : retain;
        event.decide(approved, now, retain);
        if (group != null) {
            group.recordApprovalRequest(now, retain);
        }
        action.executionStatus = approved ? "WAITING" : "NOT_REQUESTED";
        action.retainUntil = retain;
        action.updatedAt = now;
        entityManager.flush();
        if (action.version == 0) {
            // 같은 마이크로초의 반려도 결정 버전을 한 번 증가.
            entityManager.lock(action, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        }
        TriageActionDecision decision = new TriageActionDecision();
        decision.eventId = event.getId();
        decision.analysisId = analysis.id;
        decision.analysisVersion = analysis.analysisVersion;
        decision.actionId = action.id;
        decision.actorId = authority.actorId();
        decision.decision = command.decision();
        decision.actionHash = action.hash;
        decision.keyHash = command.keyHash();
        decision.requestHash = command.hashes().get(command.hashVersion());
        decision.hashVersion = command.hashVersion();
        decision.reason = command.reason();
        decision.eventVersion = event.getVersion();
        decision.actionVersion = action.version;
        decision.executionStatus = action.executionStatus;
        decision.retainUntil = retain;
        decision.decidedAt = now;
        entityManager.persist(decision);
        if (approved && "2".equals(tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(action.snapshot).path("snapshotVersion").asText())) {
            TriageActionExecution execution = new TriageActionExecution();
            execution.actionId = action.id;
            execution.eventId = event.getId();
            execution.analysisId = analysis.id;
            execution.analysisVersion = analysis.analysisVersion;
            execution.actionHash = action.hash;
            execution.decisionId = decision.id;
            execution.decision = "APPROVED";
            execution.status = "WAITING";
            execution.retainUntil = retain;
            execution.createdAt = now;
            execution.updatedAt = now;
            entityManager.persist(execution);
        }
        entityManager.persist(TriageEventState.decided(event, decision.id, authority.actorId(), now));
        entityManager.flush();
        return receipt(decision, false);
    }

    private Receipt receipt(TriageActionDecision decision, boolean replayed) {

        return new Receipt(decision.id, decision.eventId, decision.decision, decision.eventVersion,
                decision.analysisVersion, decision.actionId, decision.actionVersion, decision.executionStatus,
                decision.decidedAt, replayed);
    }

    private void permission(Authority authority, TriageSource source) {

        if (!authority.allowed() || authority.sources().isEmpty()
                || source != null && (!authority.sources().contains(source.getSourceCode())
                    || !"SADARI".equals(source.getProjectCode())
                    || !"prod".equals(source.getEnvironmentCode()))) {
            throw new Failure(Kind.FORBIDDEN);
        }
    }

    public record Authority(String actorId, boolean allowed, Set<String> sources) {

        public Authority {

            sources = Set.copyOf(sources);
        }
    }

    public record Command(long eventId, String decision, long expectedVersion, long analysisVersion,
            long actionId, String reason, String keyHash, String hashVersion, Map<String, String> hashes) {

        public Command {

            hashes = Map.copyOf(hashes);
            if (!Set.of("APPROVED", "REJECTED").contains(decision)) {
                throw new IllegalArgumentException("INVALID_DECISION");
            }
        }
    }

    public record Review(long eventId, long analysisId, long analysisVersion, String resultJson,
            String contextJson, String configJson, String actionJson, String actionHash, boolean approved) {
    }

    public record Receipt(long decisionId, long eventId, String status, long version, long analysisVersion,
            long actionId, long actionVersion, String executionStatus, Instant decidedAt, boolean replayed) {
    }

    public enum Kind { FORBIDDEN, NOT_FOUND, CONFLICT, UNAVAILABLE }

    public static final class Failure extends RuntimeException {

        private final Kind kind;

        public Failure(Kind kind) {

            super("DECISION_" + kind, null, false, false);
            this.kind = kind;
        }

        public Kind kind() {

            return kind;
        }
    }
}

package io.aegistriage.triage;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 저장된 분석을 단일 승인 대기로 인계하는 DB 전용 경계. */
@Repository
@Profile("db")
public class TriageApprovalPersistence {

    private final EntityManager entityManager;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public TriageApprovalPersistence(EntityManager entityManager, PlatformTransactionManager manager, Clock clock) {

        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(manager);
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<Candidate> candidates(long afterId) {

        return entityManager.createQuery("""
                select new io.aegistriage.triage.TriageApprovalPersistence$Candidate(
                    event.id, analysis.id, analysis.analysisVersion, analysis.result, job.context, job.snapshot)
                from TriageEvent event join event.source source
                join TriageAnalysis analysis on analysis.eventId = event.id
                join TriageAnalysisJob job on job.id = analysis.jobId
                where event.status = :status and analysis.kind = 'AI' and event.id > :after
                  and source.projectCode = 'SADARI' and source.environmentCode = 'prod'
                order by event.id
                """, Candidate.class).setParameter("status", TriageStatus.ANALYZED)
                .setParameter("after", afterId).setMaxResults(10).getResultList();
    }

    public boolean prepare(Candidate candidate, Proposal proposal) {

        return Boolean.TRUE.equals(transactions.execute(transaction -> {
            TriageEvent found = entityManager.find(TriageEvent.class, candidate.eventId());
            if (found == null) {
                return false;
            }
            entityManager.find(TriageSource.class, found.getSource().getId(), LockModeType.PESSIMISTIC_WRITE);
            TriageFingerprint group = found.getFingerprintId() == null ? null
                    : entityManager.find(TriageFingerprint.class, found.getFingerprintId(),
                        LockModeType.PESSIMISTIC_WRITE);
            entityManager.detach(found);
            TriageEvent event = entityManager.find(TriageEvent.class, candidate.eventId(),
                    LockModeType.PESSIMISTIC_WRITE);
            if (event == null) {
                return false;
            }
            entityManager.refresh(event, LockModeType.PESSIMISTIC_WRITE);
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            TriageAnalysis analysis = entityManager.find(TriageAnalysis.class, candidate.analysisId());
            if (event.getStatus() == TriageStatus.PENDING_APPROVAL) {
                return !entityManager.createQuery("select action.id from TriageAction action "
                        + "where action.eventId = :id and action.analysisId = :analysis "
                        + "and action.analysisVersion = :version", Long.class).setParameter("id", event.getId())
                        .setParameter("analysis", candidate.analysisId())
                        .setParameter("version", candidate.analysisVersion())
                        .setLockMode(LockModeType.PESSIMISTIC_READ)
                        .setMaxResults(1).getResultList().isEmpty();
            }
            Instant previousRetention = group == null ? event.getRetainUntil() : group.getRetainUntil();
            if (event.getStatus() != TriageStatus.ANALYZED || !previousRetention.isAfter(now)
                    || group != null && !event.getId().equals(group.getRepresentativeId())
                    || analysis == null || !analysis.kind.equals("AI")
                    || !analysis.eventId.equals(event.getId())
                    || analysis.analysisVersion != candidate.analysisVersion()
                    || !analysis.result.equals(candidate.resultJson())) {
                return false;
            }
            TriageAnalysisJob job = entityManager.find(TriageAnalysisJob.class, analysis.jobId);
            if (job == null || !java.util.Objects.equals(job.context, candidate.contextJson())
                    || !java.util.Objects.equals(job.snapshot, candidate.configJson())) {
                return false;
            }
            Instant retain = now.plus(30, ChronoUnit.DAYS);
            retain = previousRetention.isAfter(retain) ? previousRetention : retain;
            retain = event.getRetainUntil().isAfter(retain) ? event.getRetainUntil() : retain;
            TriageAction action = new TriageAction();
            action.eventId = event.getId();
            action.analysisId = analysis.id;
            action.analysisVersion = analysis.analysisVersion;
            action.type = "CREATE_ISSUE";
            action.snapshot = proposal.snapshotJson();
            action.hash = proposal.hash();
            action.executionStatus = "NOT_REQUESTED";
            action.retainUntil = retain;
            action.createdAt = now;
            action.updatedAt = now;
            entityManager.persist(action);
            event.requestApproval(now, retain);
            if (group != null) {
                group.recordApprovalRequest(now, retain);
            }
            entityManager.flush();
            entityManager.persist(TriageEventState.approvalRequested(event, now));
            TriageNotification notification = new TriageNotification();
            notification.eventId = event.getId();
            notification.analysisId = analysis.id;
            notification.kind = "APPROVAL_REQUEST";
            notification.target = "operator-review";
            notification.status = "PENDING";
            notification.retainUntil = retain;
            notification.createdAt = now;
            notification.updatedAt = now;
            entityManager.persist(notification);
            entityManager.flush();
            return true;
        }));
    }

    @Transactional(readOnly = true)
    public Views views(Collection<Long> eventIds) {

        if (eventIds.isEmpty()) {
            return new Views(Map.of(), Map.of(), Map.of());
        }
        Map<Long, StoredAction> actions = new HashMap<>();
        Map<Long, TriageExecutionPersistence.View> executions = new HashMap<>();
        for (Object[] row : entityManager.createQuery("select action, execution from TriageAction action "
                + "left join TriageActionExecution execution on execution.actionId=action.id "
                + "where action.eventId in :ids", Object[].class).setParameter("ids", eventIds).getResultList()) {
            TriageAction action = (TriageAction) row[0];
            actions.put(action.eventId, new StoredAction(action.id, action.analysisId, action.analysisVersion,
                    action.snapshot, action.hash, action.executionStatus, action.version, action.retainUntil));
            TriageActionExecution execution = (TriageActionExecution) row[1];
            if (execution != null) {
                executions.put(execution.eventId, new TriageExecutionPersistence.View(execution.id, execution.version,
                        execution.status, execution.error, execution.issueNumber, execution.updatedAt, execution.runId));
            }
        }
        Map<Long, StoredNotification> notifications = new HashMap<>();
        for (TriageNotification notification : entityManager.createQuery("select notification from TriageNotification "
                + "notification where notification.eventId in :ids", TriageNotification.class)
                .setParameter("ids", eventIds).getResultList()) {
            notifications.put(notification.eventId, new StoredNotification(notification.id, notification.kind,
                    notification.target, notification.status, notification.retainUntil, notification.attemptCount,
                    notification.error, notification.sentAt, notification.nextAttempt, notification.version));
        }
        return new Views(Map.copyOf(actions), Map.copyOf(notifications), Map.copyOf(executions));
    }

    public record Candidate(long eventId, long analysisId, long analysisVersion,
            String resultJson, String contextJson, String configJson) {
    }

    public record Proposal(String snapshotJson, String hash) {
    }

    public record StoredAction(long id, long analysisId, long analysisVersion, String snapshotJson,
            String hash, String executionStatus, long version, Instant retainUntil) {
    }

    public record StoredNotification(long id, String kind, String target, String status, Instant retainUntil,
            int attemptCount, String errorCode, Instant sentAt, Instant nextAttemptAt, long version) {
    }

    public record Views(Map<Long, StoredAction> actions, Map<Long, StoredNotification> notifications,
            Map<Long, TriageExecutionPersistence.View> executions) {
    }
}

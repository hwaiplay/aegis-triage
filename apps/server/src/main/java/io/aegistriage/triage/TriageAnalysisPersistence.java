package io.aegistriage.triage;

import io.aegistriage.triage.web.TriageAiSettings.Snapshot;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 외부 I/O를 포함하지 않는 분석 선점·예약·정산·최종 확정 트랜잭션 경계. */
@Repository
@Profile("db")
public class TriageAnalysisPersistence {

    private final EntityManager entityManager;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    public TriageAnalysisPersistence(EntityManager entityManager, PlatformTransactionManager manager, Clock clock) {

        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(manager);
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(TriageEvent event) {

        if (event.getStatus() != TriageStatus.RECEIVED || event.getId() == null) {
            throw new IllegalStateException("Only persisted received representatives can enqueue analysis");
        }
        TriageAnalysisJob job = new TriageAnalysisJob();
        job.eventId = event.getId();
        job.status = "WAITING";
        job.retainUntil = event.getRetainUntil();
        job.createdAt = now();
        job.updatedAt = job.createdAt;
        entityManager.persist(job);
    }

    public void enqueueMissing() {

        transactions.executeWithoutResult(transaction -> {
            List<TriageEvent> candidates = entityManager.createQuery("""
                    select event from TriageEvent event
                    left join TriageAnalysisJob job on job.eventId = event.id
                    left join TriageFingerprint fingerprint on fingerprint.id = event.fingerprintId
                    where event.status = :received and job.id is null
                      and coalesce(fingerprint.retainUntil, event.retainUntil) > :now
                      and (fingerprint.id is null or fingerprint.representativeId = event.id)
                    order by event.id
                    """, TriageEvent.class).setParameter("received", TriageStatus.RECEIVED)
                    .setParameter("now", now()).setMaxResults(10).getResultList();
            for (TriageEvent candidate : candidates) {
                long candidateId = candidate.getId();
                entityManager.find(TriageSource.class, candidate.getSource().getId(), LockModeType.PESSIMISTIC_WRITE);
                entityManager.detach(candidate);
                TriageEvent current = entityManager.find(TriageEvent.class, candidateId, LockModeType.PESSIMISTIC_WRITE);
                if (current == null) {
                    continue;
                }
                entityManager.refresh(current, LockModeType.PESSIMISTIC_WRITE);
                TriageFingerprint group = current.getFingerprintId() == null ? null
                        : entityManager.find(TriageFingerprint.class, current.getFingerprintId());
                Instant retain = group == null ? current.getRetainUntil() : group.getRetainUntil();
                if (current.getStatus() != TriageStatus.RECEIVED || !retain.isAfter(now())
                        || group != null && !current.getId().equals(group.getRepresentativeId())) {
                    continue;
                }
                boolean exists = !entityManager.createQuery("select job.id from TriageAnalysisJob job "
                        + "where job.eventId = :id", Long.class).setParameter("id", candidateId)
                        .setMaxResults(1).getResultList().isEmpty();
                if (!exists) {
                    enqueue(current);
                }
            }
        });
    }

    public Work claim(Snapshot settings) {

        return transactions.execute(transaction -> {
            Instant now = now();
            TriageAiBudget global = global();
            if (global.activeJobId != null && global.claimExpiresAt.isAfter(now)) {
                return null;
            }
            boolean recovering = global.activeJobId != null;
            TriageAnalysisJob candidate = recovering
                    ? entityManager.find(TriageAnalysisJob.class, global.activeJobId)
                    : entityManager.createQuery("select job from TriageAnalysisJob job where job.status = 'WAITING' "
                            + "order by job.id", TriageAnalysisJob.class).setMaxResults(1)
                        .getResultStream().findFirst().orElse(null);
            if (candidate == null) {
                if (recovering) {
                    clear(global, now);
                }
                return null;
            }
            Locked locked = lock(candidate.eventId, candidate.id);
            if (locked == null) {
                return null;
            }
            TriageAnalysisJob job = locked.job();
            String invalid = eligibility(locked, now);
            if (invalid != null && !invalid.equals("SOURCE_DISABLED")) {
                job.status = "COMPLETED";
                job.reason = invalid;
                job.updatedAt = now;
                clear(global, now);
                return null;
            }
            if (recovering) {
                for (TriageAnalysisAttempt attempt : attempts(job.id)) {
                    if (attempt.status.equals("RESERVED")) {
                        attempt.status = "UNKNOWN";
                        attempt.updatedAt = now;
                    }
                }
            } else if (!job.status.equals("WAITING")) {
                return null;
            }
            job.status = "RUNNING";
            job.executionId = UUID.randomUUID().toString();
            job.deadline = now.plus(settings.jobTimeout());
            job.claimExpiresAt = now.plus(settings.claimLease());
            if (!recovering) {
                ObjectNode snapshot = json.valueToTree(settings);
                snapshot.put("promptVersion", "triage-v1").put("schemaVersion", "1")
                        .put("evaluationVersion", "contract-v1");
                job.snapshot = json.writeValueAsString(snapshot);
            }
            job.updatedAt = now;
            global.activeJobId = job.id;
            global.activeExecutionId = job.executionId;
            global.claimExpiresAt = job.claimExpiresAt;
            global.updatedAt = now;
            entityManager.flush();
            return work(locked, invalid != null ? invalid : recovering ? "LLM_RESULT_UNKNOWN" : null);
        });
    }

    public Reservation reserve(Work work, Snapshot settings, int number) {

        return transactions.execute(transaction -> {
            TriageAiBudget global = global();
            Instant now = now();
            TriageAiBudget month = period("MONTH", now.atOffset(ZoneOffset.UTC).withDayOfMonth(1)
                    .toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC), settings.monthlyBudgetUsd(), now);
            TriageAiBudget day = period("DAY", now.atOffset(ZoneOffset.UTC).toLocalDate()
                    .atStartOfDay().toInstant(ZoneOffset.UTC), settings.dailyBudgetUsd(), now);
            Locked locked = lock(work.eventId(), work.jobId());
            String failure = current(global, locked, work, true);
            if (failure != null) {
                return new Reservation(work, null, failure);
            }
            if (number < 1 || number > 2 || locked.job().attemptCount != number - 1) {
                return new Reservation(work, null, "INVALID_ATTEMPT");
            }
            BigDecimal amount = settings.maxCost();
            if (month.reserved.add(month.spent).add(amount).compareTo(settings.monthlyBudgetUsd()) > 0
                    || day.reserved.add(day.spent).add(amount).compareTo(settings.dailyBudgetUsd()) > 0
                    || day.callCount >= settings.dailyCallLimit()) {
                return new Reservation(work, null, "BUDGET_UNAVAILABLE");
            }
            month.limit = settings.monthlyBudgetUsd();
            day.limit = settings.dailyBudgetUsd();
            for (TriageAiBudget bucket : List.of(month, day)) {
                bucket.reserved = bucket.reserved.add(amount);
                bucket.callCount = Math.addExact(bucket.callCount, 1);
                bucket.updatedAt = now;
            }
            TriageAnalysisAttempt attempt = new TriageAnalysisAttempt();
            attempt.jobId = work.jobId();
            attempt.number = number;
            attempt.status = "RESERVED";
            attempt.dayBudgetId = day.id;
            attempt.monthBudgetId = month.id;
            attempt.reservation = amount;
            attempt.clientRequestId = UUID.randomUUID().toString();
            attempt.retainUntil = locked.job().retainUntil;
            attempt.createdAt = now;
            attempt.updatedAt = now;
            entityManager.persist(attempt);
            locked.job().attemptCount = number;
            locked.job().updatedAt = now;
            entityManager.flush();
            return new Reservation(work(locked, null), new Ticket(attempt.id, number, attempt.clientRequestId), null);
        });
    }

    public String beforeNetwork(Work work) {

        return transactions.execute(transaction -> current(global(), lock(work.eventId(), work.jobId()), work, true));
    }

    public Start startGeneration(Work work, Ticket ticket, String context) {

        return transactions.execute(transaction -> {
            TriageAiBudget global = global();
            Locked locked = lock(work.eventId(), work.jobId());
            String failure = current(global, locked, work, true);
            if (failure != null) {
                return new Start(work, failure);
            }
            TriageAnalysisAttempt attempt = entityManager.find(TriageAnalysisAttempt.class, ticket.id(),
                    LockModeType.PESSIMISTIC_WRITE);
            if (attempt == null || !attempt.jobId.equals(work.jobId()) || !attempt.status.equals("RESERVED")
                    || attempt.generationStarted || !attempt.clientRequestId.equals(ticket.clientRequestId())) {
                return new Start(work, "LLM_RESULT_UNKNOWN");
            }
            TriageAnalysisJob job = locked.job();
            if (job.context != null && !json.readTree(job.context).equals(json.readTree(context))) {
                return new Start(work, "CONTEXT_UNAVAILABLE");
            }
            job.context = context;
            job.updatedAt = now();
            attempt.generationStarted = true;
            attempt.updatedAt = now();
            entityManager.flush();
            return new Start(work(locked, null), null);
        });
    }

    public void settle(Ticket ticket, Usage usage) {

        transactions.executeWithoutResult(transaction -> {
            global();
            TriageAnalysisAttempt original = entityManager.find(TriageAnalysisAttempt.class, ticket.id());
            if (original == null || !original.clientRequestId.equals(ticket.clientRequestId())) {
                throw new IllegalStateException("Unknown analysis reservation");
            }
            TriageAiBudget month = entityManager.find(TriageAiBudget.class, original.monthBudgetId,
                    LockModeType.PESSIMISTIC_WRITE);
            TriageAiBudget day = entityManager.find(TriageAiBudget.class, original.dayBudgetId,
                    LockModeType.PESSIMISTIC_WRITE);
            TriageAnalysisAttempt attempt = entityManager.find(TriageAnalysisAttempt.class, ticket.id(),
                    LockModeType.PESSIMISTIC_WRITE);
            if (attempt.status.equals("CONFIRMED")) {
                return;
            }
            if (usage == null && attempt.generationStarted) {
                attempt.status = "UNKNOWN";
                attempt.updatedAt = now();
                return;
            }
            long input = usage == null ? 0 : usage.inputTokens();
            long output = usage == null ? 0 : usage.outputTokens();
            if (input < 0 || input > 4096 || output < 0 || output > 1024) {
                attempt.status = "UNKNOWN";
                attempt.updatedAt = now();
                return;
            }
            var snapshot = json.readTree(entityManager.find(TriageAnalysisJob.class, attempt.jobId).snapshot);
            BigDecimal actual = snapshot.path("inputUsdPerMillion").decimalValue().multiply(BigDecimal.valueOf(input))
                    .add(snapshot.path("outputUsdPerMillion").decimalValue().multiply(BigDecimal.valueOf(output)))
                    .divide(BigDecimal.valueOf(1_000_000), 8, RoundingMode.CEILING);
            for (TriageAiBudget bucket : List.of(month, day)) {
                if (bucket.reserved.compareTo(attempt.reservation) < 0) {
                    throw new IllegalStateException("Analysis reservation ledger is inconsistent");
                }
                bucket.reserved = bucket.reserved.subtract(attempt.reservation);
                bucket.spent = bucket.spent.add(actual);
                bucket.updatedAt = now();
            }
            attempt.status = "CONFIRMED";
            attempt.inputTokens = input;
            attempt.outputTokens = output;
            attempt.actualCost = actual;
            if (usage != null) {
                attempt.providerRequestId = usage.providerRequestId();
                attempt.responseId = usage.responseId();
                attempt.returnedModel = usage.returnedModel();
            }
            attempt.updatedAt = now();
        });
    }

    public boolean finish(Work work, Resolution resolution) {

        return Boolean.TRUE.equals(transactions.execute(transaction -> {
            TriageAiBudget global = global();
            Locked locked = lock(work.eventId(), work.jobId());
            String failure = current(global, locked, work, false);
            if (failure != null && !failure.equals("SOURCE_DISABLED")) {
                return false;
            }
            Resolution result = failure == null ? resolution : Resolution.fallback("SOURCE_DISABLED");
            Instant now = now();
            Instant retain = now.plus(30, ChronoUnit.DAYS);
            for (Instant previous : List.of(locked.job().retainUntil, locked.event().getRetainUntil(),
                    locked.group() == null ? retain : locked.group().getRetainUntil())) {
                retain = previous.isAfter(retain) ? previous : retain;
            }
            TriageAnalysis analysis = new TriageAnalysis();
            analysis.eventId = work.eventId();
            analysis.jobId = work.jobId();
            analysis.kind = result.fallback() ? "FALLBACK" : "AI";
            analysis.result = result.resultJson();
            analysis.reason = result.reason();
            ObjectNode provenance = json.createObjectNode();
            var snapshot = json.readTree(locked.job().snapshot);
            for (String field : List.of("provider", "model", "promptVersion", "schemaVersion", "evaluationVersion")) {
                provenance.set(field, snapshot.path(field));
            }
            List<TriageAnalysisAttempt> attempts = attempts(work.jobId());
            for (TriageAnalysisAttempt attempt : attempts) {
                if (attempt.returnedModel != null) {
                    provenance.put("returnedModel", attempt.returnedModel);
                }
                attempt.retainUntil = retain.isAfter(attempt.retainUntil) ? retain : attempt.retainUntil;
            }
            analysis.provenance = json.writeValueAsString(provenance);
            analysis.analysisVersion = 1;
            analysis.retainUntil = retain;
            analysis.createdAt = now;
            entityManager.persist(analysis);
            locked.event().finishAnalysis(result.fallback(), now);
            if (locked.group() != null) {
                locked.group().recordAnalysis(now);
            }
            locked.job().status = "COMPLETED";
            locked.job().reason = result.reason();
            locked.job().retainUntil = retain;
            locked.job().updatedAt = now;
            clear(global, now);
            entityManager.flush();
            entityManager.persist(TriageEventState.analysisFinished(locked.event(),
                    result.fallback() ? result.reason() : "ANALYSIS_VALIDATED", now));
            if (result.fallback()) {
                TriageNotification notification = new TriageNotification();
                notification.eventId = work.eventId();
                notification.analysisId = analysis.id;
                notification.kind = "FALLBACK";
                notification.target = "operator-review";
                notification.status = "PENDING";
                notification.retainUntil = retain;
                notification.createdAt = now;
                notification.updatedAt = now;
                entityManager.persist(notification);
            }
            entityManager.flush();
            return true;
        }));
    }

    @Transactional(readOnly = true)
    public Map<Long, StoredAnalysis> results(Collection<Long> eventIds) {

        if (eventIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, StoredAnalysis> results = new HashMap<>();
        for (TriageAnalysis analysis : entityManager.createQuery("select analysis from TriageAnalysis analysis "
                + "where analysis.eventId in :ids", TriageAnalysis.class).setParameter("ids", eventIds)
                .getResultList()) {
            results.put(analysis.eventId, new StoredAnalysis(analysis.id, analysis.kind, analysis.result,
                    analysis.reason, analysis.provenance, analysis.analysisVersion));
        }
        return Map.copyOf(results);
    }

    private TriageAiBudget global() {

        return entityManager.createQuery("select budget from TriageAiBudget budget where budget.scope = 'AEGIS' "
                + "and budget.period = 'GLOBAL'", TriageAiBudget.class)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getSingleResult();
    }

    private TriageAiBudget period(String period, Instant start, BigDecimal limit, Instant now) {

        TriageAiBudget budget = entityManager.createQuery("select budget from TriageAiBudget budget "
                + "where budget.scope = 'AEGIS' and budget.period = :period and budget.periodStartedAt = :start",
                TriageAiBudget.class).setParameter("period", period).setParameter("start", start)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultStream().findFirst().orElse(null);
        if (budget == null) {
            budget = new TriageAiBudget();
            budget.scope = "AEGIS";
            budget.period = period;
            budget.periodStartedAt = start;
            budget.limit = limit;
            budget.reserved = BigDecimal.ZERO;
            budget.spent = BigDecimal.ZERO;
            budget.createdAt = now;
            budget.updatedAt = now;
            entityManager.persist(budget);
        }
        return budget;
    }

    private Locked lock(long eventId, long jobId) {

        TriageEvent found = entityManager.find(TriageEvent.class, eventId);
        if (found == null) {
            return null;
        }
        TriageSource source = entityManager.find(TriageSource.class, found.getSource().getId(),
                LockModeType.PESSIMISTIC_WRITE);
        TriageFingerprint group = found.getFingerprintId() == null ? null
                : entityManager.find(TriageFingerprint.class, found.getFingerprintId(), LockModeType.PESSIMISTIC_WRITE);
        entityManager.detach(found);
        TriageEvent event = entityManager.find(TriageEvent.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        if (event == null) {
            return null;
        }
        entityManager.refresh(event, LockModeType.PESSIMISTIC_WRITE);
        TriageAnalysisJob job = entityManager.find(TriageAnalysisJob.class, jobId, LockModeType.PESSIMISTIC_WRITE);
        return new Locked(source, group, event, job);
    }

    private String eligibility(Locked locked, Instant now) {

        if (locked == null || locked.event().getStatus() != TriageStatus.RECEIVED || locked.job() == null
                || !locked.job().eventId.equals(locked.event().getId())
                || (locked.group() != null && !locked.event().getId().equals(locked.group().getRepresentativeId()))) {
            return "EVENT_NOT_ELIGIBLE";
        }
        Instant retain = locked.group() == null ? locked.event().getRetainUntil() : locked.group().getRetainUntil();
        if (!retain.isAfter(now)) {
            return "EVENT_EXPIRED";
        }
        return locked.source().isEnabled() && locked.source().getDisabledAt() == null ? null : "SOURCE_DISABLED";
    }

    private String current(TriageAiBudget global, Locked locked, Work work, boolean beforeNetwork) {

        if (locked == null) {
            return "EXECUTION_STALE";
        }
        TriageAnalysisJob job = locked.job();
        if (job == null || !job.status.equals("RUNNING") || !job.executionId.equals(work.executionId())
                || job.version != work.version() || locked.event().getVersion() != work.eventVersion()
                || !work.jobId().equals(global.activeJobId) || !work.executionId().equals(global.activeExecutionId)
                || !job.claimExpiresAt.isAfter(now())) {
            return "EXECUTION_STALE";
        }
        if (beforeNetwork && !job.deadline.isAfter(now())) {
            return "TIMEOUT";
        }
        return eligibility(locked, now());
    }

    private List<TriageAnalysisAttempt> attempts(long jobId) {

        return entityManager.createQuery("select attempt from TriageAnalysisAttempt attempt where attempt.jobId = :id "
                + "order by attempt.number", TriageAnalysisAttempt.class).setParameter("id", jobId)
                .getResultList();
    }

    private Work work(Locked locked, String failure) {

        TriageAnalysisJob job = locked.job();
        return new Work(job.id, job.eventId, job.executionId, job.version, locked.event().getVersion(),
                job.deadline, locked.event().getSanitizedPayload(), locked.event().isTruncated(), failure);
    }

    private void clear(TriageAiBudget global, Instant now) {

        global.activeJobId = null;
        global.activeExecutionId = null;
        global.claimExpiresAt = null;
        global.updatedAt = now;
    }

    private Instant now() {

        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private record Locked(TriageSource source, TriageFingerprint group, TriageEvent event, TriageAnalysisJob job) {
    }

    public record Work(Long jobId, long eventId, String executionId, long version, long eventVersion,
            Instant deadline, String payload, boolean truncated, String failure) {
    }

    public record Ticket(long id, int number, String clientRequestId) {
    }

    public record Reservation(Work work, Ticket ticket, String failure) {
    }

    public record Start(Work work, String failure) {
    }

    public record Usage(long inputTokens, long outputTokens, String providerRequestId,
            String responseId, String returnedModel) {
    }

    public record StoredAnalysis(long id, String kind, String resultJson, String reason,
            String provenanceJson, long version) {
    }

    public record Resolution(boolean fallback, String reason, String resultJson) {

        public static Resolution fallback(String reason) {

            if (!reason.matches("[A-Z][A-Z0-9_]{0,63}")) {
                throw new IllegalArgumentException("Invalid static analysis reason");
            }
            ObjectNode result = JsonMapper.builder().build().createObjectNode().put("reasonCode", reason)
                    .put("summary", reason.equals("AI_DISABLED")
                        ? "AI 분석 비활성 상태에서 오류를 접수했습니다. 정제된 이벤트 정보를 사람이 확인해 주세요."
                        : "자동 분석을 완료하지 못했습니다. 정제된 이벤트 정보를 사람이 확인해 주세요.")
                    .put("manualReviewRequired", true);
            return new Resolution(true, reason, result.toString());
        }
    }
}

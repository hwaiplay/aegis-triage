package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageExecutionPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;

/** 승인 커밋 이후 단일 허가. 재시도는 외부 결과 DB 저장에만 한 번 허용. */
final class TriageExecutionWorker {

    private static final Logger LOG = LoggerFactory.getLogger(TriageExecutionWorker.class);
    private final TriageExecutionPersistence persistence;
    private final TriageApprovalSnapshot snapshots;
    private final TriageExecutionSettings settings;
    private final TriageDecisionSettings decisions;
    private final TriageAiSettings ai;
    private final GitHubIssues github;

    TriageExecutionWorker(TriageExecutionPersistence persistence, TriageApprovalSnapshot snapshots,
            TriageExecutionSettings settings, TriageDecisionSettings decisions, TriageAiSettings ai,
            GitHubIssues github) {

        this.persistence = persistence;
        this.snapshots = snapshots;
        this.settings = settings;
        this.decisions = decisions;
        this.ai = ai;
        this.github = github;
    }

    @Scheduled(fixedDelay = 1000)
    void poll() {

        try {
            runBatch();
        } catch (DataAccessException exception) {
            LOG.warn("triage execution code=STORAGE_UNAVAILABLE");
        }
    }

    synchronized int runBatch() {

        if (!settings.enabled()) {
            return 0;
        }
        var sources = new java.util.HashSet<>(settings.sources());
        sources.retainAll(decisions.sources());
        var authority = new TriageExecutionPersistence.Authority(decisions.operatorId(), decisions.enabled(), sources);
        int completed = 0;
        for (long id : persistence.candidates()) {
            var permit = persistence.claim(id, authority, settings.claimLease(), settings.dailyLimit(), review -> {
                try {
                    var action = snapshots.safeView(review.actionJson(), review.actionHash(), ai.apiKey());
                    return action != null && snapshots.executable(action)
                            && ai.snapshot().targets().contains(action.path("targetRef").asText())
                            && snapshots.matches(new Candidate(review.eventId(), review.analysisId(),
                                review.analysisVersion(), review.resultJson(), review.contextJson(), review.configJson()),
                                review.actionJson(), review.actionHash(), ai.apiKey());
                } catch (TriageApprovalSnapshot.InvalidSnapshot exception) {
                    return false;
                }
            });
            if (permit == null) {
                continue;
            }
            var result = github.create(permit);
            boolean recorded = false;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    if (persistence.complete(permit, result)) {
                        completed++;
                        recorded = true;
                    }
                    break;
                } catch (DataAccessException exception) {
                    if (attempt == 1) {
                        throw exception;
                    }
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw exception;
                    }
                }
            }
            LOG.info("triage execution eventId={} executionId={} providerResult={} recorded={}",
                    permit.eventId(), permit.id(), result.status(), recorded);
        }
        return completed;
    }
}

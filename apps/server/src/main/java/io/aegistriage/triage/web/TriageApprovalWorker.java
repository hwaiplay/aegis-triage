package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageApprovalPersistence;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;

/** 분석 행을 내구 대기열로 사용. 외부 호출이나 실행 허가는 없음. */
final class TriageApprovalWorker {

    private static final Logger LOG = LoggerFactory.getLogger(TriageApprovalWorker.class);
    private final TriageApprovalPersistence persistence;
    private final TriageApprovalSnapshot snapshots;
    private final TriageAiSettings settings;
    private final Clock clock;
    private final Map<Long, Instant> retryAfter = new LinkedHashMap<>();
    private long afterId;

    TriageApprovalWorker(TriageApprovalPersistence persistence, TriageApprovalSnapshot snapshots,
            TriageAiSettings settings, Clock clock) {

        this.persistence = persistence;
        this.snapshots = snapshots;
        this.settings = settings;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${aegis.approval.poll-delay:5s}")
    void poll() {

        try {
            runBatch();
        } catch (DataAccessException exception) {
            LOG.warn("triage approval deferred code=APPROVAL_STORAGE_UNAVAILABLE");
        }
    }

    synchronized int runBatch() {

        Instant now = clock.instant();
        retryAfter.values().removeIf(until -> !until.isAfter(now));
        var candidates = persistence.candidates(afterId);
        if (candidates.isEmpty() && afterId > 0) {
            afterId = 0;
            candidates = persistence.candidates(0);
        }
        int prepared = 0;
        for (var candidate : candidates) {
            afterId = candidate.eventId();
            if (retryAfter.containsKey(candidate.eventId())) {
                continue;
            }
            try {
                var proposal = snapshots.prepareNew(candidate, settings.apiKey());
                boolean stored = false;
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        stored = persistence.prepare(candidate, proposal);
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
                if (stored) {
                    prepared++;
                } else {
                    defer(candidate.eventId(), "EVENT_NOT_ELIGIBLE");
                }
            } catch (TriageApprovalSnapshot.InvalidSnapshot exception) {
                defer(candidate.eventId(), "STORED_ACTION_INVALID");
            } catch (DataAccessException exception) {
                defer(candidate.eventId(), "APPROVAL_STORAGE_UNAVAILABLE");
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }
            }
        }
        return prepared;
    }

    private void defer(long eventId, String reason) {

        retryAfter.put(eventId, clock.instant().plusSeconds(300));
        if (retryAfter.size() > 1024) {
            retryAfter.remove(retryAfter.keySet().iterator().next());
        }
        LOG.warn("triage approval eventId={} code={} retryAfterSeconds=300", eventId, reason);
    }
}

package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageNotificationPersistence;
import io.aegistriage.triage.TriageNotificationPersistence.Claim;
import io.aegistriage.triage.TriageNotificationPersistence.Outcome;
import io.aegistriage.triage.TriageNotificationPersistence.Result;
import java.time.Clock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;

final class TriageNotificationWorker {

    private static final Logger LOG = LoggerFactory.getLogger(TriageNotificationWorker.class);
    private final TriageNotificationPersistence persistence;
    private final TriageNotificationRenderer renderer;
    private final SlackIncomingWebhook slack;
    private final TriageNotificationSettings settings;
    private final Clock ioClock;
    private long afterId;

    TriageNotificationWorker(TriageNotificationPersistence persistence, TriageNotificationRenderer renderer,
            SlackIncomingWebhook slack, TriageNotificationSettings settings, Clock ioClock) {

        this.persistence = persistence;
        this.renderer = renderer;
        this.slack = slack;
        this.settings = settings;
        this.ioClock = ioClock;
    }

    @Scheduled(fixedDelayString = "${aegis.notification.poll-delay:1s}")
    void poll() {

        try {
            runBatch();
        } catch (DataAccessException exception) {
            LOG.warn("triage notification code=NOTIFICATION_STORAGE_UNAVAILABLE");
        }
    }

    synchronized int runBatch() {

        persistence.recoverExpired();
        var candidates = persistence.candidates(afterId);
        if (candidates.isEmpty() && afterId > 0) {
            afterId = 0;
            candidates = persistence.candidates(0);
        }
        int deliveries = 0;
        for (long id : candidates) {
            afterId = id;
            java.time.Instant deadline = ioClock.instant().plus(settings.requestTimeout());
            long started = System.nanoTime();
            Claim claim = persistence.claim(id, settings.claimLease());
            if (claim == null) {
                continue;
            }
            String payload;
            try {
                payload = renderer.render(claim);
            } catch (TriageApprovalSnapshot.InvalidSnapshot | TriageNotificationRenderer.InvalidMessage exception) {
                save(() -> persistence.finish(claim, new Outcome(Result.FAILED, "STORED_NOTIFICATION_INVALID", null)));
                continue;
            }
            Claim frozen = persistence.freeze(claim, payload);
            if (frozen == null) {
                continue;
            }
            Claim permitted = persistence.authorize(frozen);
            if (permitted == null) {
                continue;
            }
            long remaining = settings.requestTimeout().toNanos() - (System.nanoTime() - started);
            java.time.Instant monotonicDeadline = ioClock.instant().plusNanos(Math.max(0, remaining));
            var response = slack.send(payload, deadline.isBefore(monotonicDeadline) ? deadline : monotonicDeadline);
            Outcome outcome = new Outcome(Result.valueOf(response.kind().name()), response.reasonCode(),
                    response.retryAfter());
            save(() -> persistence.finish(permitted, outcome));
            deliveries++;
        }
        return deliveries;
    }

    private void save(Supplier<Boolean> operation) {

        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                operation.get();
                return;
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
    }
}

package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageAnalysisPersistence;
import io.aegistriage.triage.TriageAnalysisPersistence.Resolution;
import io.aegistriage.triage.TriageAnalysisPersistence.Ticket;
import io.aegistriage.triage.TriageAnalysisPersistence.Usage;
import io.aegistriage.triage.TriageAnalysisPersistence.Work;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import tools.jackson.databind.json.JsonMapper;

// 짧은 영속 작업과 네트워크를 분리하며 프로세스 재시작은 새 생성 권한이 아님.
final class TriageAnalysisWorker {

    private static final Logger LOG = LoggerFactory.getLogger(TriageAnalysisWorker.class);
    private final TriageAnalysisPersistence persistence;
    private final TriageAiSettings settings;
    private final TriageAnalysisContext contexts;
    private final TriageAnalysisOutput outputs;
    private final TriageAnalysisDecision decisions = new TriageAnalysisDecision();
    private final OpenAiResponses provider;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    TriageAnalysisWorker(TriageAnalysisPersistence persistence, TriageAiSettings settings,
            FingerprintV1 fingerprints, TriageApiSettings apiSettings, OpenAiResponses provider, Clock clock) {

        this.persistence = persistence;
        this.settings = settings;
        TriageEvidence evidence = new TriageEvidence(fingerprints);
        this.contexts = new TriageAnalysisContext(evidence, Map.of(), apiSettings.allowedRoutes(),
                new TriageAnalysisContext.Limits());
        this.outputs = new TriageAnalysisOutput(evidence, settings.snapshot().targets());
        this.provider = provider;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${aegis.ai.poll-delay:5s}")
    void poll() {

        try {
            runOne();
        } catch (DataAccessException | IllegalStateException exception) {
            LOG.warn("triage analysis scan deferred code=ANALYSIS_STORAGE_UNAVAILABLE");
        }
    }

    boolean runOne() {

        if (!settings.enabled() && !settings.fallbackOnly()) {
            return false;
        }
        persistence.enqueueMissing();
        TriageAiSettings.Snapshot config = settings.snapshot();
        Work work = persistence.claim(config);
        if (work == null) {
            return false;
        }
        if (work.failure() != null) {
            finish(work, Resolution.fallback(work.failure()));
            return true;
        }
        if (settings.fallbackOnly()) {
            finish(work, Resolution.fallback("AI_DISABLED"));
            return true;
        }
        // DB의 시험 Clock과 I/O 절대 기한을 분리하고 이 실행 안에서 다시 연장하지 않음.
        Duration remaining = Duration.between(clock.instant(), work.deadline());
        Instant ioDeadline = Instant.now().plus(remaining.isNegative() ? Duration.ZERO : remaining);
        TriageAnalysisContext.Selection selected = null;
        for (int number = 1; number <= 2; number++) {
            var reservation = persistence.reserve(work, config, number);
            work = reservation.work();
            if (reservation.failure() != null) {
                finish(work, Resolution.fallback(reservation.failure()));
                return true;
            }
            Ticket ticket = reservation.ticket();
            AtomicReference<String> countFailure = new AtomicReference<>();
            Work reservedWork = work;
            if (selected == null) {
                AtomicInteger candidates = new AtomicInteger();
                selected = contexts.select(work.payload(), work.truncated(), List.of(), context -> {
                    if (candidates.incrementAndGet() > 11) {
                        countFailure.set("CONTEXT_LIMIT_EXCEEDED");
                        throw new CountAborted();
                    }
                    if (TriageEvidence.storageBytes(json.readTree(context)) > 16384) {
                        return Integer.MAX_VALUE;
                    }
                    return count(reservedWork, config, ticket, context, false, ioDeadline, countFailure);
                }, 0);
            } else {
                try {
                    int tokens = count(work, config, ticket, selected.contextJson(), true, ioDeadline, countFailure);
                    if (tokens > 4096) {
                        countFailure.set("CONTEXT_LIMIT_EXCEEDED");
                    } else {
                        selected = new TriageAnalysisContext.Selection(selected.contextJson(), null, tokens, 1024);
                    }
                } catch (CountAborted exception) {
                    // 아래 정적 사유와 미전송 예약 정산으로 수습.
                }
            }
            if (!selected.ready() || countFailure.get() != null) {
                settle(ticket, null);
                String failure = countFailure.get() != null ? countFailure.get() : selected.fallbackReason().name();
                finish(work, Resolution.fallback(failure));
                return true;
            }
            var start = persistence.startGeneration(work, ticket, selected.contextJson());
            work = start.work();
            if (start.failure() != null) {
                settle(ticket, null);
                finish(work, Resolution.fallback(start.failure()));
                return true;
            }
            OpenAiResponses.Generation generated = provider.generate(selected.contextJson(), config,
                    number == 2, ticket.clientRequestId(), ioDeadline);
            OpenAiResponses.Usage usage = generated.usage();
            boolean safeUsage = usage == null || (usage.inputTokens() >= 0 && usage.inputTokens() <= 4096
                    && usage.outputTokens() >= 0 && usage.outputTokens() <= 1024);
            settle(ticket, safeUsage && usage != null ? new Usage(usage.inputTokens(), usage.outputTokens(),
                    generated.providerRequestId(), generated.responseId(), generated.returnedModel()) : null);
            if (!safeUsage || generated.failure() != null) {
                String reason = safeUsage
                        ? ((TriageAnalysisDecision.Fallback) decisions.providerFailure(generated.failure(), number))
                            .reasonCode().name()
                        : "LLM_RESULT_UNKNOWN";
                finish(work, Resolution.fallback(reason));
                return true;
            }
            var validation = outputs.validate(generated.output(), selected);
            var decision = decisions.decide(validation, number, work.deadline().isAfter(clock.instant()));
            if (decision instanceof TriageAnalysisDecision.Accepted accepted) {
                // 원래 길이·권한 검증 후 알려진 서버 비밀도 마스킹하고 동일 스키마/근거를 재검증.
                var masked = new SensitiveDataMasker().maskTree(json.valueToTree(accepted.analysis()),
                        settings.apiKey());
                var safe = outputs.validate(json.writeValueAsString(masked).getBytes(StandardCharsets.UTF_8), selected);
                if (!safe.valid()) {
                    finish(work, Resolution.fallback(safe.reason().name()));
                } else {
                    finish(work, new Resolution(false, null, json.writeValueAsString(safe.analysis())));
                }
                return true;
            }
            if (decision instanceof TriageAnalysisDecision.Fallback fallback) {
                finish(work, Resolution.fallback(fallback.reasonCode().name()));
                return true;
            }
        }
        throw new IllegalStateException("Analysis correction exceeded its bound");
    }

    private int count(Work work, TriageAiSettings.Snapshot config, Ticket ticket, String context,
            boolean correction, Instant deadline, AtomicReference<String> failure) {

        String denied = persistence.beforeNetwork(work);
        if (denied != null) {
            failure.set(denied);
            throw new CountAborted();
        }
        try {
            return provider.count(context, config, correction, ticket.clientRequestId(), deadline);
        } catch (OpenAiResponses.Failure exception) {
            var decision = (TriageAnalysisDecision.Fallback) decisions.providerFailure(
                    exception.reason(), ticket.number());
            failure.set(decision.reasonCode().name());
            throw new CountAborted();
        }
    }

    private void settle(Ticket ticket, Usage usage) {

        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                persistence.settle(ticket, usage);
                return;
            } catch (DataAccessException exception) {
                if (attempt == 1) {
                    throw exception;
                }
                backoff(exception);
            }
        }
    }

    private void finish(Work work, Resolution result) {

        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                boolean stored = persistence.finish(work, result);
                LOG.info("triage analysis eventId={} finalized={} code={}", work.eventId(), stored,
                        result.fallback() ? result.reason() : "ANALYSIS_VALIDATED");
                return;
            } catch (DataAccessException exception) {
                if (attempt == 1) {
                    throw exception;
                }
                backoff(exception);
            }
        }
    }

    private void backoff(DataAccessException failure) {

        try {
            Thread.sleep(50);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure;
        }
    }

    private static final class CountAborted extends RuntimeException {

        private CountAborted() {

            super("Analysis input counting stopped", null, false, false);
        }
    }
}

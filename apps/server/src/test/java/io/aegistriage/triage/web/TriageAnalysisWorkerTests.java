package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.aegistriage.triage.TriageAnalysisPersistence;
import io.aegistriage.triage.TriageAnalysisPersistence.Reservation;
import io.aegistriage.triage.TriageAnalysisPersistence.Resolution;
import io.aegistriage.triage.TriageAnalysisPersistence.Start;
import io.aegistriage.triage.TriageAnalysisPersistence.Ticket;
import io.aegistriage.triage.TriageAnalysisPersistence.Work;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.DataAccessResourceFailureException;

class TriageAnalysisWorkerTests {

    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    private static final String INPUT = """
            {"source":"sample","service":"sample-api","environment":"prod",
             "eventType":"UNHANDLED_EXCEPTION","exception":{"type":"java.lang.RuntimeException",
             "message":"connection unavailable","stackTrace":["at org.our.sadari.Data.run(Data.java:20)"]}}
            """;
    private static final byte[] VALID = """
            {"schemaVersion":"1","summary":"장애 검토","severity":"HIGH","rootCause":"연결 확인 필요",
             "evidence":[{"stackFrameIndexes":[0]}],"confidence":0.8,
             "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
             "parameters":{"title":"장애 검토","description":"수동 확인"}}}
            """.getBytes(StandardCharsets.UTF_8);
    private final TriageAnalysisPersistence persistence = mock(TriageAnalysisPersistence.class);
    private final OpenAiResponses provider = mock(OpenAiResponses.class);
    private final Work work = new Work(1L, 2L, "execution", 1, 1, NOW.plusSeconds(60), INPUT, false, null);
    private TriageAnalysisWorker worker;

    @BeforeEach
    void prepare() {

        worker = worker(true);
        when(persistence.claim(any())).thenReturn(work);
        when(persistence.reserve(any(), any(), anyInt())).thenAnswer(invocation -> {
            int number = invocation.getArgument(2);
            return new Reservation(invocation.getArgument(0),
                    new Ticket(number, number, "synthetic-request-" + number), null);
        });
        when(persistence.startGeneration(any(), any(), anyString())).thenReturn(new Start(work, null));
        when(persistence.finish(any(), any())).thenReturn(true);
        when(provider.count(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(100);
    }

    @Test
    void explicitFallbackOnlyCompletesBeforeReservationsOrProviderCalls() {

        worker = worker(false, true);
        assertThat(worker.runOne()).isTrue();
        assertThat(finalResult().reason()).isEqualTo("AI_DISABLED");
        verify(persistence, never()).reserve(any(), any(), anyInt());
        verify(persistence, never()).beforeNetwork(any());
        verify(persistence, never()).settle(any(), any());
        verifyNoInteractions(provider);
    }

    @Test
    void fallbackOnlyPreservesRecoveryAndSourceFailureInsteadOfReportingAiDisabled() {

        worker = worker(false, true);
        when(persistence.claim(any())).thenReturn(new Work(1L, 2L, "execution", 1, 1, NOW.plusSeconds(60),
                INPUT, false, "LLM_RESULT_UNKNOWN"));
        assertThat(worker.runOne()).isTrue();
        assertThat(finalResult().reason()).isEqualTo("LLM_RESULT_UNKNOWN");
        verify(persistence, never()).reserve(any(), any(), anyInt());
        verifyNoInteractions(provider);
    }

    @Test
    void savesOneValidatedResponseAndRetriesOnlyAccountingAndFinalStorage() {

        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(generated(VALID));
        doThrow(new DataAccessResourceFailureException("synthetic accounting failure"))
                .doNothing().when(persistence).settle(any(), any());
        when(persistence.finish(any(), any())).thenThrow(new DataAccessResourceFailureException("synthetic save"))
                .thenReturn(true);
        assertThat(worker.runOne()).isTrue();
        verify(provider, times(1)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        verify(persistence, times(2)).settle(any(), any());
        verify(persistence, times(2)).finish(any(), any());
        assertThat(finalResult().fallback()).isFalse();
    }

    @Test
    void correctsFormatOnceAndNeverReplaysRawResponseIntoTheNextPrompt() {

        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any()))
                .thenReturn(generated("{}".getBytes(StandardCharsets.UTF_8)), generated(VALID));
        worker.runOne();
        verify(provider, times(2)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        verify(provider).count(anyString(), any(), org.mockito.ArgumentMatchers.eq(true), anyString(), any());
        assertThat(finalResult().fallback()).isFalse();
    }

    @Test
    void repeatedInvalidFormatStopsAtTwoAttempts() {

        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any()))
                .thenReturn(generated("{}".getBytes(StandardCharsets.UTF_8)));
        worker.runOne();
        verify(provider, times(2)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(finalResult().reason()).isEqualTo("FORMAT_INVALID");
    }

    @Test
    void providerTimeoutAndRateLimitNeverReceiveACorrectionCall() {

        for (var failure : List.of(TriageAnalysisDecision.ProviderFailure.TIMEOUT,
                TriageAnalysisDecision.ProviderFailure.RATE_LIMITED)) {
            org.mockito.Mockito.clearInvocations(provider, persistence);
            when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any()))
                    .thenReturn(new OpenAiResponses.Generation(null, failure, null, null, null, null));
            worker.runOne();
            verify(provider, times(1)).generate(anyString(), any(), anyBoolean(), anyString(), any());
            assertThat(finalResult().reason()).isEqualTo(failure.name());
        }
    }

    @Test
    void deniedBudgetAndSourcePermitDoNotGenerate() {

        when(persistence.reserve(any(), any(), anyInt())).thenReturn(new Reservation(work, null, "BUDGET_UNAVAILABLE"));
        worker.runOne();
        verify(provider, never()).count(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(finalResult().reason()).isEqualTo("BUDGET_UNAVAILABLE");
        org.mockito.Mockito.clearInvocations(persistence);
        when(persistence.reserve(any(), any(), anyInt()))
                .thenReturn(new Reservation(work, new Ticket(1, 1, "request"), null));
        when(persistence.beforeNetwork(any())).thenReturn("SOURCE_DISABLED");
        worker.runOne();
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(finalResult().reason()).isEqualTo("SOURCE_DISABLED");
    }

    @Test
    void countFailuresPreserveTheProviderReasonAndNeverGenerate() {

        OpenAiResponses.Failure failure = mock(OpenAiResponses.Failure.class);
        when(failure.reason()).thenReturn(TriageAnalysisDecision.ProviderFailure.RATE_LIMITED);
        when(provider.count(anyString(), any(), anyBoolean(), anyString(), any())).thenThrow(failure);
        worker.runOne();
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(finalResult().reason()).isEqualTo("RATE_LIMITED");
    }

    @Test
    void missingContextAndDisabledModeNeverGenerate() {

        when(persistence.claim(any())).thenReturn(new Work(1L, 2L, "execution", 1, 1, NOW.plusSeconds(60),
                "{}", false, null));
        worker.runOne();
        verify(provider, never()).count(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(finalResult().reason()).isEqualTo("CONTEXT_UNAVAILABLE");
        org.mockito.Mockito.clearInvocations(persistence);
        assertThat(worker(false).runOne()).isFalse();
        verify(persistence, never()).claim(any());
    }

    @Test
    void knownProviderSecretIsMaskedAfterOriginalContractValidationAndBeforePersistence() {

        byte[] output = new String(VALID, StandardCharsets.UTF_8)
                .replace("장애 검토", "synthetic-provider-secret").getBytes(StandardCharsets.UTF_8);
        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(generated(output));
        worker.runOne();
        assertThat(finalResult().fallback()).isFalse();
        assertThat(finalResult().resultJson()).contains("***").doesNotContain("synthetic-provider-secret");
    }

    @Test
    void exactFullPromptCounterStopsAfterAtMostElevenLogSelectionsWithoutGeneration() {

        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var input = (tools.jackson.databind.node.ObjectNode) json.readTree(INPUT);
        input.put("occurredAt", NOW.toString());
        var logs = input.putArray("precedingLogs");
        for (int index = 0; index < 10; index++) {
            logs.addObject().put("timestamp", NOW.toString()).put("message", "connection unavailable")
                    .put("level", "ERROR");
        }
        when(persistence.claim(any())).thenReturn(new Work(1L, 2L, "execution", 1, 1, NOW.plusSeconds(60),
                input.toString(), false, null));
        when(provider.count(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(5000);
        worker.runOne();
        verify(provider, times(11)).count(anyString(), any(), anyBoolean(), anyString(), any());
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(finalResult().reason()).isEqualTo("CONTEXT_LIMIT_EXCEEDED");
    }

    @Test
    void interruptionStopsDbBackoffWithoutRepeatingGenerationOrClaimingSuccess() {

        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(generated(VALID));
        doThrow(new DataAccessResourceFailureException("synthetic unavailable"))
                .when(persistence).settle(any(), any());
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> worker.runOne()).isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(provider, times(1)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        verify(persistence, times(1)).settle(any(), any());
        verify(persistence, never()).finish(any(), any());
    }

    private Resolution finalResult() {

        ArgumentCaptor<Resolution> result = ArgumentCaptor.forClass(Resolution.class);
        verify(persistence, org.mockito.Mockito.atLeastOnce()).finish(any(), result.capture());
        return result.getValue();
    }

    private OpenAiResponses.Generation generated(byte[] output) {

        return new OpenAiResponses.Generation(output, null, new OpenAiResponses.Usage(100, 50),
                "req_synthetic", "resp_synthetic", "gpt-6-luna");
    }

    private TriageAnalysisWorker worker(boolean enabled) {

        return worker(enabled, false);
    }

    private TriageAnalysisWorker worker(boolean enabled, boolean fallbackOnly) {

        Map<String, Object> values = new HashMap<>();
        values.put("aegis.ai.enabled", enabled);
        values.put("aegis.ai.fallback-only", fallbackOnly);
        values.put("aegis.ai.api-key", "synthetic-provider-secret");
        values.put("aegis.ai.targets", "sample-tracker");
        var settings = new Binder(new MapConfigurationPropertySource(values))
                .bind("aegis.ai", Bindable.of(TriageAiSettings.class)).get();
        var api = new TriageApiSettings("b".repeat(64), "k1", Map.of("k1", "c".repeat(64)), Set.of());
        return new TriageAnalysisWorker(persistence, settings,
                new FingerprintV1(new TriageFingerprintSettings(List.of("org.our.sadari"), Duration.ofSeconds(600))),
                api, provider, Clock.fixed(NOW, ZoneOffset.UTC));
    }
}

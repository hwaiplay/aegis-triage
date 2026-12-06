package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.aegistriage.triage.web.TriageAnalysisDecision.Accepted;
import io.aegistriage.triage.web.TriageAnalysisDecision.Correction;
import io.aegistriage.triage.web.TriageAnalysisDecision.Decision;
import io.aegistriage.triage.web.TriageAnalysisDecision.Fallback;
import io.aegistriage.triage.web.TriageAnalysisDecision.ProviderFailure;
import io.aegistriage.triage.web.TriageAnalysisOutput.Reason;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TriageAnalysisDecisionTests {

    private final TriageEvidence evidence = new TriageEvidence(new FingerprintV1(
            new TriageFingerprintSettings(List.of("org.our.sadari"), Duration.ofSeconds(600))));
    private final TriageAnalysisOutput output = new TriageAnalysisOutput(evidence, Set.of("sample-tracker"));
    private final TriageAnalysisDecision policy = new TriageAnalysisDecision();
    private final TriageAnalysisContext.Selection context = new TriageAnalysisContext(evidence, Map.of(), Set.of(),
            new TriageAnalysisContext.Limits()).select("""
                    {"exception":{"type":"java.sql.SQLException","message":"connection unavailable"}}
                    """, false, List.of(), text -> 10, 0);

    @Test
    void fakeProviderFormatFailureThenValidCorrectionNeedsOnlyTwoResponses() {

        AtomicInteger calls = new AtomicInteger();
        List<String> responses = List.of("{", validJson());
        Decision first = policy.decide(validate(responses.get(calls.getAndIncrement())), 1, true);
        assertThat(first).isInstanceOf(Correction.class);
        assertThat(((Correction) first).instruction()).isEqualTo("지정된 스키마와 일치하는 JSON 객체만 반환하세요.");
        Decision second = policy.decide(validate(responses.get(calls.getAndIncrement())), 2, true);
        assertThat(second).isInstanceOf(Accepted.class);
        assertThat(calls).hasValue(2);
    }

    @Test
    void fakeProviderRepeatedInvalidOutputTerminatesInSeparateSafeFallback() {

        var invalid = validate("{\"summary\":\"password=synthetic-invalid\"}");
        assertThat(policy.decide(invalid, 1, true)).isInstanceOf(Correction.class);
        Decision second = policy.decide(invalid, 2, true);
        assertThat(second).isInstanceOf(Fallback.class);
        Fallback fallback = (Fallback) second;
        assertThat(fallback.manualReviewRequired()).isTrue();
        assertThat(fallback.reasonCode()).isEqualTo(Reason.FORMAT_INVALID);
        assertThat(fallback.toString())
                .doesNotContain("synthetic-invalid", "confidence", "rootCause", "suggestedAction");
    }

    @Test
    void onlyInitialParseOrFormatFailuresWithAvailableCorrectionBudgetPermitCorrection() {

        for (String response : List.of("{", "{}")) {
            var invalid = validate(response);
            assertThat(policy.decide(invalid, 1, true)).isInstanceOf(Correction.class);
            assertThat(((Fallback) policy.decide(invalid, 1, false)).reasonCode())
                    .isEqualTo(Reason.BUDGET_UNAVAILABLE);
            assertThat(policy.decide(invalid, 2, true)).isInstanceOf(Fallback.class);
            assertThat(policy.decide(invalid, 2, false)).isInstanceOf(Fallback.class);
        }
    }

    @Test
    void validResponsesRemainAcceptedEvenWhenThereIsNoBudgetForAnotherCall() {

        for (int attempt : List.of(1, 2)) {
            assertThat(policy.decide(validate(validJson()), attempt, false)).isInstanceOf(Accepted.class);
        }
    }

    @Test
    void semanticUnsafeContextAndOversizeFailuresNeverRequestCorrection() {

        List<TriageAnalysisOutput.Validation> failures = List.of(
                validate(validJson().replace("CREATE_ISSUE", "RUN_SHELL")),
                validate(validJson().replace("\"causeIndexes\":[0]", "\"causeIndexes\":[7]")),
                validate("{\"summary\":1,\"summary\":2}"),
                validate(" ".repeat(16385)),
                output.validate(validJson().getBytes(StandardCharsets.UTF_8), null));
        for (var failure : failures) {
            assertThat(policy.decide(failure, 1, true)).isInstanceOf(Fallback.class);
        }
    }

    @Test
    void timeoutRateLimitRefusalTruncationUnknownResultAndHostBudgetFailureImmediatelyFallback() {

        for (ProviderFailure failure : ProviderFailure.values()) {
            for (int attempt : List.of(1, 2)) {
                Decision decision = policy.providerFailure(failure, attempt);
                assertThat(decision).as(failure + " attempt " + attempt).isInstanceOf(Fallback.class);
                assertThat(((Fallback) decision).manualReviewRequired()).isTrue();
            }
        }
        assertThat(((Fallback) policy.providerFailure(ProviderFailure.RESULT_UNKNOWN, 1)).reasonCode())
                .isEqualTo(Reason.LLM_RESULT_UNKNOWN);
        assertThat(((Fallback) policy.providerFailure(null, 1)).reasonCode()).isEqualTo(Reason.LLM_RESULT_UNKNOWN);
        assertThat(((Fallback) policy.decide(null, 1, true)).reasonCode()).isEqualTo(Reason.LLM_RESULT_UNKNOWN);
    }

    @Test
    void invalidAttemptNumbersFailClosedEvenForAnOtherwiseValidResponse() {

        for (int attempt : List.of(Integer.MIN_VALUE, -1, 0, 3, Integer.MAX_VALUE)) {
            assertThat(((Fallback) policy.decide(validate(validJson()), attempt, true)).reasonCode())
                    .isEqualTo(Reason.INVALID_ATTEMPT);
            assertThat(((Fallback) policy.providerFailure(ProviderFailure.TIMEOUT, attempt)).reasonCode())
                    .isEqualTo(Reason.INVALID_ATTEMPT);
        }
    }

    private TriageAnalysisOutput.Validation validate(String response) {

        return output.validate(response.getBytes(StandardCharsets.UTF_8), context);
    }

    private String validJson() {

        return """
                {"schemaVersion":"1","summary":"sample","severity":"HIGH","rootCause":"needs review",
                 "evidence":[{"causeIndexes":[0]}],"confidence":0.5,
                 "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
                 "parameters":{"title":"review","description":"manual review"}}}
                """;
    }
}

package io.aegistriage.triage.web;

import io.aegistriage.triage.web.TriageAnalysisOutput.Reason;

// 호출 횟수 영속 예약·SDK 재시도는 Task 3c 책임. 추가 호출 가능 여부만 판정.
final class TriageAnalysisDecision {

    Decision decide(TriageAnalysisOutput.Validation validation, int attempt, boolean correctionBudgetAvailable) {

        if (attempt < 1 || attempt > 2) {
            return fallback(Reason.INVALID_ATTEMPT);
        }
        if (validation == null) {
            return fallback(Reason.LLM_RESULT_UNKNOWN);
        }
        if (validation.valid()) {
            return new Accepted(validation.analysis());
        }
        Reason reason = validation.reason();
        if (attempt == 1 && (reason == Reason.PARSE_INVALID || reason == Reason.FORMAT_INVALID)) {
            if (!correctionBudgetAvailable) {
                return fallback(Reason.BUDGET_UNAVAILABLE);
            }
            return new Correction(reason, "지정된 스키마와 일치하는 JSON 객체만 반환하세요.");
        }
        return fallback(reason);
    }

    Decision providerFailure(ProviderFailure failure, int attempt) {

        if (attempt < 1 || attempt > 2) {
            return fallback(Reason.INVALID_ATTEMPT);
        }
        if (failure == null) {
            return fallback(Reason.LLM_RESULT_UNKNOWN);
        }
        return fallback(switch (failure) {
            case TIMEOUT -> Reason.TIMEOUT;
            case RATE_LIMITED -> Reason.RATE_LIMITED;
            case REFUSAL -> Reason.REFUSAL;
            case OUTPUT_TRUNCATED -> Reason.OUTPUT_TRUNCATED;
            case RESULT_UNKNOWN -> Reason.LLM_RESULT_UNKNOWN;
            case BUDGET_UNAVAILABLE -> Reason.BUDGET_UNAVAILABLE;
        });
    }

    private Fallback fallback(Reason reason) {

        return new Fallback(reason, "자동 분석을 완료하지 못했습니다. 정제된 이벤트 정보를 사람이 확인해 주세요.", true);
    }

    sealed interface Decision permits Accepted, Correction, Fallback {
    }

    record Accepted(TriageAnalysisOutput.Analysis analysis) implements Decision {
    }

    record Correction(Reason reasonCode, String instruction) implements Decision {
    }

    record Fallback(Reason reasonCode, String summary, boolean manualReviewRequired) implements Decision {
    }

    enum ProviderFailure {
        TIMEOUT, RATE_LIMITED, REFUSAL, OUTPUT_TRUNCATED, RESULT_UNKNOWN, BUDGET_UNAVAILABLE
    }
}

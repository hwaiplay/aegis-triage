package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class TriageAiSettingsTests {

    @Test
    void disabledDefaultsNeedNoCredentialOrLogicalTarget() {

        TriageAiSettings settings = bind(Map.of());
        assertThat(settings.enabled()).isFalse();
        assertThat(settings.fallbackOnly()).isFalse();
        assertThat(settings.apiKey()).isEmpty();
        assertThat(settings.snapshot().provider()).isEqualTo("openai");
        assertThat(settings.snapshot().model()).isEqualTo("gpt-6-luna");
        assertThat(settings.snapshot().monthlyBudgetUsd()).isEqualByComparingTo("10");
        assertThat(settings.snapshot().dailyBudgetUsd()).isEqualByComparingTo("1");
        assertThat(settings.snapshot().dailyCallLimit()).isEqualTo(100);
        assertThat(settings.snapshot().connectTimeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(settings.snapshot().requestTimeout()).isEqualTo(Duration.ofSeconds(15));
        assertThat(settings.snapshot().jobTimeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(settings.snapshot().claimLease()).isEqualTo(Duration.ofSeconds(90));
        assertThat(settings.snapshot().pollDelay()).isEqualTo(Duration.ofSeconds(5));
        assertThat(settings.snapshot().maxCost()).isEqualByComparingTo("0.00092160");
    }

    @Test
    void fallbackOnlyNeedsNoAiCredentialOrTargetAndCannotEnablePaidAi() {

        TriageAiSettings settings = bind(Map.of("fallback-only", "true"));
        assertThat(settings.fallbackOnly()).isTrue();
        assertThat(settings.enabled()).isFalse();
        assertThat(settings.apiKey()).isEmpty();
        assertThat(settings.snapshot().targets()).isEmpty();
        assertThatThrownBy(() -> bind(Map.of("enabled", "true", "fallback-only", "true")))
                .hasRootCauseMessage("AI and fallback-only modes cannot be enabled together");
    }

    @Test
    void fallbackOnlyRejectsKnownCredentialCollisionsBeforeTheConfigurationCanBePersisted() {

        String secret = "opaque-server-credential";
        for (String field : java.util.List.of("model", "targets")) {
            Map<String, String> properties = new HashMap<>(Map.of("fallback-only", "true", "api-key", secret,
                    "input-usd-per-million", "0.10", "output-usd-per-million", "0.50"));
            properties.put(field, secret);
            assertThatThrownBy(() -> bind(properties))
                    .hasRootCauseMessage("Missing or invalid enabled AI configuration")
                    .satisfies(failure -> {
                        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                            assertThat(cause.toString()).doesNotContain(secret);
                        }
                    });
            properties.put("fallback-only", "false");
            assertThat(bind(properties).enabled()).isFalse();
        }
    }

    @Test
    void enabledConfigurationRequiresCredentialAndPiiFreeRegisteredTargets() {

        assertThatThrownBy(() -> bind(Map.of("enabled", "true")))
                .hasRootCauseMessage("Missing or invalid enabled AI configuration");
        assertThatThrownBy(() -> bind(Map.of("enabled", "true", "api-key", "synthetic-secret")))
                .hasRootCauseMessage("Missing or invalid enabled AI configuration");
        for (String target : new String[] {"https://example.invalid", "*", "01012345678"}) {
            assertThatThrownBy(() -> bind(Map.of("targets", target)))
                    .hasRootCauseMessage("Invalid AI limits, model or logical target configuration");
        }
        TriageAiSettings settings = bind(Map.of("enabled", "true", "api-key", "synthetic-provider-secret",
                "targets", "sample-tracker-project"));
        assertThat(settings.enabled()).isTrue();
        assertThat(settings.snapshot().targets()).containsExactly("sample-tracker-project");
        assertThat(settings.toString()).doesNotContain("synthetic-provider-secret");
        assertThat(settings.snapshot().toString()).doesNotContain("synthetic-provider-secret");
    }

    @Test
    void nonDefaultModelsRequireBothPricesAndPreserveConfiguredMonthlyLimit() {

        assertThatThrownBy(() -> bind(Map.of("model", "sample-model")))
                .hasRootCauseMessage("Invalid AI limits, model or logical target configuration");
        assertThatThrownBy(() -> bind(Map.of("model", "sample-model", "input-usd-per-million", "0.2")))
                .hasRootCauseMessage("Invalid AI limits, model or logical target configuration");
        TriageAiSettings settings = bind(Map.of("model", "sample-model", "input-usd-per-million", "0.2",
                "output-usd-per-million", "0.8", "monthly-budget-usd", "20"));
        assertThat(settings.snapshot().model()).isEqualTo("sample-model");
        assertThat(settings.snapshot().monthlyBudgetUsd()).isEqualByComparingTo("20");
        assertThat(settings.snapshot().maxCost()).isEqualByComparingTo("0.00163840");
        assertThatThrownBy(() -> bind(Map.of("input-usd-per-million", "0.01")))
                .hasRootCauseMessage("AI prices must not underestimate the configured model");
    }

    @Test
    void rejectsInvalidMoneyAndTimeRelationshipsWithoutCredentialValues() {

        for (Map<String, String> invalid : java.util.List.of(
                Map.of("monthly-budget-usd", "0"),
                Map.of("monthly-budget-usd", "10001"),
                Map.of("daily-budget-usd", "11"),
                Map.of("monthly-budget-usd", "10.000000001"),
                Map.of("daily-call-limit", "0"),
                Map.of("connect-timeout", "1ns"),
                Map.of("connect-timeout", "16s"),
                Map.of("request-timeout", "PT15.000001S"),
                Map.of("request-timeout", "61s"),
                Map.of("job-timeout", "PT60.000000001S"),
                Map.of("claim-lease", "PT90.000000001S"),
                Map.of("claim-lease", "60s"),
                Map.of("poll-delay", "1ns"),
                Map.of("poll-delay", "0s"),
                Map.of("provider", "sample-provider"))) {
            assertThatThrownBy(() -> bind(invalid))
                    .hasRootCauseMessage("Invalid AI limits, model or logical target configuration");
        }
        String secret = "synthetic-secret\nheader-injection";
        assertThatThrownBy(() -> bind(Map.of("enabled", "true", "api-key", secret,
                "targets", "sample-tracker-project")))
                .satisfies(failure -> {
                    Throwable cause = failure;
                    while (cause != null) {
                        assertThat(cause.toString()).doesNotContain(secret);
                        cause = cause.getCause();
                    }
                });
        TriageAiSettings minimum = bind(Map.of("connect-timeout", "1ms", "request-timeout", "2ms",
                "job-timeout", "3ms", "claim-lease", "4ms", "poll-delay", "1ms"));
        assertThat(minimum.snapshot().jobTimeout()).isEqualTo(Duration.ofMillis(3));
        assertThat(minimum.snapshot().claimLease()).isEqualTo(Duration.ofMillis(4));
    }

    private TriageAiSettings bind(Map<String, String> values) {

        Map<String, String> properties = new HashMap<>();
        properties.put("aegis.ai.enabled", "false");
        values.forEach((key, value) -> properties.put("aegis.ai." + key, value));
        return new Binder(new MapConfigurationPropertySource(properties))
                .bind("aegis.ai", Bindable.of(TriageAiSettings.class)).get();
    }
}

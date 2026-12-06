package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class TriageConfigurationTests {

    @Test
    void bindsTypedLimitsAndRefusesMissingAuthentication() {

        context().run(context -> assertThat(context).hasFailed());
        configured().run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(Clock.class);
            assertThat(context.getBean(TriageInputLimits.class).bodySize().toBytes()).isEqualTo(262144);
            assertThat(context.getBean(TriageInputLimits.class).logWindow().toSeconds()).isEqualTo(60);
        });
    }

    @Test
    void rejectsMixedProfilesAndUnsafeLimits() {

        configured().withInitializer(context -> context.getEnvironment().setActiveProfiles("local", "db"))
                .run(context -> assertThat(context).hasFailed());
        configured().withPropertyValues("aegis.triage.limits.body-size=1MB")
                .run(context -> assertThat(context).hasFailed());
        configured().withPropertyValues("aegis.triage.limits.log-count=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void invalidSecretConfigurationDoesNotExposeRejectedValuesInTheExceptionChain() {

        configured().withPropertyValues("aegis.triage.payload-keys.k1=private-invalid-secret")
                .run(context -> {
                    assertThat(context).hasFailed();
                    StringWriter stack = new StringWriter();
                    context.getStartupFailure().printStackTrace(new PrintWriter(stack));
                    assertThat(stack.toString()).doesNotContain("private-invalid-secret");
                });
    }


    @Test
    void bindsDocumentedEnvironmentVariableNames() {

        String token = "synthetic_operator_token_for_settings_tests";
        java.util.Map<String, Object> environment = java.util.Map.of(
                "AEGIS_TRIAGE_OPERATORTOKENHASH", TriageApiSettings.sha256(token),
                "AEGIS_TRIAGE_ACTIVEKEYID", "k1",
                "AEGIS_TRIAGE_PAYLOADKEYS_K1", "c".repeat(64),
                "AEGIS_TRIAGE_ALLOWEDROUTES_0", "/api/items/{id}");
        context().withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                new org.springframework.core.env.SystemEnvironmentPropertySource("systemEnvironment", environment)))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    TriageApiSettings settings = context.getBean(TriageApiSettings.class);
                    assertThat(settings.operatorMatches(token)).isTrue();
                    assertThat(settings.activeHashVersion()).isEqualTo("json1_k1");
                    assertThat(settings.allowsRoute("/api/items/{id}")).isTrue();
                });
    }

    private ApplicationContextRunner configured() {

        return context().withPropertyValues(
                "aegis.triage.operator-token-hash=" + "b".repeat(64),
                "aegis.triage.active-key-id=k1",
                "aegis.triage.payload-keys.k1=" + "c".repeat(64));
    }

    private ApplicationContextRunner context() {

        return new ApplicationContextRunner().withUserConfiguration(TriageApiConfiguration.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("db"));
    }
}

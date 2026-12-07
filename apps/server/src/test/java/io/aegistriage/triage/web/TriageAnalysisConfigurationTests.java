package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.aegistriage.triage.TriageAnalysisPersistence;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class TriageAnalysisConfigurationTests {

    @Test
    void disabledDefaultsCreateNeitherWorkerNorProvider() {

        context().run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(TriageAnalysisWorker.class).doesNotHaveBean(OpenAiResponses.class));
    }

    @Test
    void fallbackEnvironmentStartsWorkerWithoutAiSecretOrLogicalTargets() {

        context().withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                new SystemEnvironmentPropertySource("fallbackEnvironment",
                        Map.of("AEGIS_AI_FALLBACK_ONLY", "true", "AEGIS_AI_ENABLED", "false"))))
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(TriageAnalysisWorker.class);
                    var settings = context.getBean(TriageAiSettings.class);
                    assertThat(settings.fallbackOnly()).isTrue();
                    assertThat(settings.enabled()).isFalse();
                    assertThat(settings.apiKey()).isEmpty();
                    assertThat(settings.snapshot().targets()).isEmpty();
                });
    }

    @Test
    void realAiStillRequiresExplicitConfigurationAndRejectsSimultaneousFallbackMode() {

        context().withPropertyValues("aegis.ai.enabled=true").run(context -> assertThat(context).hasFailed());
        context().withPropertyValues("aegis.ai.enabled=true", "aegis.ai.api-key=synthetic-provider-secret",
                        "aegis.ai.targets=sample-tracker")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(TriageAnalysisWorker.class));
        context().withPropertyValues("aegis.ai.enabled=true", "aegis.ai.fallback-only=true")
                .run(context -> assertThat(context).hasFailed());
    }

    private ApplicationContextRunner context() {

        return new ApplicationContextRunner()
                .withUserConfiguration(TriageApiConfiguration.class, TriageAnalysisConfiguration.class, Fixtures.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("db"))
                .withPropertyValues("aegis.triage.operator-token-hash=" + "b".repeat(64),
                        "aegis.triage.active-key-id=k1", "aegis.triage.payload-keys.k1=" + "c".repeat(64));
    }

    @Configuration(proxyBeanMethods = false)
    static class Fixtures {

        @Bean
        TriageAnalysisPersistence persistence() {

            return mock(TriageAnalysisPersistence.class);
        }

        @Bean
        FingerprintV1 fingerprints() {

            return new FingerprintV1(
                    new TriageFingerprintSettings(List.of("org.our.sadari"), Duration.ofSeconds(600)));
        }
    }
}

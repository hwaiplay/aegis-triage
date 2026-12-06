package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageAnalysisPersistence;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@Profile("db")
@ConditionalOnProperty(prefix = "aegis.ai", name = "enabled", havingValue = "true")
@EnableScheduling
class TriageAnalysisConfiguration {

    @Bean(destroyMethod = "close")
    OpenAiResponses openAiResponses(TriageAiSettings settings) {

        return new OpenAiResponses(settings, Clock.systemUTC());
    }

    @Bean
    TriageAnalysisWorker triageAnalysisWorker(TriageAnalysisPersistence persistence, TriageAiSettings settings,
            FingerprintV1 fingerprints, TriageApiSettings apiSettings, OpenAiResponses provider, Clock clock) {

        return new TriageAnalysisWorker(persistence, settings, fingerprints, apiSettings, provider, clock);
    }
}

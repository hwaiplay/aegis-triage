package io.aegistriage.triage.web;

import java.time.Clock;
import java.util.Arrays;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@Profile("db")
@EnableConfigurationProperties({TriageApiSettings.class, TriageInputLimits.class,
        TriageFingerprintSettings.class, TriageAiSettings.class, TriageApprovalSettings.class,
        TriageNotificationSettings.class, TriageDecisionSettings.class, TriageExecutionSettings.class})
class TriageApiConfiguration {

    @Bean
    Clock triageClock(Environment environment) {

        if (Arrays.asList(environment.getActiveProfiles()).contains("local")) {
            throw new IllegalStateException("local and db profiles must not be combined");
        }
        if (environment.matchesProfiles("prod")) {
            String truststorePassword = environment.getProperty("AEGIS_DB_TRUSTSTORE_PASSWORD");
            if (truststorePassword == null || truststorePassword.isBlank()) {
                throw new IllegalStateException("Missing production database truststore configuration");
            }
        }
        return Clock.systemUTC();
    }
}

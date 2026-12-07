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
        TriageNotificationSettings.class, TriageDecisionSettings.class})
class TriageApiConfiguration {

    @Bean
    Clock triageClock(Environment environment) {

        if (Arrays.asList(environment.getActiveProfiles()).contains("local")) {
            throw new IllegalStateException("local and db profiles must not be combined");
        }
        return Clock.systemUTC();
    }
}

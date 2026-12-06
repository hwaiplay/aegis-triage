package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageApprovalPersistence;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@Profile("db")
@ConditionalOnProperty(prefix = "aegis.approval", name = "enabled", havingValue = "true")
@EnableScheduling
class TriageApprovalConfiguration {

    @Bean
    TriageApprovalWorker triageApprovalWorker(TriageApprovalPersistence persistence, TriageApprovalSnapshot snapshots,
            TriageAiSettings settings, Clock clock) {

        return new TriageApprovalWorker(persistence, snapshots, settings, clock);
    }
}

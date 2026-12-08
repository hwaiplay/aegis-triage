package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageExecutionPersistence;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@Profile("db")
@ConditionalOnProperty(prefix = "aegis.execution", name = "enabled", havingValue = "true")
@EnableScheduling
class TriageExecutionConfiguration {

    @Bean(destroyMethod = "close")
    GitHubIssues githubIssues(TriageExecutionSettings settings, Clock clock) {

        return new GitHubIssues(settings, clock);
    }

    @Bean
    TriageExecutionWorker triageExecutionWorker(TriageExecutionPersistence persistence, TriageApprovalSnapshot snapshots,
            TriageExecutionSettings settings, TriageDecisionSettings decisions, TriageAiSettings ai, GitHubIssues github) {

        return new TriageExecutionWorker(persistence, snapshots, settings, decisions, ai, github);
    }
}

package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageNotificationPersistence;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@Profile("db")
@ConditionalOnProperty(prefix = "aegis.notification", name = "enabled", havingValue = "true")
@EnableScheduling
class TriageNotificationConfiguration {

    @Bean(destroyMethod = "close")
    SlackIncomingWebhook slackIncomingWebhook(TriageNotificationSettings settings) {

        return new SlackIncomingWebhook(settings, Clock.systemUTC());
    }

    @Bean
    TriageNotificationWorker triageNotificationWorker(TriageNotificationPersistence persistence,
            TriageNotificationRenderer renderer, SlackIncomingWebhook slack, TriageNotificationSettings settings) {

        return new TriageNotificationWorker(persistence, renderer, slack, settings, Clock.systemUTC());
    }
}

package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class TriageNotificationSettingsTests {

    private static final String WEBHOOK = "https://hooks.slack.com/services/T_SAMPLE/B_SAMPLE/synthetic-secret";

    @Test
    void disabledDefaultsRequireNoSecretAndEnabledBindsTheDedicatedWebhook() {

        TriageNotificationSettings defaults = bind(Map.of());
        assertThat(defaults.enabled()).isFalse();
        assertThat(defaults.webhookUri()).isNull();
        assertThat(defaults.connectTimeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(defaults.requestTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(defaults.claimLease()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.pollDelay()).isEqualTo(Duration.ofSeconds(1));
        TriageNotificationSettings enabled = bind(Map.of("enabled", "true", "webhook-url", WEBHOOK));
        assertThat(enabled.enabled()).isTrue();
        assertThat(enabled.webhookUri().toString()).isEqualTo(WEBHOOK);
        assertThat(enabled.toString()).doesNotContain(WEBHOOK, "synthetic-secret");
    }

    @Test
    void invalidWebhookBindingNeverIncludesTheRejectedSecretEvenInTheCauseChain() {

        for (String url : List.of("", "synthetic-secret", WEBHOOK + "?secret=synthetic-secret",
                WEBHOOK + "#synthetic-secret", WEBHOOK.replace("https:", "http:"),
                WEBHOOK.replace("hooks.slack.com", "hooks.slack.com.example.invalid"),
                WEBHOOK.replace("hooks.slack.com", "synthetic-secret@hooks.slack.com"),
                WEBHOOK.replace("hooks.slack.com", "hooks.slack.com:443"),
                WEBHOOK + "/extra", WEBHOOK.replace("synthetic-secret", "%73ynthetic-secret"),
                WEBHOOK.replace("/B_SAMPLE", "/.."), WEBHOOK + "\n")) {
            Throwable failure = catchThrowable(() -> bind(Map.of("enabled", "true", "webhook-url", url)));
            assertThat(failure).isNotNull();
            StringWriter rendered = new StringWriter();
            failure.printStackTrace(new PrintWriter(rendered));
            assertThat(rendered.toString()).doesNotContain("synthetic-secret", "hooks.slack.com");
        }
        assertThatThrownBy(() -> bind(Map.of("enabled", "true"))).hasRootCauseMessage(
                "Missing or invalid notification webhook configuration");
        assertThatThrownBy(() -> bind(Map.of("webhook-url", "synthetic-secret")))
                .hasRootCauseMessage("Missing or invalid notification webhook configuration");
    }

    @Test
    void validatesTimingPrecisionRangesAndSettlementMarginThroughActualBinder() {

        for (Map<String, String> values : List.of(Map.of("connect-timeout", "0s"),
                Map.of("connect-timeout", "11s"), Map.of("request-timeout", "31s"),
                Map.of("request-timeout", "2s"), Map.of("claim-lease", "19s"),
                Map.of("claim-lease", "121s"), Map.of("poll-delay", "0s"),
                Map.of("poll-delay", "61s"), Map.of("poll-delay", "1000000001ns"),
                Map.of("request-timeout", "-1s"), Map.of("connect-timeout", "bad-unit"))) {
            assertThatThrownBy(() -> bind(values)).isInstanceOf(RuntimeException.class);
        }
        TriageNotificationSettings minimum = bind(Map.of("connect-timeout", "100ms",
                "request-timeout", "100ms", "claim-lease", "10100ms"));
        assertThat(minimum.claimLease()).isEqualTo(Duration.ofMillis(10100));
    }

    private TriageNotificationSettings bind(Map<String, String> values) {

        Map<String, String> properties = new HashMap<>();
        properties.put("aegis.notification.enabled", "false");
        values.forEach((key, value) -> properties.put("aegis.notification." + key, value));
        return new Binder(new MapConfigurationPropertySource(properties))
                .bind("aegis.notification", Bindable.of(TriageNotificationSettings.class)).get();
    }
}

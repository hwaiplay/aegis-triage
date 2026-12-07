package io.aegistriage.triage.web;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("aegis.notification")
public final class TriageNotificationSettings {

    private final boolean enabled;
    private final URI webhookUri;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    private final Duration claimLease;
    private final Duration pollDelay;

    public TriageNotificationSettings(
            @DefaultValue("false") boolean enabled,
            String webhookUrl,
            @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("10s") Duration requestTimeout,
            @DefaultValue("30s") Duration claimLease,
            @DefaultValue("1s") Duration pollDelay) {

        if (!duration(connectTimeout, Duration.ofMillis(100), Duration.ofSeconds(10))
                || !duration(requestTimeout, Duration.ofMillis(100), Duration.ofSeconds(30))
                || !duration(claimLease, Duration.ofSeconds(10), Duration.ofMinutes(2))
                || !duration(pollDelay, Duration.ofSeconds(1), Duration.ofMinutes(1))
                || connectTimeout.compareTo(requestTimeout) > 0
                || claimLease.compareTo(requestTimeout.plusSeconds(10)) < 0) {
            throw new IllegalStateException("Invalid notification timing configuration");
        }
        boolean missing = webhookUrl == null || webhookUrl.isEmpty();
        if ((enabled && missing) || (!missing && !webhookUrl.matches(
                "https://hooks\\.slack\\.com/services/[A-Za-z0-9_-]{1,128}/"
                    + "[A-Za-z0-9_-]{1,128}/[A-Za-z0-9_-]{1,256}"))) {
            throw new IllegalStateException("Missing or invalid notification webhook configuration");
        }
        this.enabled = enabled;
        this.webhookUri = missing ? null : URI.create(webhookUrl);
        this.connectTimeout = connectTimeout;
        this.requestTimeout = requestTimeout;
        this.claimLease = claimLease;
        this.pollDelay = pollDelay;
    }

    public boolean enabled() {

        return enabled;
    }

    public Duration connectTimeout() {

        return connectTimeout;
    }

    public Duration requestTimeout() {

        return requestTimeout;
    }

    public Duration claimLease() {

        return claimLease;
    }

    public Duration pollDelay() {

        return pollDelay;
    }

    URI webhookUri() {

        return webhookUri;
    }

    String webhookUrl() {

        return webhookUri == null ? "" : webhookUri.toString();
    }

    private static boolean duration(Duration value, Duration minimum, Duration maximum) {

        return value != null && value.compareTo(minimum) >= 0 && value.compareTo(maximum) <= 0
                && value.getNano() % 1000000 == 0;
    }
}

package io.aegistriage.triage.web;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("aegis.approval")
record TriageApprovalSettings(@DefaultValue("false") boolean enabled, @DefaultValue("5s") Duration pollDelay) {

    TriageApprovalSettings {

        if (pollDelay == null || pollDelay.compareTo(Duration.ofSeconds(1)) < 0
                || pollDelay.compareTo(Duration.ofMinutes(1)) > 0 || pollDelay.getNano() % 1000000 != 0) {
            throw new IllegalStateException("Invalid approval scan interval");
        }
    }
}

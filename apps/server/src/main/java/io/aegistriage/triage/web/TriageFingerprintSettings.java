package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageFingerprint;
import jakarta.validation.constraints.NotEmpty;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("aegis.triage.fingerprint")
record TriageFingerprintSettings(
        @DefaultValue({"org.our.sadari", "io.aegistriage"}) @NotEmpty List<String> applicationPackages,
        @DefaultValue("600s") Duration cooldown) {

    TriageFingerprintSettings {

        if (applicationPackages == null || applicationPackages.isEmpty() || applicationPackages.size() > 16
                || applicationPackages.stream().anyMatch(value ->
                    value == null || value.length() > 128
                        || !value.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
                || !TriageFingerprint.COOLDOWN.equals(cooldown)) {
            throw new IllegalStateException("Invalid fingerprint package or fixed cooldown configuration");
        }
        applicationPackages = List.copyOf(applicationPackages);
    }
}

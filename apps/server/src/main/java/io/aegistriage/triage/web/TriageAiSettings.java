package io.aegistriage.triage.web;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("aegis.ai")
public final class TriageAiSettings {

    private final boolean enabled;
    private final boolean fallbackOnly;
    private final String apiKey;
    private final Snapshot snapshot;

    public TriageAiSettings(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("false") boolean fallbackOnly,
            @DefaultValue("openai") String provider,
            String apiKey,
            @DefaultValue("gpt-6-luna") String model,
            BigDecimal inputUsdPerMillion,
            BigDecimal outputUsdPerMillion,
            @DefaultValue("10") BigDecimal monthlyBudgetUsd,
            @DefaultValue("1") BigDecimal dailyBudgetUsd,
            @DefaultValue("100") int dailyCallLimit,
            Set<String> targets,
            @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("15s") Duration requestTimeout,
            @DefaultValue("60s") Duration jobTimeout,
            @DefaultValue("90s") Duration claimLease,
            @DefaultValue("5s") Duration pollDelay) {

        if (enabled && fallbackOnly) {
            throw new IllegalStateException("AI and fallback-only modes cannot be enabled together");
        }
        boolean luna = "gpt-6-luna".equals(model);
        BigDecimal inputPrice = inputUsdPerMillion == null && luna
                ? new BigDecimal("0.10") : inputUsdPerMillion;
        BigDecimal outputPrice = outputUsdPerMillion == null && luna
                ? new BigDecimal("0.50") : outputUsdPerMillion;
        this.snapshot = new Snapshot(provider, model, inputPrice, outputPrice, monthlyBudgetUsd,
                dailyBudgetUsd, dailyCallLimit, targets == null ? Set.of() : targets,
                connectTimeout, requestTimeout, jobTimeout, claimLease, pollDelay);
        boolean missingKey = apiKey == null || apiKey.isEmpty();
        if ((enabled && (missingKey || snapshot.targets().isEmpty()))
                || ((enabled || fallbackOnly) && !missingKey
                    && (!apiKey.matches("[\\x21-\\x7e]{1,512}")
                        || !new SensitiveDataMasker().mask(model, apiKey).equals(model)
                        || snapshot.targets().stream().anyMatch(target ->
                            !new SensitiveDataMasker().mask(target, apiKey).equals(target))))) {
            throw new IllegalStateException("Missing or invalid enabled AI configuration");
        }
        this.enabled = enabled;
        this.fallbackOnly = fallbackOnly;
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    public boolean enabled() {

        return enabled;
    }

    public boolean fallbackOnly() {

        return fallbackOnly;
    }

    String apiKey() {

        return apiKey;
    }

    public Snapshot snapshot() {

        return snapshot;
    }

    public record Snapshot(String provider, String model, BigDecimal inputUsdPerMillion,
            BigDecimal outputUsdPerMillion, BigDecimal monthlyBudgetUsd, BigDecimal dailyBudgetUsd,
            int dailyCallLimit, Set<String> targets, Duration connectTimeout, Duration requestTimeout,
            Duration jobTimeout, Duration claimLease, Duration pollDelay) {

        public Snapshot {

            if (!"openai".equals(provider) || model == null
                    || !model.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
                    || !new SensitiveDataMasker().mask(model, "").equals(model)
                    || !price(inputUsdPerMillion) || !price(outputUsdPerMillion)
                    || monthlyBudgetUsd == null || monthlyBudgetUsd.signum() <= 0
                    || monthlyBudgetUsd.compareTo(BigDecimal.valueOf(10000)) > 0 || monthlyBudgetUsd.scale() > 8
                    || dailyBudgetUsd == null || dailyBudgetUsd.signum() <= 0
                    || dailyBudgetUsd.compareTo(monthlyBudgetUsd) > 0 || dailyBudgetUsd.scale() > 8
                    || dailyCallLimit < 1 || dailyCallLimit > 10000
                    || targets == null || targets.size() > 100
                    || targets.stream().anyMatch(value -> value == null
                        || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                        || !new SensitiveDataMasker().mask(value, "").equals(value))
                    || !duration(connectTimeout, Duration.ofSeconds(30))
                    || !duration(requestTimeout, Duration.ofMinutes(2))
                    || !duration(jobTimeout, Duration.ofMinutes(10))
                    || !duration(claimLease, Duration.ofHours(1))
                    || !duration(pollDelay, Duration.ofMinutes(1))
                    || connectTimeout.compareTo(requestTimeout) > 0
                    || requestTimeout.compareTo(jobTimeout) > 0
                    || claimLease.compareTo(jobTimeout) <= 0) {
                throw new IllegalStateException("Invalid AI limits, model or logical target configuration");
            }
            if ("gpt-6-luna".equals(model) && (inputUsdPerMillion.compareTo(new BigDecimal("0.10")) < 0
                    || outputUsdPerMillion.compareTo(new BigDecimal("0.50")) < 0)) {
                throw new IllegalStateException("AI prices must not underestimate the configured model");
            }
            targets = Set.copyOf(targets);
        }

        public BigDecimal maxCost() {

            return inputUsdPerMillion.multiply(BigDecimal.valueOf(4096))
                    .add(outputUsdPerMillion.multiply(BigDecimal.valueOf(1024)))
                    .divide(BigDecimal.valueOf(1000000), 8, RoundingMode.CEILING);
        }

        private static boolean price(BigDecimal value) {

            return value != null && value.signum() > 0 && value.compareTo(BigDecimal.valueOf(1000)) <= 0
                    && value.scale() <= 8;
        }

        private static boolean duration(Duration value, Duration maximum) {

            return value != null && value.compareTo(Duration.ofMillis(1)) >= 0
                    && value.getNano() % 1000000 == 0 && value.compareTo(maximum) <= 0;
        }
    }
}

package io.aegistriage.triage.web;

import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 한 제공자·한 목적지만 허용하는 별도 실행 권한. 비밀은 문자열 표현에서 제외. */
@ConfigurationProperties("aegis.execution")
final class TriageExecutionSettings {

    private final boolean enabled;
    private final String targetRef;
    private final String repository;
    private final long repositoryId;
    private final String token;
    private final Set<String> sources;
    private final int dailyLimit;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    private final Duration claimLease;

    TriageExecutionSettings(@DefaultValue("false") boolean enabled, @DefaultValue("") String targetRef,
            @DefaultValue("") String repository, @DefaultValue("0") long repositoryId,
            @DefaultValue("") String token, @DefaultValue Set<String> sources,
            @DefaultValue("10") int dailyLimit, @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("10s") Duration requestTimeout, @DefaultValue("30s") Duration claimLease) {

        this.enabled = enabled;
        this.targetRef = targetRef == null ? "" : targetRef;
        this.repository = repository == null ? "" : repository;
        this.repositoryId = repositoryId;
        this.token = token == null ? "" : token;
        this.sources = sources == null ? Set.of() : Set.copyOf(sources);
        this.dailyLimit = dailyLimit;
        this.connectTimeout = connectTimeout;
        this.requestTimeout = requestTimeout;
        this.claimLease = claimLease;
        if (configured() && (!this.targetRef.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                || !this.repository.matches("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9][A-Za-z0-9._-]{0,99}")
                || this.repository.contains("..") || repositoryId < 1)
                || !this.token.isEmpty() && (!this.token.matches("[!-~]{1,512}")
                    || this.targetRef.contains(this.token) || this.repository.contains(this.token))
                || this.sources.size() > 100 || this.sources.stream().anyMatch(value ->
                    !value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,31}"))
                || enabled && (!configured() || this.token.isEmpty() || this.sources.isEmpty())
                || dailyLimit < 1 || dailyLimit > 100
                || !duration(connectTimeout, 1, 10) || !duration(requestTimeout, 1, 20)
                || !duration(claimLease, 10, 120)
                || claimLease.compareTo(requestTimeout.multipliedBy(2).plusSeconds(5)) < 0) {
            throw new IllegalStateException("Invalid execution configuration");
        }
    }

    boolean configured() {

        return !targetRef.isEmpty() || !repository.isEmpty() || repositoryId != 0;
    }

    Binding binding() {

        return configured() ? new Binding("github", repository + "#" + repositoryId,
                TriageApiSettings.sha256("github\n" + repository + "#" + repositoryId)) : null;
    }

    boolean enabled() {

        return enabled;
    }

    String targetRef() {

        return targetRef;
    }

    String repository() {

        return repository;
    }

    long repositoryId() {

        return repositoryId;
    }

    String token() {

        return token;
    }

    Set<String> sources() {

        return sources;
    }

    int dailyLimit() {

        return dailyLimit;
    }

    Duration connectTimeout() {

        return connectTimeout;
    }

    Duration requestTimeout() {

        return requestTimeout;
    }

    Duration claimLease() {

        return claimLease;
    }

    private boolean duration(Duration value, int minimum, int maximum) {

        return value != null && value.compareTo(Duration.ofSeconds(minimum)) >= 0
                && value.compareTo(Duration.ofSeconds(maximum)) <= 0 && value.getNano() % 1000000 == 0;
    }

    record Binding(String provider, String destinationId, String registryRevision) {
    }
}

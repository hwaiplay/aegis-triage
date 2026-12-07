package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageDecisionPersistence.Authority;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("aegis.decision")
public record TriageDecisionSettings(@DefaultValue("false") boolean enabled,
        @DefaultValue("operator") String operatorId, Set<String> sources) {

    public TriageDecisionSettings {

        sources = sources == null ? Set.of() : Set.copyOf(sources);
        if (operatorId == null || !operatorId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")
                || sources.size() > 100 || sources.stream().anyMatch(value ->
                    !value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,31}"))
                || enabled && sources.isEmpty()) {
            throw new IllegalStateException("Invalid decision authorization configuration");
        }
    }

    Authority authority() {

        return new Authority(operatorId, enabled, sources);
    }
}

package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.aegistriage.triage.TriageDecisionPersistence;
import io.aegistriage.triage.TriageEvent;
import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

class TriageDecisionTests {

    private static final String TOKEN = "synthetic_operator_token_for_decision_tests";
    private final TriageApiSettings api = new TriageApiSettings(TriageApiSettings.sha256(TOKEN), "k1",
            Map.of("k1", "c".repeat(64), "k2", "d".repeat(64)), Set.of());
    private final TriageDecisionSettings settings = new TriageDecisionSettings(true, "operator-1", Set.of("SADARI"));
    private final TriageDecisionPayload payloads = new TriageDecisionPayload(api, settings);
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void authorityDefaultsOffAndRejectsWildcardsOrMissingExplicitSources() {

        var bound = new Binder(new MapConfigurationPropertySource(Map.of("aegis.decision.enabled", "false")))
                .bind("aegis.decision", Bindable.of(TriageDecisionSettings.class)).get();
        assertThat(bound.enabled()).isFalse();
        assertThat(bound.sources()).isEmpty();
        assertThat(new TriageDecisionSettings(true, "operator", Set.of("sadari.api")).sources())
                .containsExactly("sadari.api");
        assertThatThrownBy(() -> new TriageDecisionSettings(true, "operator", Set.of()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TriageDecisionSettings(true, "operator", Set.of("*")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void authenticatedReadTokenAloneCannotReachDecisionBodyOrDatabase() throws Exception {

        var filter = new TriageAccessFilter(mock(TriageSourceRepository.class), api,
                new TriageDecisionSettings(false, "operator", Set.of()));
        var request = new MockHttpServletRequest("POST", "/api/v1/triage/events/1/approvals");
        request.setServletPath("/api/v1/triage/events/1/approvals");
        request.addHeader("Authorization", "Bearer " + TOKEN);
        request.setContent("malformed secret payload".getBytes(StandardCharsets.UTF_8));
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).doesNotContain(TOKEN, "malformed secret");
    }

    @Test
    void canonicalHmacKeepsRawReasonAndSeparatesActorEventDecisionAndKeyVersions() {

        String first = body("password=first-secret");
        var command = parse(first, "request-1", 1, true);
        var changed = parse(body("password=other-secret"), "request-1", 1, true);
        assertThat(command.reason()).isEqualTo(changed.reason()).doesNotContain("first-secret");
        assertThat(command.hashes()).isNotEqualTo(changed.hashes());
        assertThat(command.keyHash()).isEqualTo(TriageApiSettings.sha256("request-1"));
        assertThat(command.hashes()).containsKeys("decision1_k1", "decision1_k2");
        assertThat(command.hashes()).isNotEqualTo(parse(first, "request-1", 2, true).hashes());
        assertThat(command.hashes()).isNotEqualTo(parse(first, "request-1", 1, false).hashes());
        String reordered = "{ \"reason\":\"password=first-secret\",\"actionId\":3,"
                + "\"analysisVersion\":1,\"expectedVersion\":2 }";
        assertThat(parse(reordered, "request-1", 1, true).hashes()).isEqualTo(command.hashes());
        var anotherActor = new TriageDecisionPayload(api,
                new TriageDecisionSettings(true, "operator-2", Set.of("SADARI")));
        assertThat(anotherActor.parse(first.getBytes(StandardCharsets.UTF_8), "request-1", 1, true, TOKEN).hashes())
                .isNotEqualTo(command.hashes());
        var rotated = new TriageDecisionPayload(new TriageApiSettings(TriageApiSettings.sha256(TOKEN), "k2",
                api.payloadKeys(), Set.of()), settings);
        var next = rotated.parse(first.getBytes(StandardCharsets.UTF_8), "request-1", 1, true, TOKEN);
        assertThat(next.hashVersion()).isEqualTo("decision1_k2");
        assertThat(next.hashes().get(command.hashVersion())).isEqualTo(command.hashes().get(command.hashVersion()));
    }

    @Test
    void masksTheActualOperatorTokenAuthorizationWebhookAndPiiBeforeReturningPreparedData() {

        var result = parse(body(TOKEN + " Bearer another-secret user@example.com "
                + "https://hooks.slack.com/services/TTEST/BTEST/synthetic_secret"), "request-1", 1, true);
        assertThat(result.reason()).doesNotContain(TOKEN, "another-secret", "user@example.com", "hooks.slack.com");
        assertThat(result.toString()).doesNotContain(TOKEN, "another-secret", "user@example.com", "hooks.slack.com");
    }

    @Test
    void unicodeReasonBoundariesAreStrictBeforeAndAfterMaskingWithoutTruncation() {

        assertThat(parse(body("한😀".repeat(512)), "request-1", 1, true).reason())
                .isEqualTo("한😀".repeat(512));
        invalid(body("한😀".repeat(512) + "x"));
        invalid(body("가".repeat(1013) + " password=a"));
        invalid("{\"expectedVersion\":2,\"analysisVersion\":1,\"actionId\":3,\"reason\":\"\\ud800\"}");
    }

    @Test
    void rejectsMalformedExtraDuplicateNestedTrailingAndOutOfRangeFields() {

        for (String value : new String[] {"[]", "{}", body("normal") + "{}",
                body("normal").replace("\"actionId\":3", "\"actionId\":3,\"actionId\":3"),
                body("normal").replace("\"actionId\":3", "\"actionId\":3,\"actorId\":\"forged\""),
                body("normal").replace("\"actionId\":3", "\"actionId\":3.0"),
                body("normal").replace("\"actionId\":3", "\"actionId\":9223372036854775808"),
                body("normal").replace("\"expectedVersion\":2", "\"expectedVersion\":-1"),
                body("normal").replace("\"normal\"", "null"), body(" "), body("normal").replace("\"normal\"", "{}")}) {
            invalid(value);
        }
        assertThatThrownBy(() -> payloads.parse(new byte[] {(byte) 0xc3, 0x28}, "key", 1, true, TOKEN))
                .isInstanceOf(ApiFailure.class);
        assertThatThrownBy(() -> payloads.parse(new byte[8193], "key", 1, true, TOKEN))
                .isInstanceOfSatisfying(ApiFailure.class,
                    failure -> assertThat(failure.reason).isEqualTo(ApiFailure.Reason.TOO_LARGE));
        for (String key : new String[] {"", " ", "x".repeat(129), "key/other", "키"}) {
            assertThatThrownBy(() -> parse(body("normal"), key, 1, true)).isInstanceOf(ApiFailure.class);
        }
    }

    @Test
    void matchingSourceCodeFromAnotherProjectNeverGrantsDecisionPermission() {

        var entityManager = mock(EntityManager.class);
        var event = mock(TriageEvent.class);
        var source = mock(TriageSource.class);
        when(entityManager.find(TriageEvent.class, 1L)).thenReturn(event);
        when(event.getSource()).thenReturn(source);
        when(source.getSourceCode()).thenReturn("SADARI");
        when(source.getEnvironmentCode()).thenReturn("prod");
        when(source.getProjectCode()).thenReturn("OTHER");
        var store = new TriageDecisionPersistence(entityManager, mock(PlatformTransactionManager.class),
                Clock.systemUTC());
        assertThatThrownBy(() -> store.authorize(1, settings.authority()))
                .isInstanceOfSatisfying(TriageDecisionPersistence.Failure.class,
                    failure -> assertThat(failure.kind()).isEqualTo(TriageDecisionPersistence.Kind.FORBIDDEN));
    }

    private io.aegistriage.triage.TriageDecisionPersistence.Command parse(
            String body, String key, long event, boolean approve) {

        return payloads.parse(body.getBytes(StandardCharsets.UTF_8), key, event, approve, TOKEN);
    }

    private String body(String reason) {

        return "{\"expectedVersion\":2,\"analysisVersion\":1,\"actionId\":3,\"reason\":"
                + json.writeValueAsString(reason) + "}";
    }

    private void invalid(String body) {

        assertThatThrownBy(() -> parse(body, "request-1", 1, true)).isInstanceOf(ApiFailure.class);
    }
}

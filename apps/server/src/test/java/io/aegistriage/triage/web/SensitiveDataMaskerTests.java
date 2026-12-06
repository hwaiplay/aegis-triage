package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class SensitiveDataMaskerTests {

    private final SensitiveDataMasker masker = new SensitiveDataMasker();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void masksNestedKeysArraysAndAllNamingVariants() {

        var input = mapper.readTree("""
                {"items":[{"API_KEY":"key-value","accessToken":"token-value",
                "refresh-token":["nested-value"],"Password":{"value":"password-value"},
                "contact":{"Email":"person@example.com","phone_number":"010-1234-5678"},
                "safe":"plain text"}]}
                """);
        String safe = mapper.writeValueAsString(masker.maskTree(input, ""));
        assertThat(safe).contains("plain text", "***")
                .doesNotContain("key-value", "token-value", "nested-value", "password-value",
                        "person@example.com", "010-1234-5678");
    }

    @Test
    void masksQueriesAuthenticationAssignmentsAndPiiInDiagnosticText() {

        String key = "a".repeat(64);
        String text = """
                dependency failed ?token=query-secret&api%5Fkey=encoded-secret&safe=hello
                Bearer bearer-secret Basic YmFzaWMtc2VjcmV0
                password="quoted secret with spaces"; apiKey=inline-secret; harmless=ok
                java.lang.Exception: access_token: secret with spaces
                JWT eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature
                person@example.com 010-1234-5678 02-1234-5678 +1-202-555-0199 900101-1234567
                https://user:pass@example.invalid/path
                https://mail@example.invalid:private-password@127.0.0.1/path
                """ + key;
        String safe = masker.mask(text, key);
        assertThat(safe).contains("***", "safe=hello", "harmless=ok")
                .doesNotContain("query-secret", "encoded-secret", "bearer-secret", "YmFzaWMtc2VjcmV0",
                        "quoted secret", "inline-secret", "secret with spaces", "eyJhbGci",
                        "person@example.com", "010-1234-5678", "02-1234-5678", "+1-202-555-0199", "900101-1234567",
                        "user:pass", "private-password", key);
    }

    @Test
    void masksWholeCredentialContainersAndUnterminatedQuotedValues() {

        assertThat(masker.mask("credentials={\"user\":\"private-user\",\"pass\":\"private-pass\"}", ""))
                .doesNotContain("private-user", "private-pass");
        assertThat(masker.mask("password=\"unterminated private value", ""))
                .doesNotContain("unterminated", "private value");
        assertThat(masker.mask("Authorization: Basic private-basic\\r\\n", ""))
                .doesNotContain("private-basic");
    }

    @Test
    void boundsRuntimeForTheLargestAllowedDiagnostic() {

        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            String masked = masker.mask("x".repeat(WebhookPayload.MAX_BODY_BYTES), "");
            assertThat(masked).hasSize(WebhookPayload.MAX_BODY_BYTES);
        });
    }
}

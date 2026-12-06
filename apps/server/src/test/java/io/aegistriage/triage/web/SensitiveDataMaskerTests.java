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
    void masksMultilineStructuredCredentialAssignmentsThroughTheDiagnosticEnd() {

        for (String value : new String[] {
                "credentials={\n\"value\":\"private-container-value\",\n\"nested\":{\"data\":\"private-nested\"}}",
                "PASSWORD=[\r\n\"private-container-value\",[\"private-nested\"]]",
                "apiKey={\n\"value\":\"private-container-value\"\n"}) {
            assertThat(masker.mask("before; " + value, "")).isEqualTo(
                    "before; " + value.substring(0, value.indexOf('=') + 1) + "***");
        }
        assertThat(masker.mask("count=42; password=\"private\\\"quoted\"; normal=ok", ""))
                .isEqualTo("count=42; password=***; normal=ok");
    }

    @Test
    void masksNumericPiiIncludingScientificNotationWithoutChangingOrdinaryNumbers() {

        var precise = JsonMapper.builder()
                .enable(tools.jackson.databind.cfg.JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
        var input = precise.readTree("""
                {"items":[9001011234567,821012345678,9.001011234567e12,9001011234567e0,
                          -9001011234567,9001011234567.5,-8.21012345678e11],
                 "count":42,"ratio":0.125,"confidence":0.62,"indexes":[0,1,2],"negative":-1,
                 "fraction":0.9001011234567,"ordinaryExponent":4.2e1,
                 "huge":1e100000000,"hugeWithZeros":100e2147483647,"tiny":1e-100000000}
                """);
        var safe = masker.maskTree(input, "");
        assertThat(safe.get("items")).allSatisfy(item -> {
            assertThat(item.isTextual()).isTrue();
            assertThat(item.stringValue()).isEqualTo("***");
        });
        for (String field : new String[] {"count", "ratio", "confidence", "indexes", "negative",
                "fraction", "ordinaryExponent", "huge", "hugeWithZeros", "tiny"}) {
            assertThat(safe.get(field)).as(field).isEqualTo(input.get(field));
        }
    }

    @Test
    void boundsRuntimeForTheLargestAllowedDiagnostic() {

        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            String masked = masker.mask("x".repeat(WebhookPayload.MAX_BODY_BYTES), "");
            assertThat(masked).hasSize(WebhookPayload.MAX_BODY_BYTES);
        });
    }
}

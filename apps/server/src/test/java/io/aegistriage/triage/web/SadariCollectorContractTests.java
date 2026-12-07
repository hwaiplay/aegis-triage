package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.aegistriage.triage.TriageEventType;
import jakarta.validation.Validation;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class SadariCollectorContractTests {

    private static final String KEY = "a".repeat(64);
    private static final String ID = "123e4567-e89b-42d3-a456-426614174000";
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void acceptsTheFixturesComparedWithSadarisActualSerializedOutputWithoutDatabase() throws IOException {

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            FingerprintV1 fingerprints = new FingerprintV1(new TriageFingerprintSettings(
                    List.of("org.our.sadari"), java.time.Duration.ofSeconds(600)));
            WebhookPayload parser = new WebhookPayload(new TriageApiSettings("b".repeat(64), "k1",
                    Map.of("k1", "c".repeat(64)), Set.of("/api/items/{id}")),
                    new TriageInputLimits(), factory.getValidator(), fingerprints);
            var credentials = new TriageAccessFilter.Credentials(1, TriageApiSettings.sha256(KEY), KEY,
                    "SADARI", "sadari-api", "prod");
            var exception = parser.parse(fixture("unhandled-exception"), ID, credentials);
            assertThat(exception.sourceEventId()).isEqualTo(ID);
            assertThat(exception.eventType()).isEqualTo(TriageEventType.UNHANDLED_EXCEPTION);
            assertThat(exception.httpStatus()).isEqualTo("500");
            assertThat(exception.fingerprint()).matches("[a-f0-9]{64}");
            var stored = mapper.readTree(exception.sanitizedJson());
            assertThat(stored.at("/exception/type").stringValue()).isEqualTo("java.lang.IllegalStateException");
            assertThat(stored.at("/exception/message").isMissingNode()).isTrue();
            assertThat(stored.at("/_triageEvidence/causes/1/type").stringValue())
                    .isEqualTo("java.lang.IllegalArgumentException");
            assertThat(stored.at("/_triageEvidence/frames/0/method").stringValue())
                    .isEqualTo("org.our.sadari.SafeService.getItem");
            assertThat(parser.safeStored(exception.sanitizedJson()).has(TriageEvidence.FIELD)).isFalse();
            var http = parser.parse(fixture("http-5xx"), ID, credentials);
            assertThat(http.sourceEventId()).isEqualTo(ID);
            assertThat(http.eventType()).isEqualTo(TriageEventType.HTTP_5XX);
            assertThat(http.httpStatus()).isEqualTo("503");
            assertThat(mapper.readTree(http.sanitizedJson()).has("exception")).isFalse();
            ObjectNode moved = (ObjectNode) mapper.readTree(fixture("unhandled-exception"));
            moved.put("sourceEventId", "223e4567-e89b-42d3-a456-426614174000");
            moved.put("occurredAt", "2026-12-07T01:00:00Z");
            ((ObjectNode) moved.get("requestContext")).put("requestId", "223e4567-e89b-42d3-a456-426614174000");
            ((tools.jackson.databind.node.ArrayNode) moved.at("/exception/stackTrace"))
                    .set(3, mapper.getNodeFactory().stringNode("at org.our.sadari.SafeService.getItem(SafeService.java:999)"));
            assertThat(parser.parse(mapper.writeValueAsBytes(moved), null, credentials).fingerprint())
                    .isEqualTo(exception.fingerprint());
            // 처리된 503도 실제 예외 근거가 있으면 등록되지 않은 위치를 전송할 필요가 없음
            moved.put("eventType", "HTTP_5XX").put("httpStatus", 503);
            ((ObjectNode) moved.get("requestContext")).remove(List.of("method", "route"));
            var handled = parser.parse(mapper.writeValueAsBytes(moved), null, credentials);
            assertThat(handled.eventType()).isEqualTo(TriageEventType.HTTP_5XX);
            assertThat(mapper.readTree(handled.sanitizedJson()).at("/_triageEvidence/frames/0/method").stringValue())
                    .isEqualTo("org.our.sadari.SafeService.getItem");
        }
    }

    private byte[] fixture(String name) throws IOException {

        try (var stream = new ClassPathResource("contracts/sadari/" + name + ".json").getInputStream()) {
            return stream.readAllBytes();
        }
    }
}

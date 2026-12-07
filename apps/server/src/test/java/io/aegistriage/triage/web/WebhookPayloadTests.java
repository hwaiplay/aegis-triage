package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.aegistriage.triage.EventIdOrigin;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class WebhookPayloadTests {

    private static final String KEY = "a".repeat(64);
    private static final FingerprintV1 FINGERPRINTS = new FingerprintV1(
            new TriageFingerprintSettings(java.util.List.of("org.our.sadari", "io.aegistriage"),
                    java.time.Duration.ofSeconds(600)));
    private static final jakarta.validation.Validator VALIDATOR =
            jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator();
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final WebhookPayload parser = parser("k1", Map.of("k1", "c".repeat(64)));
    private final TriageAccessFilter.Credentials credentials =
            new TriageAccessFilter.Credentials(1, TriageApiSettings.sha256(KEY), KEY,
                    "SADARI_TEST", "sadari-api", "prod");

    @Test
    void canonicalReplayIgnoresObjectOrderTransportIdAndUtcOffsetButDetectsMaskedSecretChanges() {

        ObjectNode input = input();
        ((ObjectNode) input.get("exception")).put("message", "password=secret-one");
        var first = parse(input);
        input.put("sourceEventId", "another-transport-id");
        input.put("occurredAt", "2026-12-06T09:00:00+09:00");
        assertThat(parse(input).digests()).isEqualTo(first.digests());
        ObjectNode reordered = mapper.createObjectNode();
        input.properties().stream().sorted(Map.Entry
                        .<String, tools.jackson.databind.JsonNode>comparingByKey().reversed())
                .forEach(entry -> reordered.set(entry.getKey(), entry.getValue()));
        assertThat(parse(reordered).digests()).isEqualTo(first.digests());
        ((ObjectNode) input.get("exception")).put("message", "password=secret-two");
        assertThat(parse(input).sanitizedJson()).isEqualTo(first.sanitizedJson());
        assertThat(parse(input).digests()).isNotEqualTo(first.digests());
        assertThat(parse(input).fingerprint()).isEqualTo(first.fingerprint());
    }

    @Test
    void retainsOldHmacVersionsWhenTheActiveKeyRotates() {

        byte[] bytes = mapper.writeValueAsBytes(input());
        var old = parser.parse(bytes, null, credentials);
        var rotated = parser("k2", Map.of("k1", "c".repeat(64), "k2", "d".repeat(64)))
                .parse(bytes, null, credentials);
        assertThat(rotated.hashVersion()).isEqualTo("json1_k2");
        assertThat(rotated.digests().get("json1_k1")).isEqualTo(old.digests().get("json1_k1"));
        assertThat(rotated.digests().get("json1_k2")).isNotEqualTo(old.digests().get("json1_k1"));
    }

    @Test
    void masksThenTruncatesByCodePointAndFitsTheUtf8StorageBudget() {

        ObjectNode input = input();
        ObjectNode exception = (ObjectNode) input.get("exception");
        exception.put("message", "password=private-value; " + "한😀".repeat(3000));
        ArrayNode stack = mapper.createArrayNode();
        for (int index = 0; index < 55; index++) {
            stack.add("가😀".repeat(300));
        }
        exception.set("stackTrace", stack);
        ArrayNode logs = mapper.createArrayNode();
        for (int index = 0; index < 25; index++) {
            logs.add(mapper.createObjectNode().put("timestamp", "2026-12-05T23:59:59Z")
                    .put("level", "WARN").put("message", "나😀".repeat(600)));
        }
        input.set("precedingLogs", logs);
        var result = parse(input);
        assertThat(result.truncated()).isTrue();
        assertThat(result.sanitizedJson().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(65536);
        var safe = mapper.readTree(result.sanitizedJson());
        String message = safe.at("/exception/message").stringValue();
        assertThat(message.codePointCount(0, message.length())).isLessThanOrEqualTo(4096);
        assertThat(safe.at("/exception/stackTrace").size()).isBetween(1, 50);
        safe.at("/exception/stackTrace").forEach(line -> {
            String value = line.stringValue();
            assertThat(value.codePointCount(0, value.length())).isLessThanOrEqualTo(512);
            assertThat(Character.isLowSurrogate(value.charAt(0))).isFalse();
            assertThat(Character.isHighSurrogate(value.charAt(value.length() - 1))).isFalse();
        });
        assertThat(result.sanitizedJson()).doesNotContain("private-value", "\uFFFD");
    }

    @Test
    void boundsNestedMetadataAndMasksBeforeItsLengthReduction() {

        ObjectNode input = input();
        ObjectNode metadata = mapper.createObjectNode();
        metadata.set("nested", mapper.readTree("""
                [{"api-Key":{"secret":"private-value"},"safe":"email=private@example.com"}]
                """));
        metadata.put("longText", "😀".repeat(1100));
        input.set("metadata", metadata);
        var result = parse(input);
        assertThat(result.truncated()).isTrue();
        assertThat(result.sanitizedJson()).doesNotContain("private-value", "private@example.com");
        assertThat(mapper.readTree(result.sanitizedJson()).at("/metadata/longText").stringValue()
                .codePointCount(0, 2048)).isEqualTo(1024);
        ObjectNode tooMany = mapper.createObjectNode();
        for (int index = 0; index < 256; index++) {
            tooMany.put("key" + index, index);
        }
        input.set("metadata", tooMany);
        invalid(mapper.writeValueAsBytes(input));
        for (String number : new String[] {"1e9999", "1e-9999", "9223372036854775808",
                "0.100000000000000001"}) {
            String raw = mapper.writeValueAsString(input());
            raw = raw.substring(0, raw.length() - 1) + ",\"metadata\":{\"value\":" + number + "}}";
            byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
            assertThatThrownBy(() -> parser.parse(bytes, null, credentials)).as("Rejects numeric literal %s", number)
                    .isInstanceOf(ApiFailure.class).hasMessage("TRIAGE_INVALID_INPUT");
        }
    }

    @Test
    void rejectsMalformedUtf8SurrogatesDuplicateFieldsDeepJsonAndTrailingTokens() {

        invalid(new byte[] {(byte) 0xC3, (byte) 0x28});
        String json = mapper.writeValueAsString(input());
        invalid((json.substring(0, json.length() - 1) + ",\"source\":\"SADARI_TEST\"}")
                .getBytes(StandardCharsets.UTF_8));
        invalid((json + "{}").getBytes(StandardCharsets.UTF_8));
        ObjectNode input = input();
        input.set("metadata", mapper.readTree("{\"nested\":" + "[".repeat(10) + "0" + "]".repeat(10) + "}"));
        invalid(mapper.writeValueAsBytes(input));
        invalid(json.replace("safe message", "\\uD800").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void enforcesIdentifiersTypesScopeRouteAndAllOptionalFields() {

        ObjectNode input = input();
        input.put("sourceEventId", "x".repeat(129));
        invalid(mapper.writeValueAsBytes(input));
        for (String field : new String[] {"source", "service", "environment"}) {
            ObjectNode oversized = input();
            oversized.put(field, "x".repeat(65));
            invalid(mapper.writeValueAsBytes(oversized));
        }
        ObjectNode longClass = input();
        ((ObjectNode) longClass.get("exception")).put("type", "x".repeat(257));
        invalid(mapper.writeValueAsBytes(longClass));
        input = input();
        input.put("httpStatus", 404);
        assertThatThrownBy(() -> parseWithStatus(404)).isInstanceOf(ApiFailure.class)
                .hasMessage("TRIAGE_EVENT_OUT_OF_SCOPE");
        input = input();
        input.put("status", "APPROVED");
        invalid(mapper.writeValueAsBytes(input));
        input = input();
        input.put("source", "OTHER_SOURCE");
        ObjectNode mismatch = input;
        assertThatThrownBy(() -> parse(mismatch)).hasMessage("TRIAGE_UNAUTHORIZED");
        input = input();
        input.set("requestContext", mapper.readTree("{\"requestId\":123}"));
        invalid(mapper.writeValueAsBytes(input));
        input = input();
        input.set("requestContext", mapper.readTree("{\"route\":\"/actual?token=private\"}"));
        invalid(mapper.writeValueAsBytes(input));
        input = input();
        input.put("eventType", "HTTP_5XX");
        input.put("httpStatus", 500);
        input.remove("exception");
        invalid(mapper.writeValueAsBytes(input));
        input.set("requestContext", mapper.readTree("{\"method\":\"GET\",\"route\":\"/api/items/{id}\"}"));
        assertThat(parse(input).eventType().name()).isEqualTo("HTTP_5XX");
    }

    @Test
    void normalizesIdsInTheDocumentedOrderAndValidatesUnusedIds() {

        ObjectNode input = input();
        assertThat(parse(input).origin()).isEqualTo(EventIdOrigin.SOURCE);
        input.remove("sourceEventId");
        input.set("requestContext", mapper.readTree("{\"requestId\":\"request-one\"}"));
        assertThat(parse(input).origin()).isEqualTo(EventIdOrigin.REQUEST);
        input.remove("requestContext");
        assertThat(parser.parse(mapper.writeValueAsBytes(input), "idempotency-one", credentials).origin())
                .isEqualTo(EventIdOrigin.IDEMPOTENCY);
        assertThat(parse(input).origin()).isEqualTo(EventIdOrigin.SERVER);
        input.put("sourceEventId", "valid");
        byte[] bytes = mapper.writeValueAsBytes(input);
        assertThatThrownBy(() -> parser.parse(bytes, " ", credentials)).isInstanceOf(ApiFailure.class);
    }


    @Test
    void fingerprintsAndPreservesMaskedDiagnosticsBeforeMessageOrStackTruncation() {

        ObjectNode first = input();
        ((ObjectNode) first.get("exception")).put("message", "x".repeat(5000) + "first");
        ObjectNode second = first.deepCopy();
        ((ObjectNode) second.get("exception")).put("message", "x".repeat(5000) + "other");
        assertThat(parse(first).sanitizedJson()).isEqualTo(parse(second).sanitizedJson());
        assertThat(parse(first).fingerprint()).isNotEqualTo(parse(second).fingerprint());
        ((ObjectNode) first.get("exception")).put("message", "safe message");
        ArrayNode frames = mapper.createArrayNode();
        for (int index = 0; index < 50; index++) {
            frames.add("at org.springframework.Framework.run(Framework.java:" + index + ")");
        }
        frames.add("at org.our.sadari.One.run(One.java:1)");
        ((ObjectNode) first.get("exception")).set("stackTrace", frames);
        second = first.deepCopy();
        ((ArrayNode) second.at("/exception/stackTrace")).set(50,
                mapper.getNodeFactory().stringNode("at org.our.sadari.Other.run(Other.java:2)"));
        assertThat(parser.safeStored(parse(first).sanitizedJson()))
                .isEqualTo(parser.safeStored(parse(second).sanitizedJson()));
        assertThat(parse(first).fingerprint()).isNotEqualTo(parse(second).fingerprint());
        assertThat(mapper.readTree(parse(first).sanitizedJson()).at("/_triageEvidence/frames/0/method").stringValue())
                .isEqualTo("org.our.sadari.One.run");
        assertThat(mapper.readTree(parse(second).sanitizedJson()).at("/_triageEvidence/frames/0/method").stringValue())
                .isEqualTo("org.our.sadari.Other.run");
    }

    @Test
    void internalEvidenceNeverChangesThePublicPayloadOrDuplicatePayloadAndCannotBeSubmitted() {

        ObjectNode input = input();
        var prepared = parse(input);
        assertThat(prepared.digests().get("json1_k1"))
                .isEqualTo("75cb54f15479ef24752c5b7c1338adbb81bb2a0df54e0b76efc9a45b0b248d83");
        ObjectNode legacy = input.deepCopy();
        legacy.remove("sourceEventId");
        assertThat(parser.safeStored(prepared.sanitizedJson())).isEqualTo(legacy);
        assertThat(mapper.readTree(prepared.duplicateJson()).has(TriageEvidence.FIELD)).isFalse();
        input.set(TriageEvidence.FIELD, mapper.createObjectNode().put("version", "ctx1"));
        invalid(mapper.writeValueAsBytes(input));
        assertThat(parser.safeStored("{\"message\":\"legacy data\"}").get("message").stringValue())
                .isEqualTo("legacy data");
    }

    @Test
    void marksUnusableCauseChainsWithoutRejectingOtherwiseValidEvents() {

        ObjectNode input = input();
        ((ObjectNode) input.get("exception")).put("message",
                "Caused by: java.lang.RuntimeException: dependency unavailable\n".repeat(9));
        var prepared = parse(input);
        assertThat(prepared.truncated()).isTrue();
        assertThat(mapper.readTree(prepared.sanitizedJson()).at("/_triageEvidence/unavailable").booleanValue())
                .isTrue();
        assertThat(mapper.readTree(prepared.sanitizedJson()).at("/_triageEvidence/reasonCode").stringValue())
                .isEqualTo("CONTEXT_UNAVAILABLE");
        assertThat(parser.safeStored(prepared.sanitizedJson()).has(TriageEvidence.FIELD)).isFalse();
    }

    @Test
    void keepsCoreEvidenceAheadOfOptionalMetadataAndMarksInsufficientStorageExplicitly() {

        ObjectNode input = input();
        ((ObjectNode) input.get("exception")).put("message", "한😀".repeat(400));
        input.set("metadata", mapper.createObjectNode().put("optional", "x".repeat(1000)));
        TriageInputLimits defaults = new TriageInputLimits();
        TriageInputLimits small = new TriageInputLimits(defaults.bodySize(),
                org.springframework.util.unit.DataSize.ofBytes(1500), defaults.messageLength(), defaults.stackFrames(),
                defaults.frameLength(), defaults.logCount(), defaults.logLength(), defaults.logWindow(),
                defaults.maxEventAge(), defaults.futureTolerance());
        WebhookPayload smallParser = new WebhookPayload(new TriageApiSettings("b".repeat(64), "k1",
                Map.of("k1", "c".repeat(64)), Set.of()), small, VALIDATOR, FINGERPRINTS);
        var prepared = smallParser.parse(mapper.writeValueAsBytes(input), null, credentials);
        var stored = mapper.readTree(prepared.sanitizedJson());
        assertThat(prepared.truncated()).isTrue();
        assertThat(stored.has("metadata")).isFalse();
        assertThat(stored.at("/_triageEvidence/unavailable").booleanValue()).isTrue();
        assertThat(TriageEvidence.storageBytes(stored)).isLessThanOrEqualTo(1500);
        assertThat(stored.get("source").stringValue()).isEqualTo("SADARI_TEST");
        assertThat(new TriageAnalysisContext(new TriageEvidence(FINGERPRINTS), Map.of(), Set.of(),
                new TriageAnalysisContext.Limits()).select(prepared.sanitizedJson(), true,
                    java.util.List.of(), json -> 1, 0).fallbackReason())
                .isEqualTo(TriageAnalysisContext.Reason.CONTEXT_UNAVAILABLE);
    }

    @Test
    void removesMultilineContainersFromStoredPublicAndSelectedDiagnostics() {

        for (String secret : java.util.List.of(
                "credentials={\n\"value\":\"private-container-value\",\n\"inner\":[\"private-nested\"]}",
                "password=[\r\n{\"value\":\"private-container-value\"},\"private-nested\"]",
                "apiKey={\n\"value\":\"private-container-value\"")) {
            ObjectNode input = input();
            ((ObjectNode) input.get("exception")).put("message", secret);
            input.putArray("precedingLogs").addObject().put("timestamp", "2026-12-05T23:59:59Z")
                    .put("level", "ERROR").put("message", secret);
            var prepared = parse(input);
            assertThat(prepared.sanitizedJson()).doesNotContain("private-container-value", "private-nested");
            assertThat(parser.safeStored(prepared.sanitizedJson()).toString())
                    .doesNotContain("private-container-value", "private-nested");
            var selected = new TriageAnalysisContext(new TriageEvidence(FINGERPRINTS), Map.of(), Set.of(),
                    new TriageAnalysisContext.Limits()).select(prepared.sanitizedJson(), prepared.truncated(),
                        java.util.List.of(), text -> 100, 0);
            assertThat(selected.ready()).isTrue();
            assertThat(selected.contextJson()).doesNotContain("private-container-value", "private-nested");
        }
    }

    @Test
    void removesFoldedHeadersFromStoredPublicAndSelectedDiagnostics() {

        ObjectNode input = input();
        String diagnostic = "Authorization: Bearer\n private-fold-one\n\tprivate-fold-two\nnormal diagnostic";
        ((ObjectNode) input.get("exception")).put("message", diagnostic);
        input.putArray("precedingLogs").addObject().put("timestamp", "2026-12-05T23:59:59Z")
                .put("level", "ERROR").put("message", "Cookie:\r\n private-cookie-one\r\n\tprivate-cookie-two");
        input.putObject("metadata").putArray("details").addObject().put("diagnostic", diagnostic);
        var prepared = parse(input);
        assertThat(prepared.sanitizedJson()).contains("normal diagnostic")
                .doesNotContain("private-fold-one", "private-fold-two", "private-cookie-one", "private-cookie-two");
        assertThat(parser.safeStored(prepared.sanitizedJson()).toString())
                .doesNotContain("private-fold-one", "private-fold-two", "private-cookie-one", "private-cookie-two");
        var selected = new TriageAnalysisContext(new TriageEvidence(FINGERPRINTS), Map.of(), Set.of(),
                new TriageAnalysisContext.Limits()).select(prepared.sanitizedJson(), prepared.truncated(),
                    java.util.List.of(), text -> 100, 0);
        assertThat(selected.ready()).isTrue();
        assertThat(selected.contextJson())
                .doesNotContain("private-fold-one", "private-fold-two", "private-cookie-one", "private-cookie-two");
    }

    @Test
    void masksNumericMetadataButPreservesOrdinaryMeasurementsAndHmacIdentity() {

        ObjectNode input = input();
        input.set("metadata", mapper.readTree("""
                {"items":[9001011234567,821012345678,9.001011234567e12,-9001011234567,9001011234567.5],
                 "count":42,"ratio":0.125,"indexes":[0,1,2],"negative":-1}
                """));
        var prepared = parse(input);
        var metadata = mapper.readTree(prepared.sanitizedJson()).get("metadata");
        assertThat(metadata.get("items")).allSatisfy(item -> {
            assertThat(item.isTextual()).isTrue();
            assertThat(item.stringValue()).isEqualTo("***");
        });
        assertThat(metadata.get("count").isIntegralNumber()).isTrue();
        assertThat(metadata.get("count").intValue()).isEqualTo(42);
        assertThat(metadata.get("ratio").decimalValue()).isEqualByComparingTo("0.125");
        assertThat(metadata.get("indexes")).isEqualTo(input.at("/metadata/indexes"));
        assertThat(metadata.get("negative").intValue()).isEqualTo(-1);
        assertThat(parser.safeStored(prepared.sanitizedJson()).get("metadata").toString())
                .isEqualTo(metadata.toString());
        ((ArrayNode) input.at("/metadata/items")).set(0, mapper.valueToTree(9001011234568L));
        var other = parse(input);
        assertThat(other.sanitizedJson()).isEqualTo(prepared.sanitizedJson());
        assertThat(other.digests()).isNotEqualTo(prepared.digests());
    }

    @Test
    void boundsFullPayloadWithUnclosedFramesWhilePreservingEvidencePastTheFirstFiftyFrames() {

        ObjectNode input = input();
        ((ObjectNode) input.get("exception")).put("message", "at p.C.m(".repeat(240000 / 9));
        var stack = ((ObjectNode) input.get("exception")).putArray("stackTrace");
        for (int index = 0; index < 50; index++) {
            stack.add("at org.framework.Dispatcher.run(Dispatcher.java:1)");
        }
        stack.add("Caused by: java.sql.SQLException: dependency unavailable");
        stack.add("at org.our.sadari.Database.connect(Database.java:12)");
        assertThat(mapper.writeValueAsBytes(input).length).isLessThanOrEqualTo(WebhookPayload.MAX_BODY_BYTES);
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () -> {
            var prepared = parse(input);
            assertThat(mapper.readTree(prepared.sanitizedJson()).at("/_triageEvidence/frames/0/method").stringValue())
                    .isEqualTo("org.our.sadari.Database.connect");
        });
    }

    private void parseWithStatus(int status) {

        ObjectNode input = input();
        input.put("httpStatus", status);
        parse(input);
    }

    private WebhookPayload.Prepared parse(ObjectNode input) {

        return parser.parse(mapper.writeValueAsBytes(input), null, credentials);
    }

    private void invalid(byte[] bytes) {

        assertThatThrownBy(() -> parser.parse(bytes, null, credentials)).isInstanceOf(ApiFailure.class)
                .hasMessage("TRIAGE_INVALID_INPUT");
    }

    private ObjectNode input() {

        return (ObjectNode) mapper.readTree("""
                {"source":"SADARI_TEST","service":"sadari-api","environment":"prod",
                "sourceEventId":"event-one","occurredAt":"2026-12-06T00:00:00Z",
                "eventType":"UNHANDLED_EXCEPTION",
                "exception":{"type":"java.lang.IllegalStateException",
                "message":"safe message","stackTrace":["at example.Service.run(Service.java:42)"]}}
                """);
    }

    private WebhookPayload parser(String active, Map<String, String> keys) {

        return new WebhookPayload(new TriageApiSettings("b".repeat(64), active, keys,
                Set.of("/api/items/{id}")), new TriageInputLimits(), VALIDATOR, FINGERPRINTS);
    }
}

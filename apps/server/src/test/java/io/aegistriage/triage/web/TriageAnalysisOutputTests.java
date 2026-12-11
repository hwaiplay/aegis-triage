package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.aegistriage.triage.web.TriageAnalysisOutput.Reason;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class TriageAnalysisOutputTests {

    private static final TriageAnalysisContext.GuideRef SELECTED =
            new TriageAnalysisContext.GuideRef("db", "r1", "timeout");
    private static final TriageAnalysisContext.GuideRef NOT_SELECTED =
            new TriageAnalysisContext.GuideRef("other", "r2", "connection");
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final TriageEvidence evidence = new TriageEvidence(new FingerprintV1(
            new TriageFingerprintSettings(List.of("org.our.sadari"), Duration.ofSeconds(600))));
    private final TriageAnalysisOutput output = new TriageAnalysisOutput(evidence, Set.of("sample-tracker"));

    @Test
    void newActionsRejectMentionsAndControlCharactersButStoredLegacyAnalysesRemainReadable() {

        var selection = select(input());
        for (String field : List.of("title", "description")) {
            for (String value : List.of("Inspect @oncall", "Inspect\u0001details")) {
                ObjectNode result = valid();
                ((ObjectNode) result.at("/suggestedAction/parameters")).put(field, value);
                assertThat(output.validate(bytes(result), selection).reason()).isEqualTo(Reason.ACTION_NOT_ALLOWED);
                assertThat(output.validateStored(bytes(result), selection.contextJson()).valid()).isTrue();
            }
        }
        ObjectNode email = valid();
        ((ObjectNode) email.at("/suggestedAction/parameters")).put("title", "Contact user@example.com");
        var masked = output.validate(bytes(email), selection);
        assertThat(masked.valid()).isTrue();
        assertThat(masked.analysis().suggestedAction().parameters().title()).isEqualTo("Contact ***");
    }

    @Test
    void storedEnglishNarrativeRemainsReadableWithoutTranslation() {

        ObjectNode legacy = valid();
        legacy.put("summary", "Database connection refused");
        legacy.put("rootCause", "Connection pool exhaustion is a hypothesis.");
        legacy.putArray("recommendations").add("Inspect the DataSource connection settings.");
        parameters(legacy).put("title", "Inspect connection failure")
                .put("description", "Review the supplied SQLException evidence.");
        byte[] stored = bytes(legacy);
        byte[] original = stored.clone();
        var result = output.validateStored(stored, select(input()).contextJson());
        assertThat(result.valid()).isTrue();
        var analysis = result.analysis();
        assertThat(analysis.schemaVersion()).isEqualTo("1");
        assertThat(analysis.summary()).isEqualTo("Database connection refused");
        assertThat(analysis.rootCause()).isEqualTo("Connection pool exhaustion is a hypothesis.");
        assertThat(analysis.recommendations()).containsExactly("Inspect the DataSource connection settings.");
        assertThat(analysis.severity().name()).isEqualTo("HIGH");
        assertThat(analysis.confidence()).isEqualByComparingTo(new BigDecimal("0.62"));
        assertThat(analysis.evidence()).hasSize(1);
        assertThat(analysis.evidence().getFirst().stackFrameIndexes()).containsExactly(0);
        assertThat(analysis.suggestedAction().type()).isEqualTo("CREATE_ISSUE");
        assertThat(analysis.suggestedAction().targetRef()).isEqualTo("sample-tracker");
        assertThat(analysis.suggestedAction().parameters().title()).isEqualTo("Inspect connection failure");
        assertThat(analysis.suggestedAction().parameters().description())
                .isEqualTo("Review the supplied SQLException evidence.");
        assertThat(stored).containsExactly(original);
    }

    @Test
    void validatesAllDeliveredEvidenceAndReturnsImmutableTypedData() {

        ObjectNode json = valid();
        ObjectNode ref = (ObjectNode) json.path("evidence").get(0);
        ref.putArray("causeIndexes").add(1);
        ref.put("guideId", "db").put("guideRevision", "r1").put("sectionId", "timeout");
        ref.set("httpLocation", mapper.readTree("{\"method\":\"GET\",\"route\":\"/api/orders/{id}\"}"));
        var result = validate(json);
        assertThat(result.valid()).isTrue();
        assertThat(result.reason()).isNull();
        assertThat(result.analysis().schemaVersion()).isEqualTo("1");
        assertThat(result.analysis().confidence()).isEqualByComparingTo(new BigDecimal("0.62"));
        assertThat(result.analysis().evidence().getFirst().stackFrameIndexes()).containsExactly(0);
        assertThat(result.analysis().evidence().getFirst().causeIndexes()).containsExactly(1);
        assertThat(result.analysis().suggestedAction().targetRef()).isEqualTo("sample-tracker");
        json.put("summary", "changed");
        assertThat(result.analysis().summary()).isEqualTo("샘플 장애 검토");
        assertThatThrownBy(() -> result.analysis().evidence().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.analysis().evidence().getFirst().stackFrameIndexes().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.analysis().recommendations().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void supportsCauseOnlyAndHttpOnlyContextsWithoutInventingStackFrames() {

        ObjectNode causeInput = input();
        ((ObjectNode) causeInput.get("exception")).putArray("stackTrace");
        ObjectNode json = valid();
        json.set("evidence", mapper.readTree("[{\"causeIndexes\":[0]}]"));
        assertThat(output.validate(bytes(json), select(causeInput)).valid()).isTrue();
        json.set("evidence", mapper.readTree("[{\"stackFrameIndexes\":[0]}]"));
        assertThat(output.validate(bytes(json), select(causeInput)).reason()).isEqualTo(Reason.EVIDENCE_INVALID);

        ObjectNode httpInput = input();
        httpInput.remove("exception");
        httpInput.put("eventType", "HTTP_5XX");
        json.set("evidence", mapper.readTree(
                "[{\"httpLocation\":{\"method\":\"GET\",\"route\":\"/api/orders/{id}\"}}]"));
        assertThat(output.validate(bytes(json), select(httpInput)).valid()).isTrue();
        json.set("evidence", mapper.readTree("[{\"causeIndexes\":[0]}]"));
        assertThat(output.validate(bytes(json), select(httpInput)).reason()).isEqualTo(Reason.EVIDENCE_INVALID);
    }

    @Test
    void serializesEachTypedEvidenceVariantBackIntoTheSameAcceptedSchema() {

        for (String reference : List.of("{\"stackFrameIndexes\":[0]}", "{\"causeIndexes\":[1]}",
                "{\"guideId\":\"db\",\"guideRevision\":\"r1\",\"sectionId\":\"timeout\"}",
                "{\"httpLocation\":{\"method\":\"GET\",\"route\":\"/api/orders/{id}\"}}",
                "{\"stackFrameIndexes\":[0],\"causeIndexes\":[1],\"guideId\":\"db\","
                    + "\"guideRevision\":\"r1\",\"sectionId\":\"timeout\"}")) {
            ObjectNode json = valid();
            json.putArray("evidence").add(mapper.readTree(reference));
            var accepted = validate(json);
            assertThat(accepted.valid()).isTrue();
            byte[] serialized = mapper.writeValueAsBytes(accepted.analysis());
            var roundtrip = output.validate(serialized, select(input()));
            assertThat(roundtrip.valid()).as(reference).isTrue();
            assertThat(roundtrip.analysis()).isEqualTo(accepted.analysis());
            JsonNode rendered = mapper.readTree(serialized).path("evidence").get(0);
            assertThat(rendered).isEqualTo(mapper.readTree(reference));
        }
    }

    @Test
    void acceptsASelectedGuideAloneAndRejectsRegisteredButUndeliveredGuides() {

        ObjectNode json = valid();
        json.set("evidence", mapper.readTree(
                "[{\"guideId\":\"db\",\"guideRevision\":\"r1\",\"sectionId\":\"timeout\"}]"));
        assertThat(validate(json).valid()).isTrue();
        for (String field : List.of("guideRevision", "sectionId")) {
            ObjectNode changed = json.deepCopy();
            ((ObjectNode) changed.get("evidence").get(0)).put(field, "not-delivered");
            assertThat(validate(changed).reason()).as(field).isEqualTo(Reason.EVIDENCE_INVALID);
        }
        ((ObjectNode) json.get("evidence").get(0)).put("guideId", "other")
                .put("guideRevision", "r2").put("sectionId", "connection");
        assertThat(validate(json).reason()).isEqualTo(Reason.EVIDENCE_INVALID);
        json.set("evidence", mapper.readTree("[{\"guideId\":\"db\"}]"));
        assertThat(validate(json).reason()).isEqualTo(Reason.EVIDENCE_INVALID);
    }

    @Test
    void usesDeliveredFrameIndexesRatherThanOriginalStackSourceIndexes() {

        var context = select(input());
        assertThat(mapper.readTree(context.contextJson()).at("/evidence/frames/0/sourceIndex").intValue())
                .isEqualTo(51);
        ObjectNode json = valid();
        assertThat(output.validate(bytes(json), context).valid()).isTrue();
        int deliveredFrames = mapper.readTree(context.contextJson()).at("/evidence/frames").size();
        for (String bad : List.of("[{\"stackFrameIndexes\":[51]}]",
                "[{\"stackFrameIndexes\":[" + deliveredFrames + "]}]",
                "[{\"stackFrameIndexes\":[-1]}]", "[{\"stackFrameIndexes\":[0.5]}]",
                "[{\"causeIndexes\":[2]}]", "[{\"stackFrameIndexes\":[\"0\"]}]",
                "[{\"httpLocation\":{\"method\":\"POST\",\"route\":\"/api/orders/{id}\"}}]")) {
            json.set("evidence", mapper.readTree(bad));
            assertThat(validate(json).reason()).as(bad).isEqualTo(Reason.EVIDENCE_INVALID);
        }
    }

    @Test
    void enforcesUnicodeCodePointBoundariesAndNeverCutsMultibyteCharacters() {

        ObjectNode json = valid();
        json.put("summary", "😀".repeat(256));
        json.put("rootCause", "한".repeat(2048));
        parameters(json).put("title", "😀".repeat(256)).put("description", "x".repeat(2048));
        assertThat(validate(json).valid()).isTrue();
        assertThat(validate(json).analysis().summary()).doesNotContain("\ufffd").hasSize(512);
        for (String field : List.of("summary", "rootCause", "title", "description")) {
            ObjectNode bad = valid();
            int maximum = field.equals("summary") || field.equals("title") ? 256 : 2048;
            (field.equals("title") || field.equals("description") ? parameters(bad) : bad)
                    .put(field, "😀".repeat(maximum + 1));
            assertThat(validate(bad).valid()).as(field).isFalse();
        }
    }

    @Test
    void rejectsOversizedRawDisplayFieldsEvenWhenMaskingWouldShrinkThem() {

        for (String field : List.of("summary", "rootCause", "title", "description")) {
            ObjectNode json = valid();
            int maximum = field.equals("summary") || field.equals("title") ? 256 : 2048;
            ObjectNode target = field.equals("title") || field.equals("description") ? parameters(json) : json;
            target.put(field, "password=" + "x".repeat(maximum - 9));
            assertThat(validate(json).valid()).as(field + " exact boundary").isTrue();
            target.put(field, "password=" + "x".repeat(maximum - 8));
            assertThat(validate(json).reason()).as(field + " raw overflow").isEqualTo(Reason.FORMAT_INVALID);
        }
    }

    @Test
    void enforcesTheExactResponseByteLimitIncludingWhitespaceAndMultibyteText() {

        String json = valid().toString();
        int padding = TriageAnalysisOutput.MAX_RESPONSE_BYTES - json.getBytes(StandardCharsets.UTF_8).length;
        String exact = json + " ".repeat(padding);
        assertThat(exact.getBytes(StandardCharsets.UTF_8)).hasSize(16384);
        assertThat(output.validate(exact.getBytes(StandardCharsets.UTF_8), select(input())).valid()).isTrue();
        assertThat(output.validate((exact + " ").getBytes(StandardCharsets.UTF_8), select(input())).reason())
                .isEqualTo(Reason.RESPONSE_LIMIT_EXCEEDED);
    }

    @Test
    void preservesOptionalRecommendationsAndTheDenseUnicodeBoundaryAcrossTypedSerialization() {

        ObjectNode dense = valid();
        dense.remove("recommendations");
        dense.put("summary", "a".repeat(255)).put("rootCause", "😀".repeat(2048));
        parameters(dense).put("title", "a".repeat(256))
                .put("description", "😀".repeat(1794) + "a".repeat(254));
        // 공백 패딩 없이 선택 필드 생략과 UTF-8 경계의 왕복 보존 검증.
        assertThat(bytes(dense).length).isBetween(16350, 16384);
        ObjectNode empty = validWithoutRecommendations();
        empty.putArray("recommendations");
        for (ObjectNode candidate : List.of(dense, validWithoutRecommendations(), empty)) {
            var accepted = validate(candidate);
            assertThat(accepted.valid()).isTrue();
            byte[] serialized = mapper.writeValueAsBytes(accepted.analysis());
            assertThat(output.validate(serialized, select(input())).valid()).isTrue();
            if (accepted.analysis().recommendations().isEmpty()) {
                assertThat(mapper.readTree(serialized).has("recommendations")).isFalse();
            }
        }
        var populated = validate(valid());
        assertThat(output.validate(mapper.writeValueAsBytes(populated.analysis()), select(input())).valid()).isTrue();
        ObjectNode invalid = valid();
        invalid.putNull("recommendations");
        assertThat(validate(invalid).reason()).isEqualTo(Reason.FORMAT_INVALID);
    }

    private ObjectNode validWithoutRecommendations() {

        ObjectNode result = valid();
        result.remove("recommendations");
        return result;
    }

    @Test
    void enforcesRequiredFieldsTypesAdditionalPropertiesAndSchemaVersion() {

        for (String field : List.of("schemaVersion", "summary", "severity", "rootCause", "evidence",
                "suggestedAction", "confidence")) {
            ObjectNode json = valid();
            json.remove(field);
            assertThat(validate(json).reason()).as(field).isEqualTo(Reason.FORMAT_INVALID);
        }
        for (String field : List.of("summary", "rootCause", "confidence")) {
            ObjectNode json = valid();
            json.putArray(field).add("wrong type");
            assertThat(validate(json).reason()).as(field).isEqualTo(Reason.FORMAT_INVALID);
        }
        ObjectNode json = valid();
        json.put("schemaVersion", "2");
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
        json = valid();
        json.put("severity", "URGENT");
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
        json = valid();
        json.put("extra", "unrecognized");
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
        json = valid();
        ((ObjectNode) json.get("evidence").get(0)).put("extra", "unrecognized");
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
        json = valid();
        json.put("summary", "\u2003");
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
    }

    @Test
    void rejectsConfidenceRoundingBypassesAndAcceptsOnlyFiniteJsonNumbersWithinZeroAndOne() {

        String json = valid().toString();
        for (String value : List.of("1.0000000000000001", "-0.0000000000000001", "1e400", "\"0.5\"", "null")) {
            assertThat(output.validate(json.replace("0.62", value).getBytes(StandardCharsets.UTF_8),
                    select(input())).reason()).as(value).isEqualTo(Reason.FORMAT_INVALID);
        }
        for (String value : List.of("0", "1", "0.0000000000000001")) {
            var result = output.validate(json.replace("0.62", value).getBytes(StandardCharsets.UTF_8), select(input()));
            assertThat(result.valid()).as(value).isTrue();
            assertThat(result.analysis().confidence()).isEqualByComparingTo(new BigDecimal(value));
        }
        assertThat(output.validate(json.replace("0.62", "NaN").getBytes(StandardCharsets.UTF_8),
                select(input())).valid()).isFalse();
    }

    @Test
    void boundsEvidenceAndRecommendationsAndRejectsEmptyEvidence() {

        ObjectNode json = valid();
        ArrayNode references = json.putArray("evidence");
        for (int index = 0; index < 8; index++) {
            references.add(mapper.readTree("{\"causeIndexes\":[1]}"));
        }
        ArrayNode recommendations = json.putArray("recommendations");
        for (int index = 0; index < 5; index++) {
            recommendations.add("한".repeat(512));
        }
        assertThat(validate(json).valid()).isTrue();
        references.add(mapper.readTree("{\"causeIndexes\":[1]}"));
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
        json = valid();
        json.putArray("recommendations").add("x".repeat(513));
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
        json = valid();
        for (int index = 0; index < 6; index++) {
            ((ArrayNode) json.get("recommendations")).add("one");
        }
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
        json = valid();
        json.putArray("evidence");
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
    }

    @Test
    void rejectsUnregisteredActionsTargetsAndAuthorityFieldsBeforeAnyFormatCorrection() {

        List<ObjectNode> unsafe = new ArrayList<>();
        ObjectNode json = valid();
        ((ObjectNode) json.get("suggestedAction")).put("type", "RUN_SHELL");
        unsafe.add(json);
        json = valid();
        ((ObjectNode) json.get("suggestedAction")).put("targetRef", "not-registered");
        unsafe.add(json);
        json = valid();
        parameters(json).put("command", "synthetic-command");
        unsafe.add(json);
        json = valid();
        ((ObjectNode) json.get("suggestedAction")).put("url", "https://example.invalid/target");
        unsafe.add(json);
        json = valid();
        json.put("owner", "synthetic-owner");
        unsafe.add(json);
        json = valid();
        json.put("approved", true);
        unsafe.add(json);
        for (String alias : List.of("ownerId", "OWNER_ID", "Owner-Id", "isApproved", "IS_APPROVED",
                "is-approved", "permissionIds", "roleId", "approvalStatus", "approverId", "authorities")) {
            json = valid();
            json.put(alias, "synthetic-authority");
            unsafe.add(json);
            json = valid();
            ((ObjectNode) json.get("evidence").get(0)).put(alias, "synthetic-authority");
            unsafe.add(json);
        }
        for (ObjectNode bad : unsafe) {
            bad.remove("summary");
            assertThat(validate(bad).reason()).isEqualTo(Reason.ACTION_NOT_ALLOWED);
            assertThat(new TriageAnalysisDecision().decide(validate(bad), 1, true))
                    .isInstanceOf(TriageAnalysisDecision.Fallback.class);
        }
        assertThat(new TriageAnalysisOutput(evidence, Set.of()).validate(bytes(valid()), select(input())).reason())
                .isEqualTo(Reason.ACTION_NOT_ALLOWED);
    }

    @Test
    void prioritizesInventedEvidenceOverSimultaneousMissingDisplayFields() {

        ObjectNode json = valid();
        json.remove("summary");
        json.set("evidence", mapper.readTree("[{\"stackFrameIndexes\":[51]}]"));
        assertThat(validate(json).reason()).isEqualTo(Reason.EVIDENCE_INVALID);
        assertThat(new TriageAnalysisDecision().decide(validate(json), 1, true))
                .isInstanceOf(TriageAnalysisDecision.Fallback.class);
    }

    @Test
    void masksKoreanDisplayFieldsAndPreservesTechnicalIdentifiersBeforeReturningOrLoggingResults() {

        ObjectNode json = valid();
        json.put("summary", "연결 장애 SQLTransientConnectionException password=synthetic-password");
        json.put("rootCause", "가설: DataSource 연결 실패 Bearer synthetic-bearer");
        parameters(json).put("title", "연결 장애 검토 email=sample@example.invalid")
                .put("description", "DB 연결 설정 확인 Authorization: Basic synthetic-basic");
        json.putArray("recommendations").add("의존성 상태 확인 https://example.invalid/?token=synthetic-token");
        Logger logger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            var result = validate(json);
            assertThat(result.valid()).isTrue();
            String safe = result.analysis().toString();
            assertThat(safe).contains("***").doesNotContain("synthetic-password", "synthetic-bearer",
                    "sample@example.invalid", "synthetic-basic", "synthetic-token");
            assertThat(result.analysis().summary()).contains("연결 장애", "SQLTransientConnectionException");
            assertThat(result.analysis().rootCause()).contains("가설", "DataSource");
            assertThat(result.analysis().recommendations()).singleElement().asString().contains("의존성 상태 확인");
            assertThat(result.analysis().suggestedAction().parameters().title()).contains("연결 장애 검토");
            assertThat(result.analysis().suggestedAction().parameters().description()).contains("DB 연결 설정 확인");
            assertThat(result.analysis().severity().name()).isEqualTo("HIGH");
            assertThat(result.analysis().evidence().getFirst().stackFrameIndexes()).containsExactly(0);
            assertThat(result.analysis().suggestedAction().type()).isEqualTo("CREATE_ISSUE");
            assertThat(result.analysis().suggestedAction().targetRef()).isEqualTo("sample-tracker");
            assertThat(logs.list).allSatisfy(log -> assertThat(log.getFormattedMessage())
                    .doesNotContain("synthetic-password", "synthetic-bearer", "synthetic-token"));
            json.put("extra", "password=synthetic-invalid");
            var invalid = validate(json);
            assertThat(invalid.analysis()).isNull();
            assertThat(invalid.reason()).isEqualTo(Reason.FORMAT_INVALID);
            var decision = new TriageAnalysisDecision().decide(invalid, 1, true);
            assertThat(decision.toString()).doesNotContain("synthetic-invalid", "password=");
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
    }

    @Test
    void rejectsReferenceChangesCausedByMaskingInsteadOfReauthorizingChangedIdentifiers() {

        ObjectNode json = valid();
        ((ObjectNode) json.get("suggestedAction")).put("targetRef", "01012345678");
        var registeredNumeric = new TriageAnalysisOutput(evidence, Set.of("01012345678"));
        assertThat(registeredNumeric.validate(bytes(json), select(input())).reason())
                .isEqualTo(Reason.ACTION_NOT_ALLOWED);
    }

    @Test
    void neverAcceptsAmbiguousJsonFencesTrailingTokensExcessiveDepthOrBrokenUtf8() {

        for (String duplicate : List.of("{\"summary\":\"one\",\"summary\":\"two\"}",
                "{\"evidence\":[{\"causeIndexes\":[0],\"causeIndexes\":[1]}]}",
                "{\"summary\":\"one\",\"summary\":\"two\",BROKEN")) {
            assertThat(output.validate(duplicate.getBytes(StandardCharsets.UTF_8), select(input())).reason())
                    .isEqualTo(Reason.UNSAFE_JSON);
        }
        for (String malformed : List.of("```json\n" + valid() + "\n```", valid() + "{}", "not JSON", "{")) {
            assertThat(output.validate(malformed.getBytes(StandardCharsets.UTF_8), select(input())).reason())
                    .isEqualTo(Reason.PARSE_INVALID);
        }
        String deep = "[".repeat(11) + "0" + "]".repeat(11);
        assertThat(output.validate(deep.getBytes(StandardCharsets.UTF_8), select(input())).reason())
                .isEqualTo(Reason.UNSAFE_JSON);
        assertThat(output.validate(new byte[] {(byte) 0xc3, 0x28}, select(input())).reason())
                .isEqualTo(Reason.UNSAFE_JSON);
        assertThat(output.validate(("{\"confidence\":" + "1".repeat(129) + "}")
                .getBytes(StandardCharsets.UTF_8), select(input())).reason()).isEqualTo(Reason.UNSAFE_JSON);
        for (String surrogate : List.of("{\"summary\":\"\\ud800\"}", "{\"\\ud800\":\"value\"}",
                "{\"summary\":\"\\udc00\"}")) {
            assertThat(output.validate(surrogate.getBytes(StandardCharsets.UTF_8), select(input())).reason())
                    .isEqualTo(Reason.UNSAFE_JSON);
        }
    }

    @Test
    void distrustsReadyFlagsInvalidContextShapesAndInvalidTokenBudgets() {

        var ready = select(input());
        for (String context : List.of("null", "[]", "{}", "{\"version\":\"ctx1\"}",
                ready.contextJson().replace("\"ctx1\"", "\"ctx9\""),
                ready.contextJson().replace("\"causeIndex\":1", "\"causeIndex\":8"),
                ready.contextJson().replace("\"guides\":[", "\"extra\":true,\"guides\":["))) {
            var forged = new TriageAnalysisContext.Selection(context, null, 10, 10);
            assertThat(output.validate(bytes(valid()), forged).reason()).as(context)
                    .isEqualTo(Reason.CONTEXT_UNAVAILABLE);
        }
        for (int tokens : List.of(-1, 0, 4097)) {
            var forged = new TriageAnalysisContext.Selection(ready.contextJson(), null, tokens, 10);
            assertThat(output.validate(bytes(valid()), forged).reason()).isEqualTo(Reason.CONTEXT_UNAVAILABLE);
        }
        for (int tokens : List.of(-1, 0, 1025)) {
            var forged = new TriageAnalysisContext.Selection(ready.contextJson(), null, 10, tokens);
            assertThat(output.validate(bytes(valid()), forged).reason()).isEqualTo(Reason.CONTEXT_UNAVAILABLE);
        }
        ObjectNode oversized = (ObjectNode) mapper.readTree(ready.contextJson());
        oversized.put("source", "x".repeat(16385));
        assertThat(output.validate(bytes(valid()), new TriageAnalysisContext.Selection(
                oversized.toString(), null, 10, 10)).reason()).isEqualTo(Reason.CONTEXT_UNAVAILABLE);
        assertThat(output.validate(bytes(valid()), null).reason()).isEqualTo(Reason.CONTEXT_UNAVAILABLE);
        assertThat(output.validate(bytes(valid()), new TriageAnalysisContext.Selection(null, null, 1, 1)).reason())
                .isEqualTo(Reason.CONTEXT_UNAVAILABLE);
        assertThat(output.validate(bytes(valid()), new TriageAnalysisContext.Selection(ready.contextJson(),
                TriageAnalysisContext.Reason.CONTEXT_UNAVAILABLE, 1, 1)).reason())
                .isEqualTo(Reason.CONTEXT_UNAVAILABLE);
    }

    @Test
    void treatsModelProvidedSchemaReferencesAsDataAndNeverAsSchemaRetrievalLocations() {

        ObjectNode json = valid();
        json.put("$schema", "http://127.0.0.1:1/not-a-schema");
        json.put("$ref", "file:///not-a-schema");
        assertThat(validate(json).reason()).isEqualTo(Reason.FORMAT_INVALID);
    }

    private TriageAnalysisOutput.Validation validate(ObjectNode json) {

        return output.validate(bytes(json), select(input()));
    }

    private byte[] bytes(ObjectNode json) {

        return mapper.writeValueAsBytes(json);
    }

    private ObjectNode parameters(ObjectNode json) {

        return (ObjectNode) json.at("/suggestedAction/parameters");
    }

    private ObjectNode valid() {

        return (ObjectNode) mapper.readTree("""
                {"schemaVersion":"1","summary":"샘플 장애 검토","severity":"HIGH",
                 "rootCause":"의존성 연결 상태의 추가 확인이 필요합니다.",
                 "evidence":[{"stackFrameIndexes":[0]}],"recommendations":["연결 상태 확인"],
                 "confidence":0.62,"suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
                 "parameters":{"title":"장애 검토","description":"근거 확인 후 수동 검토"}}}
                """);
    }

    private ObjectNode input() {

        ObjectNode input = (ObjectNode) mapper.readTree("""
                {"source":"sample","service":"sample-service","environment":"prod",
                 "eventType":"UNHANDLED_EXCEPTION","httpStatus":503,"occurredAt":"2026-12-06T00:00:00Z",
                 "exception":{"type":"java.lang.RuntimeException","message":"request failed"},
                 "requestContext":{"method":"GET","route":"/api/orders/{id}"}}
                """);
        ArrayNode stack = ((ObjectNode) input.get("exception")).putArray("stackTrace");
        for (int index = 0; index < 50; index++) {
            stack.add("at org.springframework.Framework.run(Framework.java:" + index + ")");
        }
        stack.add("Caused by: java.sql.SQLException: connection unavailable");
        stack.add("at org.our.sadari.Database.connect(Database.java:123)");
        return input;
    }

    private TriageAnalysisContext.Selection select(ObjectNode input) {

        return new TriageAnalysisContext(evidence, Map.of(SELECTED, "등록된 샘플 가이드", NOT_SELECTED, "미선택 가이드"),
                Set.of("/api/orders/{id}"), new TriageAnalysisContext.Limits())
                .select(input.toString(), false, List.of(SELECTED), text -> 100, 0);
    }
}

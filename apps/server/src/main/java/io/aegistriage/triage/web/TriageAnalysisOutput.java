package io.aegistriage.triage.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.networknt.schema.OutputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

// 모델 호출·저장·실행 없이 실제 전달한 컨텍스트 기준으로 출력 검증.
final class TriageAnalysisOutput {

    static final int MAX_RESPONSE_BYTES = 16384;
    private static final Set<String> CONTEXT_FIELDS = Set.of("version", "truncated", "source", "service",
            "environment", "eventType", "httpStatus", "evidence", "guides", "httpLocation", "logs");
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final Set<String> FORBIDDEN_FIELDS = Set.of("url", "uri", "endpoint", "targeturl", "callbackurl",
            "command", "cmd", "shell", "owner", "ownerid", "ownerref", "userid", "actorid", "role", "roles",
            "roleid", "permission", "permissions", "permissionids", "authority", "authorities", "approved",
            "isapproved", "approvedyn", "approvedby", "approvedat", "approver", "approverid", "approval",
            "approvalstatus", "approvaltoken", "authorization", "status", "tenantid", "projectid");
    private static final JsonMapper STRICT_JSON = jsonMapper();
    private static final Schema OUTPUT_SCHEMA = loadSchema();
    private final TriageEvidence evidence;
    private final Set<String> allowedTargets;
    private final SensitiveDataMasker masker = new SensitiveDataMasker();

    TriageAnalysisOutput(TriageEvidence evidence, Set<String> allowedTargets) {

        this.evidence = Objects.requireNonNull(evidence);
        this.allowedTargets = Set.copyOf(allowedTargets);
        if (this.allowedTargets.size() > 100 || this.allowedTargets.stream().anyMatch(value -> !logical(value))) {
            throw new IllegalArgumentException("Invalid logical action target registry");
        }
    }

    /** 반환값은 검증 결과이며 ANALYZED 저장이나 외부 액션의 승인이 아님. */
    Validation validate(byte[] response, TriageAnalysisContext.Selection selection) {

        return validate(response, context(selection), true);
    }

    /** 이미 저장한 분석의 구조·근거 재검증. 새 호출/토큰 계산 권한을 만들지 않음. */
    Validation validateStored(byte[] response, String storedContext) {

        return validate(response, context(storedContext), false);
    }

    private Validation validate(byte[] response, JsonNode context, boolean newAnalysis) {

        if (context == null) {
            return failed(Reason.CONTEXT_UNAVAILABLE);
        }
        if (response == null || response.length == 0) {
            return failed(Reason.PARSE_INVALID);
        }
        if (response.length > MAX_RESPONSE_BYTES) {
            return failed(Reason.RESPONSE_LIMIT_EXCEEDED);
        }
        JsonNode parsed;
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(response)).toString();
            parsed = read(text);
        } catch (CharacterCodingException exception) {
            return failed(Reason.UNSAFE_JSON);
        } catch (UnsafeInput exception) {
            return failed(exception.reason);
        }
        if (!unicode(parsed)) {
            return failed(Reason.UNSAFE_JSON);
        }
        Reason semanticFailure = semantic(parsed, context);
        if (semanticFailure != null) {
            return failed(semanticFailure);
        }
        if (!rawDisplayBounds(parsed)) {
            return failed(Reason.FORMAT_INVALID);
        }
        JsonNode sanitized;
        try {
            sanitized = masker.maskTree(parsed, "");
        } catch (RuntimeException exception) {
            return failed(Reason.MASKING_FAILED);
        }
        // 검증 라이브러리 전달 전 마스킹. 식별자 변경도 다시 검증.
        if (!unicode(sanitized) || STRICT_JSON.writeValueAsBytes(sanitized).length > MAX_RESPONSE_BYTES) {
            return failed(Reason.MASKING_FAILED);
        }
        semanticFailure = semantic(sanitized, context);
        if (semanticFailure != null) {
            return failed(semanticFailure);
        }
        if (!OUTPUT_SCHEMA.validate(sanitized, OutputFormat.BOOLEAN)
                || !nonblank(sanitized) || !finiteConfidence(sanitized.get("confidence"))) {
            return failed(Reason.FORMAT_INVALID);
        }
        JsonNode parameters = sanitized.at("/suggestedAction/parameters");
        if (newAnalysis && (!TriageActionText.safeCharacters(text(parameters, "title"))
                || !TriageActionText.safeCharacters(text(parameters, "description")))) {
            return failed(Reason.ACTION_NOT_ALLOWED);
        }
        return new Validation(analysis(sanitized), null);
    }

    private JsonNode context(TriageAnalysisContext.Selection selection) {

        if (selection == null || !selection.ready() || selection.contextJson() == null
                || selection.inputTokens() < 1 || selection.inputTokens() > 4096
                || selection.outputTokens() < 1 || selection.outputTokens() > 1024) {
            return null;
        }
        return context(selection.contextJson());
    }

    private JsonNode context(String stored) {

        if (stored == null || !StandardCharsets.UTF_8.newEncoder().canEncode(stored)
                || stored.getBytes(StandardCharsets.UTF_8).length > 16384) {
            return null;
        }
        JsonNode context;
        try {
            context = read(stored);
        } catch (UnsafeInput exception) {
            return null;
        }
        if (!unicode(context) || !fields(context, CONTEXT_FIELDS)
                || !"ctx1".equals(text(context, "version")) || !context.path("truncated").isBoolean()
                || !evidence.valid(context.path("evidence")) || !validGuides(context.path("guides"))
                || !validLogs(context.path("logs"))) {
            return null;
        }
        for (String field : List.of("source", "service", "environment", "eventType")) {
            if (context.has(field) && (!context.get(field).isTextual() || text(context, field).isBlank()
                    || text(context, field).length() > 256)) {
                return null;
            }
        }
        if (context.has("eventType") && !Set.of("UNHANDLED_EXCEPTION", "HTTP_5XX")
                .contains(text(context, "eventType"))) {
            return null;
        }
        JsonNode status = context.get("httpStatus");
        if (status != null && (!status.isIntegralNumber() || !status.canConvertToInt()
                || status.intValue() < 500 || status.intValue() > 599)) {
            return null;
        }
        JsonNode location = context.get("httpLocation");
        if (location != null && (status == null || !fields(location, Set.of("method", "route"))
                || !METHODS.contains(text(location, "method")) || !route(text(location, "route")))) {
            return null;
        }
        JsonNode facts = context.get("evidence");
        boolean causeMessage = false;
        for (JsonNode cause : facts.get("causes")) {
            String message = text(cause, "message");
            causeMessage |= !message.isBlank() && !message.equals("***");
        }
        if (facts.get("frames").isEmpty() && !causeMessage && location == null) {
            return null;
        }
        return context;
    }

    private boolean validGuides(JsonNode guides) {

        if (!guides.isArray() || guides.size() > 3) {
            return false;
        }
        Set<Guide> references = new HashSet<>();
        for (JsonNode guide : guides) {
            if (!fields(guide, Set.of("guideId", "revision", "sectionId", "text"))
                    || !logical(text(guide, "guideId")) || !logical(text(guide, "revision"))
                    || !logical(text(guide, "sectionId")) || !guide.path("text").isTextual()
                    || text(guide, "text").getBytes(StandardCharsets.UTF_8).length > 4096
                    || !references.add(new Guide(text(guide, "guideId"), text(guide, "revision"),
                        text(guide, "sectionId")))) {
                return false;
            }
        }
        return true;
    }

    private boolean validLogs(JsonNode logs) {

        if (!logs.isArray() || logs.size() > 10) {
            return false;
        }
        for (JsonNode log : logs) {
            if (!fields(log, Set.of("timestamp", "level", "message")) || !log.path("message").isTextual()
                    || text(log, "message").codePointCount(0, text(log, "message").length()) > 512
                    || !Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL").contains(text(log, "level"))) {
                return false;
            }
            try {
                Instant.parse(text(log, "timestamp"));
            } catch (DateTimeException exception) {
                return false;
            }
        }
        return true;
    }

    private Reason semantic(JsonNode output, JsonNode context) {

        if (forbiddenFields(output)) {
            return Reason.ACTION_NOT_ALLOWED;
        }
        JsonNode action = output.get("suggestedAction");
        if (action != null && action.isObject()) {
            if (!fields(action, Set.of("type", "targetRef", "parameters"))
                    || action.has("type") && !"CREATE_ISSUE".equals(text(action, "type"))
                    || action.has("targetRef") && !allowedTargets.contains(text(action, "targetRef"))) {
                return Reason.ACTION_NOT_ALLOWED;
            }
            JsonNode parameters = action.get("parameters");
            if (parameters != null && parameters.isObject()
                    && !fields(parameters, Set.of("title", "description"))) {
                return Reason.ACTION_NOT_ALLOWED;
            }
        }
        JsonNode references = output.get("evidence");
        if (references == null || !references.isArray()) {
            return null;
        }
        for (JsonNode reference : references) {
            if (!reference.isObject()) {
                continue;
            }
            if (!indexes(reference.get("stackFrameIndexes"), context.at("/evidence/frames").size())
                    || !indexes(reference.get("causeIndexes"), context.at("/evidence/causes").size())) {
                return Reason.EVIDENCE_INVALID;
            }
            if (reference.has("guideId") || reference.has("guideRevision") || reference.has("sectionId")) {
                boolean delivered = false;
                for (JsonNode guide : context.get("guides")) {
                    delivered |= text(reference, "guideId").equals(text(guide, "guideId"))
                            && text(reference, "guideRevision").equals(text(guide, "revision"))
                            && text(reference, "sectionId").equals(text(guide, "sectionId"));
                }
                if (!delivered) {
                    return Reason.EVIDENCE_INVALID;
                }
            }
            if (reference.has("httpLocation") && (!context.has("httpLocation")
                    || !reference.get("httpLocation").equals(context.get("httpLocation")))) {
                return Reason.EVIDENCE_INVALID;
            }
        }
        return null;
    }

    private boolean indexes(JsonNode indexes, int deliveredCount) {

        if (indexes == null) {
            return true;
        }
        if (!indexes.isArray()) {
            return false;
        }
        for (JsonNode index : indexes) {
            if (!index.isIntegralNumber() || !index.canConvertToInt()
                    || index.intValue() < 0 || index.intValue() >= deliveredCount) {
                return false;
            }
        }
        return true;
    }

    private boolean forbiddenFields(JsonNode node) {

        if (node.isObject()) {
            for (var entry : node.properties()) {
                String name = entry.getKey().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
                if (FORBIDDEN_FIELDS.contains(name) || forbiddenFields(entry.getValue())) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                if (forbiddenFields(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean nonblank(JsonNode node) {

        if (text(node, "summary").isBlank() || text(node, "rootCause").isBlank()
                || text(node.at("/suggestedAction/parameters"), "title").isBlank()
                || text(node.at("/suggestedAction/parameters"), "description").isBlank()) {
            return false;
        }
        for (JsonNode recommendation : node.path("recommendations")) {
            if (recommendation.stringValue().isBlank()) {
                return false;
            }
        }
        return true;
    }

    private boolean rawDisplayBounds(JsonNode node) {

        JsonNode limits = OUTPUT_SCHEMA.getSchemaNode().path("properties");
        if (!withinLength(node.get("summary"), limits.at("/summary/maxLength").intValue())
                || !withinLength(node.get("rootCause"), limits.at("/rootCause/maxLength").intValue())) {
            return false;
        }
        JsonNode actionLimits = limits.at("/suggestedAction/properties/parameters/properties");
        JsonNode parameters = node.at("/suggestedAction/parameters");
        if (!withinLength(parameters.get("title"), actionLimits.at("/title/maxLength").intValue())
                || !withinLength(parameters.get("description"), actionLimits.at("/description/maxLength").intValue())) {
            return false;
        }
        JsonNode recommendations = node.get("recommendations");
        if (recommendations != null && recommendations.isArray()) {
            int maximum = limits.at("/recommendations/items/maxLength").intValue();
            for (JsonNode recommendation : recommendations) {
                if (!withinLength(recommendation, maximum)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean withinLength(JsonNode value, int maximum) {

        return value == null || !value.isTextual()
                || value.stringValue().codePointCount(0, value.stringValue().length()) <= maximum;
    }

    private boolean finiteConfidence(JsonNode confidence) {

        return confidence != null && confidence.isNumber() && Double.isFinite(confidence.doubleValue())
                && confidence.decimalValue().compareTo(BigDecimal.ZERO) >= 0
                && confidence.decimalValue().compareTo(BigDecimal.ONE) <= 0;
    }

    private Analysis analysis(JsonNode node) {

        List<EvidenceRef> references = new ArrayList<>();
        for (JsonNode reference : node.get("evidence")) {
            JsonNode location = reference.get("httpLocation");
            references.add(new EvidenceRef(integerList(reference.path("stackFrameIndexes")),
                    integerList(reference.path("causeIndexes")), nullableText(reference, "guideId"),
                    nullableText(reference, "guideRevision"), nullableText(reference, "sectionId"),
                    location == null ? null : new HttpLocation(text(location, "method"), text(location, "route"))));
        }
        List<String> recommendations = new ArrayList<>();
        node.path("recommendations").forEach(item -> recommendations.add(item.stringValue()));
        JsonNode action = node.get("suggestedAction");
        JsonNode parameters = action.get("parameters");
        return new Analysis(text(node, "schemaVersion"), text(node, "summary"),
                Severity.valueOf(text(node, "severity")), text(node, "rootCause"), references,
                new SuggestedAction("CREATE_ISSUE", text(action, "targetRef"),
                    new ActionParameters(text(parameters, "title"), text(parameters, "description"))),
                node.get("confidence").decimalValue(), recommendations);
    }

    private List<Integer> integerList(JsonNode indexes) {

        List<Integer> result = new ArrayList<>();
        indexes.forEach(index -> result.add(index.intValue()));
        return List.copyOf(result);
    }

    private static JsonMapper jsonMapper() {

        return JsonMapper.builder(JsonFactory.builder().streamReadConstraints(StreamReadConstraints.builder()
                        .maxNestingDepth(10).maxStringLength(MAX_RESPONSE_BYTES).maxNumberLength(128).build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    }

    private static JsonNode read(String json) {

        try {
            JsonNode result = STRICT_JSON.readTree(json);
            if (result == null) {
                throw new UnsafeInput(Reason.PARSE_INVALID);
            }
            return result;
        } catch (StreamConstraintsException exception) {
            throw new UnsafeInput(Reason.UNSAFE_JSON);
        } catch (JacksonException exception) {
            // shortcut: Jackson 3.1.5에 중복 키 전용 예외가 없어 고정 접두사 사용. Jackson 변경 시 회귀 검증.
            if (exception.getMessage().startsWith("Duplicate Object property ")) {
                throw new UnsafeInput(Reason.UNSAFE_JSON);
            }
            throw new UnsafeInput(Reason.PARSE_INVALID);
        }
    }

    private static boolean unicode(JsonNode node) {

        if (node == null) {
            return false;
        }
        if (node.isTextual()) {
            return StandardCharsets.UTF_8.newEncoder().canEncode(node.stringValue());
        }
        if (node.isObject()) {
            for (var entry : node.properties()) {
                if (!StandardCharsets.UTF_8.newEncoder().canEncode(entry.getKey()) || !unicode(entry.getValue())) {
                    return false;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                if (!unicode(child)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Schema loadSchema() {

        try (InputStream input = TriageAnalysisOutput.class.getResourceAsStream(
                "/triage/analysis-output-v1.schema.json")) {
            if (input == null) {
                throw new IllegalStateException("Missing bundled analysis output schema");
            }
            SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                    builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources(false).allow(iri -> false)));
            Schema schema = registry.getSchema(SchemaLocation.of("urn:aegis-triage:analysis-output:1"),
                    STRICT_JSON.readTree(input));
            schema.initializeValidators();
            return schema;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot load bundled analysis output schema");
        }
    }

    private static boolean fields(JsonNode node, Set<String> allowed) {

        return node.isObject() && node.propertyNames().stream().allMatch(allowed::contains);
    }

    private static boolean logical(String value) {

        return value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    }

    private static boolean route(String route) {

        return route.length() <= 256 && route.matches("/[A-Za-z0-9_/{}/.:-]*")
                && !route.contains("..") && !route.contains("//");
    }

    private static String text(JsonNode node, String field) {

        return node.path(field).isTextual() ? node.path(field).stringValue() : "";
    }

    private static String nullableText(JsonNode node, String field) {

        return node.has(field) ? text(node, field) : null;
    }

    private Validation failed(Reason reason) {

        return new Validation(null, reason);
    }

    static final class Validation {

        private final Analysis analysis;
        private final Reason reason;

        private Validation(Analysis analysis, Reason reason) {

            this.analysis = analysis;
            this.reason = reason;
        }

        Analysis analysis() {

            return analysis;
        }

        Reason reason() {

            return reason;
        }

        boolean valid() {

            return analysis != null && reason == null;
        }
    }

    record Analysis(String schemaVersion, String summary, Severity severity, String rootCause,
            List<EvidenceRef> evidence, SuggestedAction suggestedAction, BigDecimal confidence,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> recommendations) {

        Analysis {

            evidence = List.copyOf(evidence);
            recommendations = List.copyOf(recommendations);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    record EvidenceRef(List<Integer> stackFrameIndexes, List<Integer> causeIndexes, String guideId,
            String guideRevision, String sectionId, HttpLocation httpLocation) {

        EvidenceRef {

            stackFrameIndexes = List.copyOf(stackFrameIndexes);
            causeIndexes = List.copyOf(causeIndexes);
        }
    }

    record HttpLocation(String method, String route) {
    }

    record SuggestedAction(String type, String targetRef, ActionParameters parameters) {
    }

    record ActionParameters(String title, String description) {
    }

    private record Guide(String id, String revision, String section) {
    }

    enum Severity {
        LOW, MEDIUM, HIGH, CRITICAL
    }

    enum Reason {
        PARSE_INVALID, FORMAT_INVALID, UNSAFE_JSON, RESPONSE_LIMIT_EXCEEDED, CONTEXT_UNAVAILABLE,
        EVIDENCE_INVALID, ACTION_NOT_ALLOWED, MASKING_FAILED, INVALID_ATTEMPT, BUDGET_UNAVAILABLE,
        TIMEOUT, RATE_LIMITED, REFUSAL, OUTPUT_TRUNCATED, LLM_RESULT_UNKNOWN
    }

    private static final class UnsafeInput extends RuntimeException {

        private final Reason reason;

        private UnsafeInput(Reason reason) {

            super(reason.name(), null, false, false);
            this.reason = reason;
        }
    }
}

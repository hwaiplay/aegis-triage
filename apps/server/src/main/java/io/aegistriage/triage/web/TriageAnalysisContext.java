package io.aegistriage.triage.web;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToIntFunction;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

// 모델/DB 연결 없는 컨텍스트 선택·보존 형식의 순수 계약.
final class TriageAnalysisContext {

    private static final int MAX_GUIDES = 3;
    private static final int GUIDE_BYTES = 4096;
    private static final int MAX_LOGS = 10;
    private final JsonMapper mapper = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(10).build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final SensitiveDataMasker masker = new SensitiveDataMasker();
    private final TriageEvidence evidence;
    private final Map<GuideRef, String> guides;
    private final Set<String> routes;
    private final Limits limits;

    TriageAnalysisContext(TriageEvidence evidence, Map<GuideRef, String> registeredGuides,
            Set<String> registeredRoutes, Limits limits) {

        this.evidence = Objects.requireNonNull(evidence);
        this.guides = Map.copyOf(registeredGuides);
        this.routes = Set.copyOf(registeredRoutes);
        this.limits = Objects.requireNonNull(limits);
        if (guides.size() > 100 || guides.values().stream()
                .anyMatch(text -> !StandardCharsets.UTF_8.newEncoder().canEncode(text)
                    || text.getBytes(StandardCharsets.UTF_8).length > 65536)
                || routes.stream().anyMatch(route -> route.length() > 256
                    || !route.matches("/[A-Za-z0-9_/{}/.:-]*") || route.contains("..") || route.contains("//"))) {
            throw new IllegalArgumentException("Registered guide catalog exceeds its boundary");
        }
    }

    /** 입력은 인증/마스킹/절단 계약을 통과한 저장 JSON. 반환값은 LLM 실행 권한이 아님. */
    Selection select(String storedJson, boolean storedTruncated, List<GuideRef> requestedGuides,
            ToIntFunction<String> countTokens, int overheadTokens) {

        if (storedJson == null || storedJson.getBytes(StandardCharsets.UTF_8).length > 65536
                || requestedGuides == null || requestedGuides.size() > MAX_GUIDES) {
            return failed(Reason.CONTEXT_UNAVAILABLE);
        }
        JsonNode safe;
        try {
            JsonNode parsed = mapper.readTree(storedJson);
            if (parsed == null || !parsed.isObject()) {
                return failed(Reason.CONTEXT_UNAVAILABLE);
            }
            safe = masker.maskTree(parsed, "");
        } catch (tools.jackson.core.JacksonException exception) {
            return failed(Reason.CONTEXT_UNAVAILABLE);
        }
        if (safe == null || !safe.isObject()) {
            return failed(Reason.CONTEXT_UNAVAILABLE);
        }
        JsonNode preserved = safe.get(TriageEvidence.FIELD);
        boolean legacy = preserved == null;
        if (legacy) {
            try {
                preserved = evidence.preserve(safe, "");
            } catch (IllegalArgumentException exception) {
                return failed(Reason.CONTEXT_UNAVAILABLE);
            }
        }
        if (!evidence.valid(preserved) || !sufficient(safe, preserved, legacy && storedTruncated)) {
            return failed(Reason.CONTEXT_UNAVAILABLE);
        }
        ObjectNode context = mapper.createObjectNode().put("version", TriageEvidence.VERSION)
                .put("truncated", storedTruncated || preserved.path("truncated").asBoolean(false));
        for (String field : List.of("source", "service", "environment", "eventType", "httpStatus")) {
            if (safe.has(field)) {
                context.set(field, safe.get(field));
            }
        }
        context.set("evidence", preserved.deepCopy());
        JsonNode request = safe.get("requestContext");
        if (endpoint(safe)) {
            context.set("httpLocation", mapper.createObjectNode()
                    .put("method", TriageEvidence.string(request, "method"))
                    .put("route", TriageEvidence.string(request, "route")));
        }
        ArrayNode selectedGuides = context.putArray("guides");
        for (GuideRef ref : requestedGuides.stream().distinct().toList()) {
            if (ref == null) {
                return failed(Reason.CONTEXT_UNAVAILABLE);
            }
            String text = guides.get(ref);
            if (text == null) {
                return failed(Reason.CONTEXT_UNAVAILABLE);
            }
            String masked = masker.mask(text, "");
            String limited = limitBytes(masked, GUIDE_BYTES);
            if (!masked.equals(limited)) {
                context.put("truncated", true);
            }
            selectedGuides.add(mapper.createObjectNode().put("guideId", ref.guideId())
                    .put("revision", ref.revision()).put("sectionId", ref.sectionId()).put("text", limited));
        }
        ArrayNode logs = context.putArray("logs");
        selectLogs(safe, logs, context);
        if (countTokens == null || overheadTokens < 0 || overheadTokens >= limits.inputTokens()) {
            return failed(Reason.CONTEXT_BUDGET_UNAVAILABLE);
        }
        // 문서는 우선 등록된 선택 근거로 유지하고 로그부터 제거. 자동 분할/추가 호출 금지.
        while (true) {
            String json = mapper.writeValueAsString(context);
            int tokens;
            try {
                tokens = countTokens.applyAsInt(json);
            } catch (RuntimeException exception) {
                return failed(Reason.CONTEXT_BUDGET_UNAVAILABLE);
            }
            if (tokens <= 0) {
                return failed(Reason.CONTEXT_BUDGET_UNAVAILABLE);
            }
            if (TriageEvidence.storageBytes(context) <= limits.bytes()
                    && (long) tokens + overheadTokens <= limits.inputTokens()) {
                return new Selection(json, null, tokens + overheadTokens, limits.outputTokens());
            }
            if (!logs.isEmpty()) {
                logs.remove(logs.size() - 1);
                context.put("truncated", true);
            } else {
                return failed(Reason.CONTEXT_LIMIT_EXCEEDED);
            }
        }
    }

    private boolean sufficient(JsonNode safe, JsonNode preserved, boolean truncatedLegacy) {

        JsonNode causes = preserved.get("causes");
        JsonNode frames = preserved.get("frames");
        if (!safe.has("exception")) {
            return endpoint(safe);
        }
        if (causes.isEmpty() || !TriageEvidence.string(safe.get("exception"), "type")
                .equals(TriageEvidence.string(causes.get(0), "type"))) {
            return false;
        }
        boolean application = false;
        boolean message = false;
        for (JsonNode frame : frames) {
            application |= evidence.applicationFrame(frame);
        }
        for (JsonNode cause : causes) {
            String text = TriageEvidence.string(cause, "message");
            message |= !text.isBlank() && !text.equals("***");
        }
        return application || endpoint(safe) || (!truncatedLegacy && (!frames.isEmpty() || message));
    }

    private boolean endpoint(JsonNode safe) {

        JsonNode request = safe.get("requestContext");
        JsonNode status = safe.get("httpStatus");
        return request != null && request.isObject() && status != null && status.isIntegralNumber()
                && status.canConvertToInt() && status.intValue() >= 500 && status.intValue() <= 599
                && Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
                    .contains(TriageEvidence.string(request, "method"))
                && routes.contains(TriageEvidence.string(request, "route"));
    }

    private void selectLogs(JsonNode safe, ArrayNode output, ObjectNode context) {

        JsonNode logs = safe.get("precedingLogs");
        if (logs == null || !logs.isArray()) {
            return;
        }
        Instant occurredAt;
        try {
            occurredAt = Instant.parse(TriageEvidence.string(safe, "occurredAt"));
        } catch (java.time.DateTimeException exception) {
            context.put("truncated", true);
            return;
        }
        for (JsonNode log : logs) {
            Instant time;
            try {
                time = Instant.parse(TriageEvidence.string(log, "timestamp"));
            } catch (java.time.DateTimeException exception) {
                context.put("truncated", true);
                continue;
            }
            if (time.isAfter(occurredAt) || time.isBefore(occurredAt.minusSeconds(60))
                    || output.size() == MAX_LOGS) {
                context.put("truncated", true);
                continue;
            }
            String message = TriageEvidence.string(log, "message");
            String limited = WebhookPayload.limit(message, 512);
            if (!message.equals(limited)) {
                context.put("truncated", true);
            }
            output.add(mapper.createObjectNode().put("timestamp", time.toString())
                    .put("level", TriageEvidence.string(log, "level")).put("message", limited));
        }
    }

    private Selection failed(Reason reason) {

        return new Selection(null, reason, 0, 0);
    }

    private static String limitBytes(String text, int maximum) {

        int end = 0;
        int bytes = 0;
        while (end < text.length()) {
            int point = text.codePointAt(end);
            int width = point <= 0x7f ? 1 : point <= 0x7ff ? 2 : point <= 0xffff ? 3 : 4;
            if (bytes + width > maximum) {
                break;
            }
            bytes += width;
            end += Character.charCount(point);
        }
        return text.substring(0, end);
    }

    record Limits(int bytes, int inputTokens, int outputTokens) {

        Limits {

            if (bytes < 1 || bytes > 16384 || inputTokens < 1 || inputTokens > 4096
                    || outputTokens < 1 || outputTokens > 1024) {
                throw new IllegalArgumentException("Invalid analysis context boundary");
            }
        }

        Limits() {

            this(16384, 4096, 1024);
        }
    }

    record GuideRef(String guideId, String revision, String sectionId) {

        GuideRef {

            for (String value : List.of(guideId, revision, sectionId)) {
                if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                    throw new IllegalArgumentException("Only registered logical guide references are allowed");
                }
            }
        }
    }

    enum Reason {
        CONTEXT_UNAVAILABLE,
        CONTEXT_BUDGET_UNAVAILABLE,
        CONTEXT_LIMIT_EXCEEDED
    }

    record Selection(String contextJson, Reason fallbackReason, int inputTokens, int outputTokens) {

        boolean ready() {

            return fallbackReason == null;
        }
    }
}

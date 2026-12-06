package io.aegistriage.triage.web;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

// 접수 절단 전 핵심 근거 보존. fp1 해시와 원인/프레임 판독 기준 공유.
final class TriageEvidence {

    static final String FIELD = "_triageEvidence";
    static final String VERSION = "ctx1";
    static final int MAX_BYTES = 8192;
    private static final int MAX_CAUSES = 8;
    private static final int MAX_FRAMES = 3;
    private final FingerprintV1 fingerprints;
    private final SensitiveDataMasker masker = new SensitiveDataMasker();
    private final JsonMapper mapper = JsonMapper.builder().build();

    TriageEvidence(FingerprintV1 fingerprints) {

        this.fingerprints = Objects.requireNonNull(fingerprints);
    }

    ObjectNode preserve(JsonNode validatedBeforeTrimming, String knownKey) {

        if (mapper.writeValueAsBytes(validatedBeforeTrimming).length > WebhookPayload.MAX_BODY_BYTES) {
            throw new IllegalArgumentException("Evidence input exceeds the intake boundary");
        }
        JsonNode safe = masker.maskTree(validatedBeforeTrimming, Objects.requireNonNull(knownKey));
        ObjectNode result = mapper.createObjectNode().put("version", VERSION).put("truncated", false);
        ArrayNode causeNodes = result.putArray("causes");
        ArrayNode frameNodes = result.putArray("frames");
        JsonNode exception = safe.get("exception");
        if (exception == null) {
            return result;
        }
        String type = string(exception, "type");
        if (!className(type)) {
            throw new IllegalArgumentException("A validated exception class is required");
        }
        List<Cause> causes = new ArrayList<>();
        causes.add(new Cause(type, ""));
        if (!parse(string(exception, "message"), "message", 0, causes, result)) {
            return unavailable();
        }
        JsonNode stack = exception.get("stackTrace");
        if (stack != null) {
            if (!stack.isArray()) {
                throw new IllegalArgumentException("A validated stack array is required");
            }
            int depth = 0;
            for (int index = 0; index < stack.size(); index++) {
                JsonNode line = stack.get(index);
                if (!line.isTextual()) {
                    throw new IllegalArgumentException("A validated stack line is required");
                }
                depth = parseLines(line.stringValue(), "stackTrace", index, depth, causes, result);
                if (depth < 0) {
                    return unavailable();
                }
            }
        }
        for (Cause cause : causes) {
            causeNodes.add(mapper.createObjectNode().put("type", cause.type).put("message", cause.message));
        }
        List<String> seen = new ArrayList<>();
        for (int index = causes.size() - 1; index >= 0 && frameNodes.size() < MAX_FRAMES; index--) {
            Cause cause = causes.get(index);
            List<Frame> preferred = cause.frames.stream()
                    .filter(frame -> fingerprints.applicationFrame(frame.method())).toList();
            for (Frame frame : preferred.isEmpty() ? cause.frames : preferred) {
                if (frameNodes.size() == MAX_FRAMES) {
                    break;
                }
                String identity = cause.type + "#" + frame.method();
                if (!seen.contains(identity)) {
                    seen.add(identity);
                    frameNodes.add(mapper.createObjectNode().put("causeIndex", index)
                            .put("origin", frame.origin()).put("sourceIndex", frame.sourceIndex())
                            .put("lineIndex", frame.lineIndex()).put("method", frame.method())
                            .put("text", frame.text()));
                }
            }
        }
        // MySQL JSON 표시의 구분 공백도 포함한 보수적 예산.
        if (storageBytes(result) > MAX_BYTES) {
            return unavailable();
        }
        return result;
    }

    ObjectNode unavailable() {

        return mapper.createObjectNode().put("version", VERSION).put("unavailable", true)
                .put("reasonCode", "CONTEXT_UNAVAILABLE");
    }

    boolean applicationFrame(JsonNode frame) {

        return fingerprints.applicationFrame(string(frame, "method"));
    }

    boolean valid(JsonNode evidence) {

        if (!evidence.isObject() || !VERSION.equals(string(evidence, "version"))
                || !fields(evidence, Set.of("version", "truncated", "causes", "frames"))
                || !evidence.path("truncated").isBoolean() || storageBytes(evidence) > MAX_BYTES) {
            return false;
        }
        JsonNode causes = evidence.get("causes");
        JsonNode frames = evidence.get("frames");
        if (causes == null || !causes.isArray() || causes.size() > MAX_CAUSES
                || frames == null || !frames.isArray() || frames.size() > MAX_FRAMES) {
            return false;
        }
        for (JsonNode cause : causes) {
            if (!fields(cause, Set.of("type", "message"))
                    || !className(string(cause, "type")) || !bounded(cause, "message", 512)) {
                return false;
            }
        }
        for (JsonNode frame : frames) {
            if (!fields(frame, Set.of("causeIndex", "origin", "sourceIndex", "lineIndex", "method", "text"))
                    || !frame.path("causeIndex").canConvertToInt()
                    || !frame.path("causeIndex").isIntegralNumber() || frame.path("causeIndex").intValue() < 0
                    || frame.path("causeIndex").intValue() >= causes.size()
                    || !List.of("message", "stackTrace").contains(string(frame, "origin"))
                    || !frame.path("sourceIndex").isIntegralNumber() || !frame.path("sourceIndex").canConvertToInt()
                    || frame.path("sourceIndex").intValue() < 0
                    || !frame.path("lineIndex").isIntegralNumber() || !frame.path("lineIndex").canConvertToInt()
                    || frame.path("lineIndex").intValue() < 0
                    || !bounded(frame, "text", 512)
                    || !string(frame, "method").equals(FingerprintV1.frameMethod(string(frame, "text")))) {
                return false;
            }
        }
        return true;
    }

    private boolean parse(String text, String origin, int sourceIndex, List<Cause> causes, ObjectNode result) {

        return parseLines(text, origin, sourceIndex, 0, causes, result) >= 0;
    }

    private int parseLines(String text, String origin, int sourceIndex, int depth,
            List<Cause> causes, ObjectNode result) {

        int lineIndex = 0;
        for (String line : text.lines().toList()) {
            Cause current = causes.get(depth);
            Matcher header = FingerprintV1.CAUSE.matcher(line);
            if (header.find()) {
                if (current.message.isEmpty()) {
                    current.message = shorten(line.substring(0, header.start()).strip(), result);
                }
                depth++;
                if (depth >= MAX_CAUSES) {
                    return -1;
                }
                String message = header.group(2) == null ? "" : header.group(2);
                if (depth == causes.size()) {
                    causes.add(new Cause(header.group(1), shorten(message, result)));
                } else if (!causes.get(depth).type.equals(header.group(1))
                        || !causes.get(depth).message.equals(shorten(message, result))) {
                    return -1;
                }
            } else {
                String method = FingerprintV1.frameMethod(line);
                if (method != null) {
                    List<Frame> frames = current.frames;
                    boolean application = fingerprints.applicationFrame(method);
                    long sameKind = frames.stream()
                            .filter(frame -> fingerprints.applicationFrame(frame.method()) == application).count();
                    if (sameKind < MAX_FRAMES && frames.stream().noneMatch(frame -> frame.method().equals(method))) {
                        frames.add(new Frame(method, shorten(line.strip(), result), origin, sourceIndex, lineIndex));
                    }
                } else if (current.message.isEmpty() && !line.isBlank()) {
                    String message = line.strip();
                    if (message.startsWith(current.type + ":")) {
                        message = message.substring(current.type.length() + 1).strip();
                    } else if (message.equals(current.type)) {
                        message = "";
                    }
                    current.message = shorten(message, result);
                }
            }
            lineIndex++;
        }
        return depth;
    }

    private static String shorten(String text, ObjectNode result) {

        String shortened = WebhookPayload.limit(text, 512);
        if (!shortened.equals(text)) {
            result.put("truncated", true);
        }
        return shortened;
    }

    private static boolean bounded(JsonNode node, String field, int maximum) {

        JsonNode value = node.get(field);
        return value != null && value.isTextual() && value.stringValue().codePointCount(
                0, value.stringValue().length()) <= maximum;
    }

    private static boolean fields(JsonNode node, Set<String> allowed) {

        return node.isObject() && node.properties().stream().allMatch(entry -> allowed.contains(entry.getKey()));
    }

    static String string(JsonNode node, String field) {

        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.stringValue() : "";
    }

    private static boolean className(String value) {

        return value.length() <= 256 && value.matches("[A-Za-z_$][A-Za-z0-9_.$]*");
    }

    static long storageBytes(JsonNode node) {

        return node.toString().getBytes(StandardCharsets.UTF_8).length + WebhookPayload.formattingReserve(node);
    }

    private static final class Cause {

        private final String type;
        private String message;
        private final List<Frame> frames = new ArrayList<>();

        private Cause(String type, String message) {

            this.type = type;
            this.message = message;
        }
    }

    private record Frame(String method, String text, String origin, int sourceIndex, int lineIndex) {
    }
}

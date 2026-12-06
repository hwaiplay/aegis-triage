package io.aegistriage.triage.web;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
@Profile("db")
final class FingerprintV1 {

    static final String VERSION = "fp1";
    private static final int MAX_FRAMES = 3;
    static final Pattern CAUSE = Pattern.compile(
            "Caused by:\\s*([A-Za-z_$][A-Za-z0-9_.$]*)(?:\\s*:\\s*(.*))?");
    private static final Pattern FRAME = Pattern.compile("\\bat\\s+([^\\s()]+)\\([^()\\r\\n]*\\)");
    private static final Pattern TIME = Pattern.compile(
            "\\b\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?\\b");
    private static final Pattern UUID = Pattern.compile(
            "(?i)(?<![a-z0-9])[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}(?![a-z0-9])");
    private static final Pattern TRACE = Pattern.compile("(?i)(?<![a-z0-9])[a-f0-9]{32}(?![a-z0-9])");
    private static final Pattern ADDRESS = Pattern.compile("(?i)@[a-f0-9]+\\b|\\b0x[a-f0-9]+\\b");
    private static final Pattern QUERY = Pattern.compile("([?&])([^=&#\\s]+)=([^&#\\s\"\\x27,;<>}\\]]*)");
    private static final Pattern LABELED_ID = Pattern.compile(
            "(?i)\\b((?:request|trace|span|correlation|order|user|event|customer|transaction)[-_ ]?id|id)"
                    + "[\"\\x27]?\\s*[:=]\\s*[\"']?[^\\s,;\"'&]+[\"']?");
    private static final Pattern NUMBER = Pattern.compile("(?<![\\p{L}\\p{N}_])\\d+(?:\\.\\d+)?(?![\\p{L}\\p{N}_])");
    private static final Pattern FIXED_CODE = Pattern.compile(
            "(?i)(?:http(?:[-_ ]?status)?|status(?:[-_ ]?code)?|error[-_ ]?code|errno|sqlstate)"
                    + "[\"\\x27]?\\s*[:=]?\\s*[\"\\x27]?$");
    private final TriageFingerprintSettings settings;
    private final JsonMapper mapper = JsonMapper.builder().build();

    FingerprintV1(TriageFingerprintSettings settings) {

        this.settings = settings;
    }

    String hash(JsonNode masked) {

        ObjectNode basis = mapper.createObjectNode().put("version", VERSION);
        for (String field : List.of("source", "service", "environment", "httpStatus")) {
            if (masked.has(field)) {
                basis.set(field, masked.get(field));
            }
        }
        if (!masked.has("exception")) {
            basis.put("kind", "HTTP_5XX");
            addEndpoint(basis, masked);
        } else {
            basis.put("kind", "EXCEPTION");
            JsonNode exception = masked.get("exception");
            List<Cause> causes = new ArrayList<>();
            Cause root = new Cause(exception.get("type").stringValue());
            causes.add(root);
            List<String> lines = new ArrayList<>();
            if (exception.has("message")) {
                exception.get("message").stringValue().lines().forEach(lines::add);
            }
            parseCauses(lines, causes);
            lines.clear();
            if (exception.has("stackTrace")) {
                exception.get("stackTrace").forEach(line -> line.stringValue().lines().forEach(lines::add));
            }
            parseCauses(lines, causes);
            ArrayNode chain = mapper.createArrayNode();
            for (Cause cause : causes) {
                chain.add(mapper.createObjectNode().put("type", cause.type)
                        .put("message", String.join(" ", cause.messages)));
            }
            basis.set("causes", chain);
            ArrayNode frames = selectFrames(causes);
            basis.set("frames", frames);
            if (frames.isEmpty()) {
                addEndpoint(basis, masked);
            }
        }
        return TriageApiSettings.sha256(mapper.writeValueAsString(basis));
    }

    private void parseCauses(List<String> lines, List<Cause> causes) {

        Cause current = causes.getFirst();
        int depth = 0;
        for (String line : lines) {
            Matcher cause = CAUSE.matcher(line);
            if (cause.find()) {
                String prefix = line.substring(0, cause.start()).strip();
                if (!prefix.isEmpty()) {
                    current.messages.add(normalize(prefix));
                }
                String message = normalize(cause.group(2) == null ? "" : cause.group(2));
                depth++;
                if (depth < causes.size() && causes.get(depth).type.equals(cause.group(1))
                        && causes.get(depth).messages.contains(message)) {
                    current = causes.get(depth);
                } else {
                    current = new Cause(cause.group(1));
                    causes.add(current);
                    current.messages.add(message);
                }
                continue;
            }
            String call = frameMethod(line);
            if (FRAME.matcher(line).find()) {
                if (call != null) {
                    current.frames.add(call);
                }
            } else if (!line.strip().matches("\\.\\.\\. \\d+ (?:more|common frames omitted)")) {
                String text = line.strip();
                if (text.equals(current.type)) {
                    text = "";
                } else if (text.startsWith(current.type + ":")) {
                    text = text.substring(current.type.length() + 1);
                }
                text = normalize(text);
                if (!text.isEmpty()) {
                    current.messages.add(text);
                }
            }
        }
    }

    private ArrayNode selectFrames(List<Cause> causes) {

        ArrayNode result = mapper.createArrayNode();
        List<String> selected = new ArrayList<>();
        // 가장 안쪽 원인의 위치부터 선택하되, 전체 체인에서 최대 3개만 사용.
        for (int index = causes.size() - 1; index >= 0 && result.size() < MAX_FRAMES; index--) {
            Cause cause = causes.get(index);
            List<String> preferred = cause.frames.stream().filter(this::applicationFrame).toList();
            List<String> candidates = preferred.isEmpty() ? cause.frames : preferred;
            for (String frame : candidates) {
                String identity = cause.type + "#" + frame;
                if (result.size() == MAX_FRAMES) {
                    break;
                }
                if (!selected.contains(identity)) {
                    selected.add(identity);
                    result.add(mapper.createObjectNode().put("cause", cause.type).put("method", frame));
                }
            }
        }
        return result;
    }

    boolean applicationFrame(String frame) {

        return settings.applicationPackages().stream().anyMatch(prefix -> frame.startsWith(prefix + "."));
    }

    static String frameMethod(String line) {

        Matcher frame = FRAME.matcher(line);
        if (!frame.find()) {
            return null;
        }
        String call = frame.group(1).replaceAll("/0x[a-fA-F0-9]+", "");
        call = call.substring(call.lastIndexOf('/') + 1);
        call = call.replaceAll("\\$\\$Lambda\\$\\d+", "\\$\\$Lambda\\$<id>")
                .replaceAll("\\$\\$SpringCGLIB\\$\\$\\d+", "\\$\\$SpringCGLIB\\$\\$<id>");
        return call.matches("[A-Za-z_$][A-Za-z0-9_.$<>]*\\.[A-Za-z_$<>][A-Za-z0-9_$<>]*") ? call : null;
    }

    private void addEndpoint(ObjectNode basis, JsonNode masked) {

        JsonNode context = masked.get("requestContext");
        if (context != null) {
            for (String field : List.of("method", "route")) {
                if (context.has(field)) {
                    basis.set(field, context.get(field));
                }
            }
        }
    }

    private String normalize(String value) {

        String result = TIME.matcher(value).replaceAll("<time>");
        result = UUID.matcher(result).replaceAll("<id>");
        result = TRACE.matcher(result).replaceAll("<id>");
        result = ADDRESS.matcher(result).replaceAll("<address>");
        result = QUERY.matcher(result).replaceAll("$1$2=<query>");
        Matcher ids = LABELED_ID.matcher(result);
        StringBuilder buffer = new StringBuilder();
        while (ids.find()) {
            String label = ids.group(1).replaceAll("[-_ ]", "").toLowerCase(Locale.ROOT);
            ids.appendReplacement(buffer, Matcher.quoteReplacement(label + "=<id>"));
        }
        ids.appendTail(buffer);
        result = buffer.toString().replaceAll("(?<=\\.java):\\d+", ":<line>");
        Matcher numbers = NUMBER.matcher(result);
        buffer = new StringBuilder();
        while (numbers.find()) {
            String prefix = result.substring(Math.max(0, numbers.start() - 40), numbers.start());
            numbers.appendReplacement(buffer, Matcher.quoteReplacement(
                    FIXED_CODE.matcher(prefix).find() ? numbers.group() : "<number>"));
        }
        numbers.appendTail(buffer);
        return buffer.toString().replaceAll("\\s+", " ").strip();
    }

    private static final class Cause {

        private final String type;
        private final LinkedHashSet<String> messages = new LinkedHashSet<>();
        private final List<String> frames = new ArrayList<>();

        private Cause(String type) {

            this.type = type;
        }
    }
}

package io.aegistriage.triage.web;

import io.aegistriage.triage.EventIdOrigin;
import io.aegistriage.triage.TriageEventType;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
@Profile("db")
final class WebhookPayload {

    static final int MAX_BODY_BYTES = 262144;
    private static final Set<String> ROOT_FIELDS = Set.of("source", "sourceEventId", "eventType", "httpStatus",
            "service", "environment", "occurredAt", "exception", "requestContext", "precedingLogs", "metadata");
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL");
    private final JsonMapper mapper = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(10).build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(tools.jackson.databind.cfg.JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private final SensitiveDataMasker masker = new SensitiveDataMasker();
    private final TriageApiSettings settings;
    private final Validator validator;
    private final TriageInputLimits limits;
    private final FingerprintV1 fingerprints;
    private final TriageEvidence evidence;

    WebhookPayload(TriageApiSettings settings, TriageInputLimits limits, Validator validator,
            FingerprintV1 fingerprints) {

        this.settings = settings;
        this.validator = validator;
        this.limits = limits;
        this.fingerprints = fingerprints;
        this.evidence = new TriageEvidence(fingerprints);
    }

    Prepared parse(byte[] bytes, String idempotencyKey, TriageAccessFilter.Credentials credentials) {

        if (bytes.length > limits.bodySize().toBytes()) {
            throw new ApiFailure(ApiFailure.Reason.TOO_LARGE);
        }
        ObjectNode root = read(bytes);
        fields(root, ROOT_FIELDS);
        validateUnicode(root);
        String source = text(root, "source", true);
        String service = text(root, "service", true);
        String environment = text(root, "environment", true);
        ApiFailure.require(validator.validate(new Identity(source, service, environment)).isEmpty());
        if (!source.equals(credentials.sourceCode) || !service.equals(credentials.serviceName)
                || !environment.equals(credentials.environmentCode)) {
            throw new ApiFailure(ApiFailure.Reason.UNAUTHORIZED);
        }
        String type = text(root, "eventType", true);
        if (!Set.of("UNHANDLED_EXCEPTION", "HTTP_5XX").contains(type)) {
            throw new ApiFailure(ApiFailure.Reason.OUT_OF_SCOPE);
        }
        TriageEventType eventType = TriageEventType.valueOf(type);
        String httpStatus = null;
        if (root.has("httpStatus")) {
            JsonNode status = root.get("httpStatus");
            ApiFailure.require(status.isIntegralNumber() && status.canConvertToInt());
            if (status.intValue() < 500 || status.intValue() > 599) {
                throw new ApiFailure(ApiFailure.Reason.OUT_OF_SCOPE);
            }
            httpStatus = Integer.toString(status.intValue());
        }
        ApiFailure.require(eventType != TriageEventType.HTTP_5XX || httpStatus != null);
        Instant occurredAt = time(text(root, "occurredAt", true));
        root.put("occurredAt", occurredAt.toString());
        String sourceEventId = eventId(text(root, "sourceEventId", false), credentials.rawKey);
        String requestId = null;
        if (root.has("requestContext")) {
            ObjectNode context = object(root.get("requestContext"));
            fields(context, Set.of("requestId", "traceId", "method", "route"));
            requestId = eventId(text(context, "requestId", false), credentials.rawKey);
            if (context.has("traceId")) {
                ApiFailure.require(text(context, "traceId", true).matches("[a-f0-9]{32}"));
            }
            if (context.has("method")) {
                ApiFailure.require(METHODS.contains(text(context, "method", true)));
            }
            if (context.has("route")) {
                String route = text(context, "route", true);
                ApiFailure.require(settings.allowsRoute(route));
            }
        }
        if (!root.has("exception")) {
            ApiFailure.require(eventType == TriageEventType.HTTP_5XX && root.has("requestContext")
                    && root.get("requestContext").has("method") && root.get("requestContext").has("route"));
        } else {
            ObjectNode exception = object(root.get("exception"));
            fields(exception, Set.of("type", "message", "stackTrace"));
            String className = text(exception, "type", true);
            ApiFailure.require(className.length() <= 256
                    && className.matches("[A-Za-z_$][A-Za-z0-9_.$]*")
                    && masker.mask(className, credentials.rawKey).equals(className));
            text(exception, "message", false);
            ApiFailure.require(eventType != TriageEventType.UNHANDLED_EXCEPTION || exception.has("stackTrace"));
            if (exception.has("stackTrace")) {
                ApiFailure.require(exception.get("stackTrace").isArray() && !exception.get("stackTrace").isEmpty());
                exception.get("stackTrace").forEach(line -> ApiFailure.require(line.isTextual()
                        && !line.stringValue().isBlank()));
            }
        }
        if (root.has("precedingLogs")) {
            ApiFailure.require(root.get("precedingLogs").isArray());
            root.get("precedingLogs").forEach(log -> {
                fields(object(log), Set.of("timestamp", "level", "message"));
                time(text(log, "timestamp", true));
                ApiFailure.require(LEVELS.contains(text(log, "level", true)));
                text(log, "message", true);
            });
        }
        if (root.has("metadata")) {
            ApiFailure.require(root.get("metadata").isObject());
            validateMetadata(root.get("metadata"), new int[] {0});
        }
        String transportId = eventId(idempotencyKey, credentials.rawKey);
        EventIdOrigin origin = sourceEventId != null ? EventIdOrigin.SOURCE
                : requestId != null ? EventIdOrigin.REQUEST
                : transportId != null ? EventIdOrigin.IDEMPOTENCY : EventIdOrigin.SERVER;
        String normalizedId = sourceEventId != null ? sourceEventId
                : requestId != null ? requestId : transportId != null ? transportId : UUID.randomUUID().toString();
        ObjectNode meaningful = root.deepCopy();
        meaningful.remove("sourceEventId");
        Map<String, String> digests = digests(canonical(meaningful));
        ObjectNode safe = (ObjectNode) masker.maskTree(root, credentials.rawKey);
        safe.remove("sourceEventId");
        String fingerprint = fingerprints.hash(safe);
        ObjectNode minimal = safe.deepCopy();
        minimal.remove(List.of("precedingLogs", "metadata", "requestContext"));
        if (minimal.has("exception")) {
            ((ObjectNode) minimal.get("exception")).remove(List.of("message", "stackTrace"));
        }
        ObjectNode preserved;
        try {
            preserved = evidence.preserve(safe, credentials.rawKey);
        } catch (IllegalArgumentException exception) {
            preserved = evidence.unavailable();
        }
        if (!evidence.valid(preserved)) {
            preserved = evidence.unavailable();
        }
        safe.set(TriageEvidence.FIELD, preserved);
        boolean[] truncated = {preserved.path("truncated").asBoolean(false)
                || preserved.path("unavailable").asBoolean(false)};
        trimDiagnostics(safe, occurredAt, truncated);
        String stored = fitStorage(safe, truncated);
        return new Prepared(source, service, environment, normalizedId, origin, eventType, httpStatus,
                occurredAt, stored, truncated[0], digests, settings.activeHashVersion(),
                fingerprint, mapper.writeValueAsString(minimal));
    }

    JsonNode safeStored(String json) {

        JsonNode safe = masker.maskTree(mapper.readTree(json), "");
        if (safe.isObject()) {
            ((ObjectNode) safe).remove(TriageEvidence.FIELD);
        }
        return safe;
    }

    private ObjectNode read(byte[] bytes) {

        try {
            String utf8 = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            return object(mapper.readTree(utf8));
        } catch (JacksonException | CharacterCodingException exception) {
            throw new ApiFailure(ApiFailure.Reason.INVALID);
        }
    }

    private void validateUnicode(JsonNode node) {

        if (node.isTextual()) {
            unicode(node.stringValue());
        } else if (node.isObject()) {
            node.properties().forEach(entry -> {
                unicode(entry.getKey());
                validateUnicode(entry.getValue());
            });
        } else if (node.isArray()) {
            node.forEach(this::validateUnicode);
        }
    }

    private void unicode(String value) {

        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (Character.isHighSurrogate(current)) {
                ApiFailure.require(index + 1 < value.length() && Character.isLowSurrogate(value.charAt(index + 1)));
                index++;
            } else {
                ApiFailure.require(!Character.isLowSurrogate(current));
            }
        }
    }

    private String eventId(String value, String knownKey) {

        if (value != null) {
            ApiFailure.require(value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
                    && masker.mask(value, knownKey).equals(value));
        }
        return value;
    }

    private String text(JsonNode node, String field, boolean required) {

        JsonNode value = node.get(field);
        if (value == null) {
            ApiFailure.require(!required);
            return null;
        }
        ApiFailure.require(value.isTextual() && !value.stringValue().isBlank());
        return value.stringValue();
    }

    private ObjectNode object(JsonNode node) {

        ApiFailure.require(node != null && node.isObject());
        return (ObjectNode) node;
    }

    private void fields(ObjectNode node, Set<String> allowed) {

        ApiFailure.require(node.properties().stream().allMatch(entry -> allowed.contains(entry.getKey())));
    }

    private Instant time(String value) {

        ApiFailure.require(value.length() <= 40);
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException exception) {
            throw new ApiFailure(ApiFailure.Reason.INVALID);
        }
    }

    private void validateMetadata(JsonNode node, int[] nodes) {

        ApiFailure.require(++nodes[0] <= 256);
        if (node.isObject()) {
            node.properties().forEach(entry -> {
                ApiFailure.require(entry.getKey().matches("[A-Za-z][A-Za-z0-9_-]{0,63}"));
                validateMetadata(entry.getValue(), nodes);
            });
        } else if (node.isArray()) {
            node.forEach(value -> validateMetadata(value, nodes));
        } else if (node.isNumber()) {
            ApiFailure.require(node.isIntegralNumber() ? node.canConvertToLong()
                    : Double.isFinite(node.decimalValue().doubleValue())
                        && BigDecimal.valueOf(node.decimalValue().doubleValue()).compareTo(node.decimalValue()) == 0);
        } else {
            ApiFailure.require(node.isValueNode());
        }
    }

    private Map<String, String> digests(JsonNode meaningful) {

        byte[] bytes = mapper.writeValueAsBytes(meaningful);
        Map<String, String> result = new HashMap<>();
        settings.payloadKeys().forEach((id, key) -> {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(HexFormat.of().parseHex(key), "HmacSHA256"));
                result.put("json1_" + id, HexFormat.of().formatHex(mac.doFinal(bytes)));
            } catch (GeneralSecurityException exception) {
                throw new IllegalStateException("HMAC-SHA-256 unavailable");
            }
        });
        return Map.copyOf(result);
    }

    private JsonNode canonical(JsonNode node) {

        if (node.isObject()) {
            ObjectNode result = mapper.createObjectNode();
            node.properties().stream().sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> result.set(entry.getKey(), canonical(entry.getValue())));
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = mapper.createArrayNode();
            node.forEach(value -> result.add(canonical(value)));
            return result;
        }
        return node;
    }

    private void trimDiagnostics(ObjectNode safe, Instant occurredAt, boolean[] truncated) {

        if (safe.has("exception")) {
            ObjectNode exception = (ObjectNode) safe.get("exception");
            shorten(exception, "message", limits.messageLength(), truncated);
            if (exception.has("stackTrace")) {
                ArrayNode stack = (ArrayNode) exception.get("stackTrace");
                while (stack.size() > limits.stackFrames()) {
                    stack.remove(stack.size() - 1);
                    truncated[0] = true;
                }
                for (int index = 0; index < stack.size(); index++) {
                    String line = stack.get(index).stringValue();
                    String shortLine = limit(line, limits.frameLength());
                    truncated[0] |= !shortLine.equals(line);
                    stack.set(index, mapper.getNodeFactory().stringNode(shortLine));
                }
            }
        }
        if (safe.has("precedingLogs")) {
            ArrayNode result = mapper.createArrayNode();
            for (JsonNode log : safe.get("precedingLogs")) {
                Instant timestamp = time(log.get("timestamp").stringValue());
                if (timestamp.isAfter(occurredAt) || timestamp.isBefore(occurredAt.minus(limits.logWindow()))
                        || result.size() >= limits.logCount()) {
                    truncated[0] = true;
                    continue;
                }
                ((ObjectNode) log).put("timestamp", timestamp.toString());
                shorten((ObjectNode) log, "message", limits.logLength(), truncated);
                result.add(log);
            }
            safe.set("precedingLogs", result);
        }
        if (safe.has("metadata")) {
            trimMetadata(safe.get("metadata"), truncated);
            if (storageBytes(safe.get("metadata")) > 8192) {
                safe.remove("metadata");
                truncated[0] = true;
            }
        }
    }

    private void trimMetadata(JsonNode node, boolean[] truncated) {

        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            var entries = new java.util.ArrayList<>(object.properties());
            for (int index = 0; index < entries.size(); index++) {
                var entry = entries.get(index);
                if (index >= 32) {
                    object.remove(entry.getKey());
                    truncated[0] = true;
                } else if (entry.getValue().isTextual()) {
                    shorten(object, entry.getKey(), 1024, truncated);
                } else {
                    trimMetadata(entry.getValue(), truncated);
                }
            }
        } else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            while (array.size() > 20) {
                array.remove(array.size() - 1);
                truncated[0] = true;
            }
            for (int index = 0; index < array.size(); index++) {
                JsonNode value = array.get(index);
                if (value.isTextual()) {
                    String limited = limit(value.stringValue(), 1024);
                    truncated[0] |= !limited.equals(value.stringValue());
                    array.set(index, mapper.getNodeFactory().stringNode(limited));
                } else {
                    trimMetadata(value, truncated);
                }
            }
        }
    }

    private long storageBytes(JsonNode node) {

        // MySQL renders JSON with separator spaces; reserve those bytes before enforcing the UTF-8 budget.
        return mapper.writeValueAsBytes(node).length + formattingReserve(node);
    }

    static long formattingReserve(JsonNode node) {

        if (node.isObject()) {
            return node.properties().stream().mapToLong(entry -> 2 + formattingReserve(entry.getValue())).sum();
        }
        if (node.isArray()) {
            long bytes = node.size();
            for (JsonNode value : node) {
                bytes += formattingReserve(value);
            }
            return bytes;
        }
        return node.isFloatingPointNumber() ? 2 : 0;
    }

    private String fitStorage(ObjectNode safe, boolean[] truncated) {

        while (storageBytes(safe) > limits.storedSize().toBytes()) {
            truncated[0] = true;
            ArrayNode logs = (ArrayNode) safe.get("precedingLogs");
            ObjectNode exception = (ObjectNode) safe.get("exception");
            ArrayNode stack = exception == null ? null : (ArrayNode) exception.get("stackTrace");
            if (logs != null && !logs.isEmpty()) {
                logs.remove(logs.size() - 1);
            } else if (safe.has("metadata")) {
                safe.remove("metadata");
            } else if (stack != null && stack.size() > 1) {
                stack.remove(stack.size() - 1);
            } else if (exception != null && exception.has("message")
                    && !exception.get("message").stringValue().isEmpty()) {
                String message = exception.get("message").stringValue();
                exception.put("message", limit(message, message.codePointCount(0, message.length()) / 2));
            } else if (!safe.get(TriageEvidence.FIELD).path("unavailable").asBoolean(false)) {
                safe.set(TriageEvidence.FIELD, evidence.unavailable());
            } else if (exception != null && exception.has("stackTrace")) {
                exception.remove("stackTrace");
            } else if (safe.has("precedingLogs")) {
                safe.remove("precedingLogs");
            } else if (exception != null && exception.has("message")) {
                exception.remove("message");
            } else if (safe.has("requestContext")) {
                safe.remove("requestContext");
            } else {
                throw new ApiFailure(ApiFailure.Reason.INVALID);
            }
        }
        return mapper.writeValueAsString(safe);
    }

    private void shorten(ObjectNode node, String field, int max, boolean[] truncated) {

        if (node.has(field)) {
            String original = node.get(field).stringValue();
            String shortened = limit(original, max);
            truncated[0] |= !original.equals(shortened);
            node.put(field, shortened);
        }
    }

    static String limit(String value, int codePoints) {

        return value.codePointCount(0, value.length()) <= codePoints
                ? value : value.substring(0, value.offsetByCodePoints(0, codePoints));
    }

    private record Identity(
            @NotBlank @Size(max = 32) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_.-]*") String source,
            @NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_.-]*") String service,
            @NotBlank @Size(max = 16) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_.-]*") String environment) {
    }

    record Prepared(String source, String service, String environment, String sourceEventId,
            EventIdOrigin origin, TriageEventType eventType, String httpStatus, Instant occurredAt,
            String sanitizedJson, boolean truncated, Map<String, String> digests, String hashVersion,
            String fingerprint, String duplicateJson) {
    }
}

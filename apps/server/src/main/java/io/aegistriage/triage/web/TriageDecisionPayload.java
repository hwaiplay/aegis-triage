package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageDecisionPersistence.Command;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("db")
final class TriageDecisionPayload {

    static final int MAX_BYTES = 8192;
    private final TriageApiSettings api;
    private final TriageDecisionSettings settings;
    private final JsonMapper json = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(2)
                        .maxStringLength(8192).maxNumberLength(20).build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    TriageDecisionPayload(TriageApiSettings api, TriageDecisionSettings settings) {

        this.api = api;
        this.settings = settings;
    }

    Command parse(byte[] bytes, String idempotencyKey, long eventId, boolean approve, String operatorToken) {

        if (bytes.length > MAX_BYTES) {
            throw new ApiFailure(ApiFailure.Reason.TOO_LARGE);
        }
        ApiFailure.require(idempotencyKey != null && idempotencyKey.matches("[A-Za-z0-9._:-]{1,128}"));
        try {
            String body = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode input = json.readTree(body);
            Set<String> fields = Set.of("expectedVersion", "analysisVersion", "actionId", "reason");
            ApiFailure.require(input != null && input.isObject() && input.size() == 4
                    && input.propertyNames().stream().allMatch(fields::contains));
            long expected = number(input.get("expectedVersion"), 0);
            long analysis = number(input.get("analysisVersion"), 1);
            long action = number(input.get("actionId"), 1);
            JsonNode reason = input.get("reason");
            ApiFailure.require(reason != null && reason.isTextual()
                    && StandardCharsets.UTF_8.newEncoder().canEncode(reason.stringValue())
                    && !reason.stringValue().isBlank()
                    && reason.stringValue().codePointCount(0, reason.stringValue().length()) <= 1024);
            String decision = approve ? "APPROVED" : "REJECTED";
            var canonical = json.createObjectNode().put("domain", "triage-decision-v1")
                    .put("actor", settings.operatorId()).put("eventId", eventId).put("decision", decision)
                    .put("path", "/api/v1/triage/events/" + eventId + (approve ? "/approvals" : "/rejections"));
            canonical.putObject("body").put("expectedVersion", expected).put("analysisVersion", analysis)
                    .put("actionId", action).put("reason", reason.stringValue());
            byte[] rawCanonical = json.writeValueAsBytes(canonical);
            Map<String, String> hashes = new HashMap<>();
            for (var key : api.payloadKeys().entrySet()) {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(HexFormat.of().parseHex(key.getValue()), "HmacSHA256"));
                hashes.put("decision1_" + key.getKey(), HexFormat.of().formatHex(mac.doFinal(rawCanonical)));
            }
            String masked = new SensitiveDataMasker().mask(reason.stringValue(), operatorToken);
            ApiFailure.require(!masked.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(masked)
                    && masked.codePointCount(0, masked.length()) <= 1024);
            return new Command(eventId, decision, expected, analysis, action, masked,
                    TriageApiSettings.sha256(idempotencyKey), api.activeHashVersion().replace("json1_", "decision1_"),
                    hashes);
        } catch (ApiFailure exception) {
            throw exception;
        } catch (CharacterCodingException | tools.jackson.core.JacksonException exception) {
            throw new ApiFailure(ApiFailure.Reason.INVALID);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("DECISION_HMAC_UNAVAILABLE");
        }
    }

    private long number(JsonNode value, long minimum) {

        ApiFailure.require(value != null && value.isIntegralNumber() && value.canConvertToLong()
                && value.longValue() >= minimum);
        return value.longValue();
    }
}

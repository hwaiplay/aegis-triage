package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageApprovalPersistence.Proposal;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 당시 서버 등록 대상과 저장 근거를 재검증하고 변경 없는 제안만 고정. */
@Component
@Profile("db")
final class TriageApprovalSnapshot {

    private final JsonMapper json = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(10)
                        .maxStringLength(32768).maxNumberLength(128).build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(tools.jackson.databind.cfg.JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private final TriageEvidence evidence;

    TriageApprovalSnapshot(FingerprintV1 fingerprints) {

        evidence = new TriageEvidence(fingerprints);
    }

    Proposal prepare(Candidate candidate, String knownKey) {

        try {
            JsonNode config = read(candidate.configJson(), 32768);
            JsonNode targets = config.get("targets");
            if (targets == null || !targets.isArray() || targets.isEmpty() || targets.size() > 100) {
                throw new InvalidSnapshot();
            }
            Set<String> historical = new HashSet<>();
            for (JsonNode target : targets) {
                if (!target.isTextual() || !target.stringValue().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                        || !historical.add(target.stringValue())) {
                    throw new InvalidSnapshot();
                }
            }
            JsonNode result = read(candidate.resultJson(), 24576);
            TriageAnalysisOutput output = new TriageAnalysisOutput(evidence, historical);
            var validation = output.validateStored(json.writeValueAsBytes(result), candidate.contextJson());
            if (!validation.valid()) {
                throw new InvalidSnapshot();
            }
            JsonNode action = json.valueToTree(validation.analysis().suggestedAction());
            JsonNode masked = new SensitiveDataMasker().maskTree(action, knownKey);
            if (!action.equals(result.get("suggestedAction")) || !action.equals(masked)) {
                throw new InvalidSnapshot();
            }
            String fixed = canonical(action);
            return new Proposal(fixed, TriageApiSettings.sha256(fixed));
        } catch (InvalidSnapshot exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new InvalidSnapshot();
        }
    }

    JsonNode safeView(String snapshot, String hash, String knownKey) {

        try {
            JsonNode parsed = read(snapshot, 16384);
            String canonical = canonical(parsed);
            JsonNode masked = new SensitiveDataMasker().maskTree(parsed, knownKey);
            return parsed.equals(masked) && TriageApiSettings.sha256(canonical).equals(hash) ? masked : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private String canonical(JsonNode action) {

        if (!fields(action, Set.of("type", "targetRef", "parameters"))
                || !action.path("type").isTextual() || !action.path("type").stringValue().equals("CREATE_ISSUE")
                || !action.path("targetRef").isTextual()
                || !action.path("targetRef").stringValue().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new InvalidSnapshot();
        }
        JsonNode parameters = action.get("parameters");
        if (!fields(parameters, Set.of("title", "description"))
                || !text(parameters.get("title"), 256) || !text(parameters.get("description"), 2048)) {
            throw new InvalidSnapshot();
        }
        ObjectNode fixed = json.createObjectNode().put("type", "CREATE_ISSUE")
                .put("targetRef", action.get("targetRef").stringValue());
        fixed.putObject("parameters").put("title", parameters.get("title").stringValue())
                .put("description", parameters.get("description").stringValue());
        return json.writeValueAsString(fixed);
    }

    private JsonNode read(String value, int maximum) {

        if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
                || value.getBytes(StandardCharsets.UTF_8).length > maximum) {
            throw new InvalidSnapshot();
        }
        JsonNode result = json.readTree(value);
        if (result == null || !result.isObject()) {
            throw new InvalidSnapshot();
        }
        return result;
    }

    private boolean fields(JsonNode value, Set<String> fields) {

        return value != null && value.isObject() && value.size() == fields.size()
                && value.propertyNames().stream().allMatch(fields::contains);
    }

    private boolean text(JsonNode value, int maximum) {

        return value != null && value.isTextual() && !value.stringValue().isBlank()
                && StandardCharsets.UTF_8.newEncoder().canEncode(value.stringValue())
                && value.stringValue().codePointCount(0, value.stringValue().length()) <= maximum;
    }

    static final class InvalidSnapshot extends RuntimeException {

        private InvalidSnapshot() {

            super("STORED_ACTION_INVALID", null, false, false);
        }
    }
}

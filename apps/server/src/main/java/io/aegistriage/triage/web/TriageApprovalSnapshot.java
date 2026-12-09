package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageApprovalPersistence.Proposal;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import io.aegistriage.triage.TriageExecutionPersistence;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final TriageExecutionSettings execution;
    private final TriageExecutionPersistence registry;

    TriageApprovalSnapshot(FingerprintV1 fingerprints) {

        this(fingerprints, null, null);
    }

    @Autowired
    TriageApprovalSnapshot(FingerprintV1 fingerprints, TriageExecutionSettings execution,
            TriageExecutionPersistence registry) {

        evidence = new TriageEvidence(fingerprints);
        this.execution = execution;
        this.registry = registry;
    }

    Proposal prepareNew(Candidate candidate, String knownKey) {

        Proposal original = prepare(candidate, knownKey);
        if (execution == null || !execution.configured()) {
            return original;
        }
        JsonNode action = read(original.snapshotJson(), 16384);
        var binding = execution.binding();
        if (!execution.targetRef().equals(action.path("targetRef").stringValue())) {
            return original;
        }
        if (!registry.register(execution.targetRef(), binding.provider(), binding.destinationId(),
                    binding.registryRevision())) {
            throw new InvalidSnapshot();
        }
        ObjectNode bound = (ObjectNode) action;
        if (!new SensitiveDataMasker().mask(original.snapshotJson(), execution.token())
                .equals(original.snapshotJson())) {
            throw new InvalidSnapshot();
        }
        if (reviewOnly(action)) {
            return original;
        }
        if (!GitHubIssues.safeText(bound.path("parameters").path("title").asText(), 256, execution.token())
                || !GitHubIssues.safeText(bound.path("parameters").path("description").asText(),
                    2048, execution.token())) {
            throw new InvalidSnapshot();
        }
        bound.put("snapshotVersion", "2");
        bound.putObject("binding").put("provider", binding.provider()).put("destinationId", binding.destinationId())
                .put("registryRevision", binding.registryRevision());
        String fixed = canonical(bound);
        if (!new SensitiveDataMasker().mask(fixed, execution.token()).equals(fixed)) {
            throw new InvalidSnapshot();
        }
        return new Proposal(fixed, TriageApiSettings.sha256(fixed));
    }

    boolean reviewOnly(JsonNode action) {

        return action != null && !action.has("snapshotVersion")
                && (!TriageActionText.safeCharacters(action.path("parameters").path("title").asText())
                    || !TriageActionText.safeCharacters(action.path("parameters").path("description").asText()));
    }

    boolean matches(Candidate candidate, String snapshot, String hash, String key) {

        JsonNode action = safeView(snapshot, hash, key);
        if (action == null) {
            return false;
        }
        ObjectNode logical = ((ObjectNode) action).deepCopy();
        logical.remove("snapshotVersion");
        logical.remove("binding");
        return prepare(candidate, key).hash().equals(TriageApiSettings.sha256(canonical(logical)));
    }

    boolean executable(JsonNode action) {

        return executable(action, bindingRegistered());
    }

    boolean bindingRegistered() {

        if (execution == null || !execution.configured()) {
            return false;
        }
        var binding = execution.binding();
        return registry.registered(execution.targetRef(), binding.provider(), binding.destinationId(),
                binding.registryRevision());
    }

    boolean executable(JsonNode action, boolean registered) {

        if (execution == null || !execution.configured() || action == null
                || !"2".equals(action.path("snapshotVersion").asText())
                || !execution.targetRef().equals(action.path("targetRef").asText())) {
            return false;
        }
        var binding = execution.binding();
        JsonNode stored = action.path("binding");
        return binding.provider().equals(stored.path("provider").asText())
                && binding.destinationId().equals(stored.path("destinationId").asText())
                && binding.registryRevision().equals(stored.path("registryRevision").asText()) && registered;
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
            if (execution != null) {
                masked = new SensitiveDataMasker().maskTree(masked, execution.token());
            }
            return parsed.equals(masked) && TriageApiSettings.sha256(canonical).equals(hash) ? masked : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private String canonical(JsonNode action) {

        boolean bound = action.has("snapshotVersion");
        if (!(bound ? fields(action, Set.of("type", "targetRef", "parameters", "snapshotVersion", "binding"))
                : fields(action, Set.of("type", "targetRef", "parameters")))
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
        if (bound) {
            JsonNode binding = action.get("binding");
            if (!action.path("snapshotVersion").isTextual() || !"2".equals(action.path("snapshotVersion").asText())
                    || !fields(binding, Set.of("provider", "destinationId", "registryRevision"))
                    || !"github".equals(binding.path("provider").asText())
                    || !binding.path("destinationId").isTextual()
                    || !binding.path("destinationId").asText().matches(
                        "[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9][A-Za-z0-9._-]{0,99}#[1-9][0-9]{0,18}")
                    || !binding.path("registryRevision").isTextual()
                    || !binding.path("registryRevision").asText().matches("[a-f0-9]{64}")) {
                throw new InvalidSnapshot();
            }
            fixed.put("snapshotVersion", "2");
            fixed.putObject("binding").put("provider", "github")
                    .put("destinationId", binding.path("destinationId").asText())
                    .put("registryRevision", binding.path("registryRevision").asText());
        }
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

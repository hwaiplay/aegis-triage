package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.aegistriage.triage.TriageApprovalPersistence;
import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class TriageApprovalTests {

    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    private final FingerprintV1 fingerprints = new FingerprintV1(new TriageFingerprintSettings(
            List.of("org.our.sadari"), Duration.ofSeconds(600)));
    private final TriageApprovalSnapshot snapshots = new TriageApprovalSnapshot(fingerprints);
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void newV2ProposalBindsTheRegistryButOriginalV1HashAndRejectionValidationRemainStable() {

        var registry = mock(io.aegistriage.triage.TriageExecutionPersistence.class);
        var settings = GitHubIssuesTests.settings(false);
        var binding = settings.binding();
        when(registry.register("sample-tracker", binding.provider(), binding.destinationId(),
                binding.registryRevision())).thenReturn(true);
        when(registry.registered("sample-tracker", binding.provider(), binding.destinationId(),
                binding.registryRevision())).thenReturn(true);
        var bound = new TriageApprovalSnapshot(fingerprints, settings, registry);
        var original = snapshots.prepare(candidate(1), "");
        var fresh = bound.prepareNew(candidate(1), "");
        assertThat(fresh.hash()).isNotEqualTo(original.hash());
        var view = bound.safeView(fresh.snapshotJson(), fresh.hash(), "");
        assertThat(view.path("snapshotVersion").asText()).isEqualTo("2");
        assertThat(view.path("binding").path("destinationId").asText()).isEqualTo("sample/issues-test#123");
        assertThat(bound.executable(view)).isTrue();
        assertThat(bound.matches(candidate(1), fresh.snapshotJson(), fresh.hash(), "")).isTrue();
        assertThat(bound.safeView(original.snapshotJson(), original.hash(), "")).isNotNull();
        assertThat(bound.executable(bound.safeView(original.snapshotJson(), original.hash(), ""))).isFalse();
        when(registry.registered("sample-tracker", binding.provider(), binding.destinationId(),
                binding.registryRevision())).thenReturn(false);
        assertThat(bound.executable(view)).isFalse();
        assertThat(bound.matches(candidate(1), fresh.snapshotJson(), fresh.hash(), "")).isTrue();
        assertThat(bound.prepare(candidate(1), "")).isEqualTo(original);
    }

    @Test
    void remappedRegistryCannotBecomeANewFixedProposalEvenForReviewOnlyText() {

        var registry = mock(io.aegistriage.triage.TriageExecutionPersistence.class);
        var settings = GitHubIssuesTests.settings(false);
        var bound = new TriageApprovalSnapshot(fingerprints, settings, registry);
        assertThatThrownBy(() -> bound.prepareNew(candidate(1), ""))
                .isInstanceOf(TriageApprovalSnapshot.InvalidSnapshot.class);
        var valid = candidate(1);
        var mention = new Candidate(1, 101, 1, valid.resultJson().replace("장애 검토", "hello @everyone"),
                valid.contextJson(), valid.configJson());
        assertThatThrownBy(() -> bound.prepareNew(mention, ""))
                .isInstanceOf(TriageApprovalSnapshot.InvalidSnapshot.class);
    }

    @Test
    void legacyMentionAndControlTextKeepTheirExactV1ProposalForManualReviewOnly() {

        var registry = mock(io.aegistriage.triage.TriageExecutionPersistence.class);
        var settings = GitHubIssuesTests.settings(false);
        var bound = new TriageApprovalSnapshot(fingerprints, settings, registry);
        when(registry.register(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        var valid = candidate(1);
        for (String text : List.of("hello @oncall", "inspect\u0001details")) {
            ObjectNode result = (ObjectNode) json.readTree(valid.resultJson());
            ((ObjectNode) result.at("/suggestedAction/parameters")).put("title", text);
            var legacy = new Candidate(1, 101, 1, json.writeValueAsString(result),
                    valid.contextJson(), valid.configJson());
            var original = snapshots.prepare(legacy, "");
            var fixed = bound.prepareNew(legacy, "");
            assertThat(fixed).isEqualTo(original);
            var view = bound.safeView(fixed.snapshotJson(), fixed.hash(), "");
            assertThat(view.has("snapshotVersion")).isFalse();
            assertThat(bound.reviewOnly(view)).isTrue();
            assertThat(bound.executable(view)).isFalse();
            assertThat(bound.matches(legacy, fixed.snapshotJson(), fixed.hash(), "")).isTrue();
            assertThat(new TriageApprovalSnapshot(fingerprints).reviewOnly(view)).isTrue();
        }
        var secret = new Candidate(1, 101, 1,
                valid.resultJson().replace("장애 검토", "@oncall " + settings.token()),
                valid.contextJson(), valid.configJson());
        assertThatThrownBy(() -> bound.prepareNew(secret, ""))
                .isInstanceOf(TriageApprovalSnapshot.InvalidSnapshot.class);
    }

    @Test
    void reviewOnlyLegacyAnalysisIsHandedOffInsteadOfBeingDeferredForever() {

        var registry = mock(io.aegistriage.triage.TriageExecutionPersistence.class);
        when(registry.register(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        var bound = new TriageApprovalSnapshot(fingerprints, GitHubIssuesTests.settings(false), registry);
        var valid = candidate(1);
        var legacy = new Candidate(1, 101, 1, valid.resultJson().replace("장애 검토", "hello @oncall"),
                valid.contextJson(), valid.configJson());
        var persistence = mock(TriageApprovalPersistence.class);
        when(persistence.candidates(0)).thenReturn(List.of(legacy));
        when(persistence.prepare(any(), any())).thenReturn(true);
        var worker = new TriageApprovalWorker(persistence, bound, disabledSettings(), Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(worker.runBatch()).isEqualTo(1);
        verify(persistence).prepare(legacy, snapshots.prepare(legacy, ""));
    }

    @Test
    void configuringANewExecutionTargetKeepsAnOlderAnalyzedTargetAsItsOriginalV1Proposal() {

        var registry = mock(io.aegistriage.triage.TriageExecutionPersistence.class);
        var settings = new TriageExecutionSettings(false, "new-github-target", "sample/issues-test", 123, "",
                Set.of(), 10, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(10));
        var bound = new TriageApprovalSnapshot(fingerprints, settings, registry);
        var original = snapshots.prepare(candidate(1), "");
        var historical = bound.prepareNew(candidate(1), "");
        assertThat(historical).isEqualTo(original);
        assertThat(json.readTree(historical.snapshotJson()).has("snapshotVersion")).isFalse();
        assertThat(bound.matches(candidate(1), historical.snapshotJson(), historical.hash(), "")).isTrue();
        org.mockito.Mockito.verifyNoInteractions(registry);
    }

    @Test
    void freezesTheOriginalProposalWithoutAnAiKeyAndCanonicalizesMysqlKeyOrder() {

        var fixed = snapshots.prepare(candidate(1), "");
        assertThat(fixed.hash()).isEqualTo(TriageApiSettings.sha256(fixed.snapshotJson()));
        ObjectNode reordered = json.createObjectNode();
        var original = json.readTree(fixed.snapshotJson());
        reordered.set("parameters", json.readTree("{\"description\":\"수동 확인\",\"title\":\"장애 검토\"}"));
        reordered.put("targetRef", "sample-tracker").put("type", "CREATE_ISSUE");
        assertThat(snapshots.safeView(json.writerWithDefaultPrettyPrinter().writeValueAsString(reordered),
                fixed.hash(), "")).isEqualTo(original);
        reordered.put("targetRef", "another-tracker");
        assertThat(snapshots.safeView(reordered.toString(), fixed.hash(), "")).isNull();
    }

    @Test
    void rejectsMalformedUnregisteredOrRemaskedStoredActionsWithoutReplacingTheAnalysis() {

        Candidate valid = candidate(1);
        for (String changed : List.of(
                valid.resultJson().replace("CREATE_ISSUE", "RUN_SHELL"),
                valid.resultJson().replace("sample-tracker", "unregistered"),
                valid.resultJson().replace("장애 검토", "password=synthetic-secret"),
                valid.resultJson().replace("장애 검토", "known-server-secret"),
                "{}", valid.resultJson() + "{}")) {
            var bad = new Candidate(1, 2, 1, changed, valid.contextJson(), valid.configJson());
            assertThatThrownBy(() -> snapshots.prepare(bad, "known-server-secret"))
                    .isInstanceOf(TriageApprovalSnapshot.InvalidSnapshot.class)
                    .hasMessage("STORED_ACTION_INVALID").hasNoCause();
        }
        assertThatThrownBy(() -> snapshots.prepare(new Candidate(1, 2, 1, valid.resultJson(), "{}",
                valid.configJson()), "")).isInstanceOf(TriageApprovalSnapshot.InvalidSnapshot.class);
        assertThat(valid.resultJson()).contains("장애 검토");
    }

    @Test
    void damagedStoredSnapshotsAreNeverReturnedAsExecutableProposals() {

        var fixed = snapshots.prepare(candidate(1), "");
        for (String changed : List.of("{}", fixed.snapshotJson() + "{}",
                fixed.snapshotJson().replace("수동 확인", "password=synthetic-secret"),
                fixed.snapshotJson().replace("장애 검토", "known-server-secret"))) {
            assertThat(snapshots.safeView(changed, TriageApiSettings.sha256(changed), "known-server-secret")).isNull();
        }
    }

    @Test
    void scanCursorPassesTenBadLeadersAndCooldownDoesNotStarveTheNextValidEvent() {

        TriageApprovalPersistence persistence = mock(TriageApprovalPersistence.class);
        List<Candidate> rows = new ArrayList<>();
        for (long id = 1; id <= 10; id++) {
            rows.add(new Candidate(id, id, 1, "{}", "{}", "{}"));
        }
        rows.add(candidate(11));
        when(persistence.candidates(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(invocation -> {
            long after = invocation.getArgument(0);
            return rows.stream().filter(row -> row.eventId() > after).limit(10).toList();
        });
        when(persistence.prepare(any(), any())).thenReturn(true);
        var worker = new TriageApprovalWorker(persistence, snapshots, disabledSettings(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(worker.runBatch()).isZero();
        assertThat(worker.runBatch()).isEqualTo(1);
        assertThat(worker.runBatch()).isZero();
        verify(persistence, times(1)).prepare(any(), any());
    }

    @Test
    void retriesTheSameDbTransactionTwiceThenCoolsDownWithoutCallingAnyProvider() {

        TriageApprovalPersistence persistence = mock(TriageApprovalPersistence.class);
        when(persistence.candidates(org.mockito.ArgumentMatchers.anyLong())).thenReturn(List.of(candidate(1)));
        when(persistence.prepare(any(), any())).thenThrow(new DataAccessResourceFailureException("synthetic"));
        AtomicReference<Instant> current = new AtomicReference<>(NOW);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> current.get());
        var worker = new TriageApprovalWorker(persistence, snapshots, disabledSettings(), clock);
        assertThat(worker.runBatch()).isZero();
        assertThat(worker.runBatch()).isZero();
        verify(persistence, times(2)).prepare(any(), any());
        current.set(NOW.plusSeconds(300));
        worker.runBatch();
        verify(persistence, times(4)).prepare(any(), any());
    }

    @Test
    void enabledDbOnlyConfigurationNeedsNeitherAiEnabledNorApiCredentials() {

        new ApplicationContextRunner().withInitializer(context -> {
            context.getEnvironment().setActiveProfiles("db");
            context.getBeanFactory().registerSingleton("approvalStore", mock(TriageApprovalPersistence.class));
            context.getBeanFactory().registerSingleton("approvalSnapshots", snapshots);
            context.getBeanFactory().registerSingleton("aiSettings", disabledSettings());
            context.getBeanFactory().registerSingleton("clock", Clock.fixed(NOW, ZoneOffset.UTC));
        })
                .withUserConfiguration(TriageApprovalConfiguration.class)
                .withPropertyValues("aegis.approval.enabled=true", "aegis.approval.poll-delay=60s")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(TriageApprovalWorker.class)
                            .doesNotHaveBean(OpenAiResponses.class);
                    assertThat(context.getBean(TriageAiSettings.class).enabled()).isFalse();
                    assertThat(context.getBean(TriageAiSettings.class).apiKey()).isEmpty();
                });
    }

    private TriageAiSettings disabledSettings() {

        return new Binder(new MapConfigurationPropertySource(Map.of("aegis.ai.enabled", "false")))
                .bind("aegis.ai", Bindable.of(TriageAiSettings.class)).get();
    }

    private Candidate candidate(long id) {

        String input = """
                {"eventType":"UNHANDLED_EXCEPTION","exception":{"type":"java.lang.RuntimeException",
                "message":"connection failed","stackTrace":["at org.our.sadari.Data.run(Data.java:12)"]}}
                """;
        var context = new TriageAnalysisContext(new TriageEvidence(fingerprints), Map.of(), Set.of(),
                new TriageAnalysisContext.Limits()).select(input, false, List.of(), text -> 100, 0);
        String result = """
                {"schemaVersion":"1","summary":"장애 검토","severity":"HIGH","rootCause":"연결 확인",
                 "evidence":[{"stackFrameIndexes":[0]}],"confidence":0.75,
                 "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
                 "parameters":{"title":"장애 검토","description":"수동 확인"}}}
                """;
        return new Candidate(id, id + 100, 1, result, context.contextJson(), "{\"targets\":[\"sample-tracker\"]}");
    }
}

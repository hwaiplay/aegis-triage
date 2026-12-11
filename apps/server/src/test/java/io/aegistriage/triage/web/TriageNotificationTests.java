package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.aegistriage.triage.TriageNotificationPersistence;
import io.aegistriage.triage.TriageNotificationPersistence.Claim;
import io.aegistriage.triage.TriageNotificationPersistence.Message;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

class TriageNotificationTests {

    private static final Instant NOW = Instant.parse("2037-01-01T00:00:00Z");
    private static final String WEBHOOK = "https://hooks.slack.com/services/TTEST/BTEST/synthetic_secret";
    private final JsonMapper json = JsonMapper.builder().build();
    private final TriageAiSettings ai = new Binder(new MapConfigurationPropertySource(
            Map.of("aegis.ai.enabled", "false", "aegis.ai.targets", "sample-tracker")))
            .bind("aegis.ai", Bindable.of(TriageAiSettings.class)).get();
    private final TriageNotificationSettings settings = new TriageNotificationSettings(true, WEBHOOK,
            Duration.ofSeconds(3), Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(1));
    private final FingerprintV1 fingerprints = new FingerprintV1(new TriageFingerprintSettings(
            List.of("org.our.sadari"), Duration.ofSeconds(600)));
    private final TriageApprovalSnapshot snapshots = new TriageApprovalSnapshot(fingerprints);
    private final TriageNotificationRenderer renderer = new TriageNotificationRenderer(snapshots, ai, settings);

    @Test
    void legacyReviewOnlyProposalSendsAnExplicitNonExecutableNotification() {

        Message before = claim(false, "정상 분석", "확인이 필요한 가설").message();
        var result = json.readTree(before.resultJson());
        ((tools.jackson.databind.node.ObjectNode) result.at("/suggestedAction/parameters"))
                .put("title", "Inspect @oncall");
        String stored = json.writeValueAsString(result);
        var candidate = new io.aegistriage.triage.TriageApprovalPersistence.Candidate(1, before.analysisId(),
                before.analysisVersion(), stored, before.contextJson(), before.configJson());
        var fixed = snapshots.prepare(candidate, "");
        Message message = new Message(before.kind(), before.service(), before.environment(), "PENDING_APPROVAL",
                2, before.occurredAt(), before.occurrenceCount(), before.analysisId(), before.analysisVersion(),
                stored, before.reasonCode(), before.contextJson(), before.configJson(), before.actionId(),
                before.actionVersion(), fixed.snapshotJson(), fixed.hash());
        String rendered = renderer.render(new Claim(1, 1, "execution", 0, NOW.plusSeconds(30), 0, message));
        assertThat(rendered).contains("ACTION_REVIEW_ONLY", "수동 검토 전용", "승인·외부 실행 불가", "반려 가능")
                .doesNotContain("알림 준비 시점 대상 허용: 예", "@oncall");
    }

    @Test
    void v2FixedProposalRendersBeforeAndAfterExecutionWithoutChangingItsHashOrExposingBindingDetails() {

        var registry = mock(io.aegistriage.triage.TriageExecutionPersistence.class);
        when(registry.register(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        var execution = GitHubIssuesTests.settings(false);
        var bound = new TriageApprovalSnapshot(fingerprints, execution, registry);
        Message before = claim(false, "정상 분석", "확인이 필요한 가설").message();
        var candidate = new io.aegistriage.triage.TriageApprovalPersistence.Candidate(1, before.analysisId(),
                before.analysisVersion(), before.resultJson(), before.contextJson(), before.configJson());
        var fixed = bound.prepareNew(candidate, "");
        var v2Renderer = new TriageNotificationRenderer(bound, ai, settings);
        for (String status : List.of("PENDING_APPROVAL", "APPROVED")) {
            Message message = new Message(before.kind(), before.service(), before.environment(), status,
                    status.equals("APPROVED") ? 3 : 2, before.occurredAt(), before.occurrenceCount(),
                    before.analysisId(), before.analysisVersion(), before.resultJson(), before.reasonCode(),
                    before.contextJson(), before.configJson(), before.actionId(), status.equals("APPROVED") ? 3L : 0L,
                    fixed.snapshotJson(), fixed.hash());
            String payload = v2Renderer.render(new Claim(1, 1, "execution", 0, NOW.plusSeconds(30), 0, message));
            assertThat(payload).contains(status, "고정 액션: 300", "HIGH", "0.75")
                    .doesNotContain("synthetic-github-only-token", "sample/issues-test", "registryRevision", "binding");
            assertThat(bound.safeView(fixed.snapshotJson(), fixed.hash(), "")).isNotNull();
        }
        assertThat(fixed.hash()).isEqualTo(TriageApiSettings.sha256(fixed.snapshotJson()));
    }

    @Test
    void normalMessageIncludesOnlyBoundedSafeSummaryAndIdentifiersInPlainText() {

        Claim claim = claim(false, "연결 장애 SQLTransientConnectionException <@U123> @channel "
                + "https://untrusted.example/path user@example.com "
                + WEBHOOK, "가설 " + "한😀".repeat(800));
        String payload = renderer.render(claim);
        assertThat(payload.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(16384);
        assertThat(payload).doesNotContain(WEBHOOK, "user@example.com", "<@", "@channel", "https://",
                "stackFrameIndexes", "description", "password=");
        var parsed = json.readTree(payload);
        var block = parsed.path("blocks").get(0).path("text");
        assertThat(block.path("type").stringValue()).isEqualTo("plain_text");
        assertThat(block.path("text").stringValue()).contains("연결 장애 SQLTransientConnectionException",
                "HIGH", "0.75", "원인 추정", "가설", "발생 횟수: 총 7",
                "고정 액션: 300 / 버전 0", "GET /api/v1/triage/events/1");
        assertThat(block.path("text").stringValue().codePointCount(0,
                block.path("text").stringValue().length())).isLessThanOrEqualTo(3000);
        assertThat(StandardCharsets.UTF_8.newEncoder().canEncode(block.path("text").stringValue())).isTrue();
        assertThat(parsed.path("unfurl_links").booleanValue()).isFalse();
    }

    @Test
    void fallbackHasNoInventedSeverityConfidenceOrApprovalActionAndMasksAnyWebhookBeforeStorage() {

        String payload = renderer.render(claim(true, "ignored", "ignored"));
        assertThat(payload).contains("수동 점검", "TIMEOUT", "승인 대상 액션: 없음")
                .doesNotContain("HIGH", "confidence", "0.75", "고정 액션:", "CREATE_ISSUE");
        String diagnostic = "endpoint " + WEBHOOK + " and HTTPS://hooks.slack.com/services/TOTHER/BOTHER/other_secret";
        assertThat(new SensitiveDataMasker().mask(diagnostic, ""))
                .isEqualTo("endpoint *** and ***");
    }

    @Test
    void intentionallyDisabledAiIsNotReportedAsAFailedCallAndFrozenPayloadIsPreserved() {

        Message before = claim(true, "ignored", "ignored").message();
        Message message = new Message(before.kind(), before.service(), before.environment(), "FALLBACK_COMPLETED",
                1, before.occurredAt(), before.occurrenceCount(), before.analysisId(), before.analysisVersion(),
                before.resultJson(), "AI_DISABLED", before.contextJson(), before.configJson(), null, null, null, null);
        Claim claim = new Claim(1, 1, "execution", 0, NOW.plusSeconds(30), 0, message);
        assertThat(renderer.render(claim)).contains("AI 분석 비활성", "오류를 접수", "AI_DISABLED", "수동 점검")
                .doesNotContain("완료하지 못했습니다", "심각도:", "신뢰도:", "CREATE_ISSUE");
        String frozen = renderer.render(claim(true, "ignored", "ignored"));
        Claim retry = new Claim(1, 1, "retry", 1, NOW.plusSeconds(30), 1, message, frozen,
                TriageNotificationPersistence.hash(frozen));
        assertThat(renderer.render(retry)).isEqualTo(frozen).contains("TIMEOUT").doesNotContain("AI_DISABLED");
    }

    @Test
    void tamperedStoredActionCannotBecomeAnAlertAndRemovedTargetIsOnlyABlockedProposal() {

        Claim valid = claim(false, "정상", "가설");
        Message original = valid.message();
        var changed = new Message(original.kind(), original.service(), original.environment(), original.eventStatus(),
                original.eventVersion(), original.occurredAt(), original.occurrenceCount(), original.analysisId(),
                original.analysisVersion(), original.resultJson(), null, original.contextJson(), original.configJson(),
                original.actionId(), original.actionVersion(), original.actionJson(), "a".repeat(64));
        assertThatThrownBy(() -> renderer.render(new Claim(1, 1, "execution", 0, NOW.plusSeconds(30), 0, changed)))
                .isInstanceOf(TriageNotificationRenderer.InvalidMessage.class);
        TriageAiSettings empty = new Binder(new MapConfigurationPropertySource(Map.of("aegis.ai.enabled", "false")))
                .bind("aegis.ai", Bindable.of(TriageAiSettings.class)).get();
        assertThat(new TriageNotificationRenderer(snapshots, empty, settings).render(valid))
                .contains("TARGET_NOT_ALLOWED");
    }

    @Test
    void storageRetryReusesTheSameSuccessfulHttpOutcomeAndNeverResends() {

        var store = mock(TriageNotificationPersistence.class);
        var slack = mock(SlackIncomingWebhook.class);
        Claim claim = claim(false, "정상", "가설");
        when(store.candidates(0)).thenReturn(List.of(1L));
        when(store.claim(1, settings.claimLease())).thenReturn(claim);
        when(store.freeze(any(), any())).thenReturn(claim);
        when(store.authorize(claim)).thenReturn(claim);
        when(slack.send(any(), any())).thenReturn(new SlackIncomingWebhook.Delivery(
                SlackIncomingWebhook.Kind.SENT, "DELIVERED", null));
        when(store.finish(any(), any())).thenThrow(new DataAccessResourceFailureException("synthetic"))
                .thenReturn(true);
        assertThat(new TriageNotificationWorker(store, renderer, slack, settings,
                Clock.fixed(NOW, ZoneOffset.UTC)).runBatch()).isEqualTo(1);
        verify(slack, times(1)).send(any(), any());
        verify(store, times(2)).finish(any(), any());
    }

    @Test
    void failedPreSendAuthorizationAndUnclaimableCandidatesDoNotSend() {

        var store = mock(TriageNotificationPersistence.class);
        var slack = mock(SlackIncomingWebhook.class);
        when(store.candidates(0)).thenReturn(List.of(1L, 2L));
        when(store.claim(1, settings.claimLease())).thenReturn(claim(false, "정상", "가설"));
        assertThat(new TriageNotificationWorker(store, renderer, slack, settings,
                Clock.fixed(NOW, ZoneOffset.UTC)).runBatch()).isZero();
        verify(slack, times(0)).send(any(), any());
    }

    @Test
    void authorizationDelayNeverRenewsTheFixedIoDeadlineOrSendsARealPost() throws Exception {

        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var posts = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/", exchange -> {
            posts.incrementAndGet();
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
        var time = new java.util.concurrent.atomic.AtomicReference<>(NOW);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> time.get());
        var store = mock(TriageNotificationPersistence.class);
        Claim claim = claim(true, "ignored", "ignored");
        when(store.candidates(0)).thenReturn(List.of(1L));
        when(store.claim(1, settings.claimLease())).thenReturn(claim);
        when(store.freeze(any(), any())).thenReturn(claim);
        when(store.authorize(claim)).thenAnswer(invocation -> {
            time.set(NOW.plusSeconds(11));
            return claim;
        });
        try (var slack = new SlackIncomingWebhook(settings, clock,
                java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"))) {
            assertThat(new TriageNotificationWorker(store, renderer, slack, settings, clock).runBatch()).isEqualTo(1);
            assertThat(posts.get()).isZero();
            var outcome = org.mockito.ArgumentCaptor.forClass(TriageNotificationPersistence.Outcome.class);
            verify(store).finish(any(), outcome.capture());
            assertThat(outcome.getValue().kind()).isEqualTo(TriageNotificationPersistence.Result.UNKNOWN);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void frozenPayloadIsReusedOnlyWithItsOriginalHashAndSafeContent() {

        Claim claim = claim(false, "정상", "가설");
        String payload = renderer.render(claim);
        Claim fixed = new Claim(1, 1, "execution", 1, NOW.plusSeconds(30), 1, claim.message(),
                payload, TriageNotificationPersistence.hash(payload));
        assertThat(renderer.render(fixed)).isEqualTo(payload);
        assertThatThrownBy(() -> renderer.render(new Claim(1, 1, "execution", 1,
                NOW.plusSeconds(30), 1, claim.message(), payload, "a".repeat(64))))
                .isInstanceOf(TriageNotificationRenderer.InvalidMessage.class);
        String unsafe = payload.replace("정상", "user@example.com");
        assertThatThrownBy(() -> renderer.render(new Claim(1, 1, "execution", 1,
                NOW.plusSeconds(30), 1, claim.message(), unsafe, TriageNotificationPersistence.hash(unsafe))))
                .isInstanceOf(TriageNotificationRenderer.InvalidMessage.class);
    }

    @Test
    void newNormalAlertsUseANeutralTitleForAlreadyApprovedAndRejectedEvents() {

        for (String state : List.of("APPROVED", "REJECTED")) {
            String payload = renderer.render(withState(claim(false, "정상", "가설"), state, 7));
            String text = json.readTree(payload).path("blocks").get(0).path("text").path("text").stringValue();
            assertThat(text).contains("[aegis-triage] 분석 결과 알림", "알림 준비 시점 상태: " + state,
                    "발생 횟수: 총 7회 (전송 준비 시점)", "알림 준비 시점 대상 허용: 예 (승인 권한·상태는 별도 확인)")
                    .doesNotContain("분석 완료 / 승인 대기", "현재 상태:", "승인 차단: 없음");
        }
    }

    @Test
    void retryKeepsFrozenBytesWhenTheEventDecisionAndOccurrenceCountChange() {

        Claim original = claim(false, "정상", "가설");
        String frozen = renderer.render(original);
        String hash = TriageNotificationPersistence.hash(frozen);
        for (String state : List.of("APPROVED", "REJECTED")) {
            Claim changed = withState(original, state, 9);
            Claim retry = new Claim(1, 1, "retry-execution", 5, NOW.plusSeconds(60), 1,
                    changed.message(), frozen, hash);
            assertThat(renderer.render(retry).getBytes(StandardCharsets.UTF_8))
                    .isEqualTo(frozen.getBytes(StandardCharsets.UTF_8));
            assertThat(retry.payloadHash()).isEqualTo(hash);
            assertThat(renderer.render(retry)).contains("PENDING_APPROVAL", "총 7회").doesNotContain("총 9회");
        }
    }

    @Test
    void legacyFrozenEnglishBodyAndApprovalWaitingWordingAreNeverRewrittenDuringReplay() {

        String legacy = TriageNotificationRenderer.payload("[aegis-triage] 이벤트 1 알림",
                "[aegis-triage] 분석 완료 / 승인 대기\n현재 상태: PENDING_APPROVAL\n"
                    + "장애 요약: Database connection refused\n원인 추정: Connection pool exhausted\n"
                    + "발생 횟수: 총 7회 (전송 준비 시점)");
        String hash = TriageNotificationPersistence.hash(legacy);
        Claim changed = withState(claim(false, "정상", "가설"), "APPROVED", 9);
        Claim replay = new Claim(1, 1, "retry-execution", 5, NOW.plusSeconds(60), 1,
                changed.message(), legacy, hash);
        assertThat(renderer.render(replay)).isEqualTo(legacy);
        assertThat(renderer.render(replay)).contains("Database connection refused", "Connection pool exhausted");
        assertThat(TriageNotificationPersistence.hash(renderer.render(replay))).isEqualTo(hash);
    }

    private Claim withState(Claim original, String state, long occurrences) {

        Message before = original.message();
        Message changed = new Message(before.kind(), before.service(), before.environment(), state, 3,
                before.occurredAt(), occurrences, before.analysisId(), before.analysisVersion(), before.resultJson(),
                before.reasonCode(), before.contextJson(), before.configJson(), before.actionId(), 1L,
                before.actionJson(), before.actionHash());
        return new Claim(original.notificationId(), original.eventId(), original.executionId(), original.version(),
                original.lease(), original.attemptCount(), changed);
    }

    private Claim claim(boolean fallback, String summary, String cause) {

        String input = """
                {"eventType":"UNHANDLED_EXCEPTION","exception":{"type":"java.lang.RuntimeException",
                "message":"connection failed","stackTrace":["at org.our.sadari.Data.run(Data.java:12)"]}}
                """;
        var context = new TriageAnalysisContext(new TriageEvidence(fingerprints), Map.of(), Set.of(),
                new TriageAnalysisContext.Limits()).select(input, false, List.of(), text -> 100, 0);
        var result = json.createObjectNode().put("schemaVersion", "1").put("summary", summary)
                .put("severity", "HIGH").put("rootCause", cause).put("confidence", 0.75);
        result.putArray("evidence").addObject().putArray("stackFrameIndexes").add(0);
        result.putObject("suggestedAction").put("type", "CREATE_ISSUE").put("targetRef", "sample-tracker")
                .putObject("parameters").put("title", "장애 검토").put("description", "수동 확인");
        // 이미 마스킹된 저장 결과가 실제 분석 계약임을 유지.
        String safe = json.writeValueAsString(new SensitiveDataMasker().maskTree(result, ""));
        String config = "{\"targets\":[\"sample-tracker\"]}";
        String fixed = snapshots.prepare(new io.aegistriage.triage.TriageApprovalPersistence.Candidate(
                1, 100, 1, safe, context.contextJson(), config), "").snapshotJson();
        return new Claim(1, 1, "execution", 0, NOW.plusSeconds(30), 0,
                new Message(fallback ? "FALLBACK" : "APPROVAL_REQUEST", "sadari-api", "prod", "PENDING_APPROVAL",
                    2, NOW, 7, 100, 1, safe, "TIMEOUT", context.contextJson(), config,
                    fallback ? null : 300L, fallback ? null : 0L, fallback ? null : fixed,
                    fallback ? null : TriageApiSettings.sha256(fixed)));
    }
}

package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import io.aegistriage.triage.AnalysisFixtureCleanup;
import io.aegistriage.triage.TriageAnalysisPersistence;
import io.aegistriage.triage.TriageApprovalPersistence;
import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import io.aegistriage.triage.TriageStatus;
import jakarta.persistence.EntityManagerFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {"aegis.ai.enabled=false", "aegis.decision.enabled=false", "aegis.notification.enabled=false", "aegis.approval.enabled=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("db")
class TriageApprovalIntegrationTests {

    private static final String OPERATOR = "synthetic_operator_token_for_task4a_tests_only";
    private static final String KEY = "synthetic-task4a-key";
    private static final String RESULT = """
            {"schemaVersion":"1","summary":"장애 검토","severity":"HIGH","rootCause":"연결 확인",
             "evidence":[{"stackFrameIndexes":[0]}],"confidence":0.75,
             "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
             "parameters":{"title":"장애 검토","description":"수동 확인"}}}
            """;
    private final JsonMapper json = JsonMapper.builder().build();
    @Autowired private TriageEventService events;
    @Autowired private WebhookPayload payloads;
    @Autowired private TriageSourceRepository sources;
    @Autowired private TriageAnalysisPersistence analyses;
    @Autowired private TriageApprovalPersistence approvals;
    @Autowired private io.aegistriage.triage.TriageNotificationPersistence notifications;
    @Autowired private TriageNotificationRenderer notificationRenderer;
    @Autowired private TriageApprovalSnapshot snapshots;
    @Autowired private TriageAiSettings settings;
    @Autowired private FingerprintV1 fingerprints;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private ApplicationContext application;
    @MockitoBean private Clock clock;
    @LocalServerPort private int port;
    private JdbcTemplate admin;
    private Instant now;
    private long sourceId;
    private String sourceCode;
    private String key;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {

        String url = required("AEGIS_TEST_DB_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test_[a-f0-9]{10}\\?.*")) {
            throw new IllegalArgumentException("Only an isolated loopback test database is allowed");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> required("AEGIS_TEST_DB_USERNAME"));
        registry.add("spring.datasource.password", () -> required("AEGIS_TEST_DB_PASSWORD"));
        registry.add("aegis.triage.operator-token-hash", () -> TriageApiSettings.sha256(OPERATOR));
        registry.add("aegis.triage.active-key-id", () -> "k1");
        registry.add("aegis.triage.payload-keys.k1", () -> "c".repeat(64));
        registry.add("aegis.ai.targets[0]", () -> "sample-tracker");
    }

    @BeforeEach
    void prepare() {

        now = Instant.parse("2037-01-01T23:50:00.123456789Z");
        when(clock.instant()).thenAnswer(invocation -> now);
        admin = new JdbcTemplate(new DriverManagerDataSource(required("AEGIS_TEST_DB_URL"),
                required("AEGIS_TEST_MIGRATION_USERNAME"), required("AEGIS_TEST_MIGRATION_PASSWORD")));
        admin.update("UPDATE TB_TRIAGE_NOTIFICATION_GATE SET NEXT_ALLOWED_DT='1970-01-01 00:00:00' "
                + "WHERE TRIAGE_NOTIFICATION_SN IS NULL");
        key = KEY + UUID.randomUUID().toString().replace("-", "");
        sourceCode = "T4A_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        sourceId = new TransactionTemplate(manager).execute(tx -> sources.save(
                TriageSource.register(sourceCode, "sadari-api", TriageApiSettings.sha256(key), now)).getId());
    }

    @AfterEach
    void cleanupOwnedRows() {

        AnalysisFixtureCleanup.forSource(admin, sourceId);
        admin.update("""
                DELETE history FROM TH_TRIAGE_EVENT_STATE history JOIN CT_TRIAGE_EVENT event
                ON event.TRIAGE_EVENT_SN = history.TRIAGE_EVENT_SN WHERE event.TRIAGE_SOURCE_SN=?
                """, sourceId);
        admin.update("UPDATE CT_TRIAGE_EVENT SET TRIAGE_FINGERPRINT_SN=NULL WHERE TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("DELETE FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN=?", sourceId);
    }

    @Test
    void atomicallyFreezesOnePendingActionAndNotificationWithoutAiCredentialsOrExternalCalls() throws Exception {

        long event = analyzed("normal");
        String original = analysis(event);
        now = now.plus(Duration.ofDays(2));
        assertThat(worker().runBatch()).isEqualTo(1);
        var view = events.find(event);
        assertThat(view.status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
        assertThat(view.version()).isEqualTo(2);
        assertThat(view.action().actionVersion()).isZero();
        assertThat(view.action().analysisId()).isEqualTo(view.analysis().analysisId());
        assertThat(view.action().analysisVersion()).isEqualTo(1);
        assertThat(view.action().executionStatus()).isEqualTo("NOT_REQUESTED");
        assertThat(view.action().blockReason()).isNull();
        assertThat(view.notification().kind()).isEqualTo("APPROVAL_REQUEST");
        assertThat(view.notification().status()).isEqualTo("PENDING");
        assertThat(view.action().actionHash()).isEqualTo(TriageApiSettings.sha256(
                snapshots.prepare(candidate(event), "").snapshotJson()));
        assertThat(analysis(event)).isEqualTo(original);
        assertThat(settings.enabled()).isFalse();
        assertThat(settings.apiKey()).isEmpty();
        assertThat(application.getBeanNamesForType(OpenAiResponses.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT", Long.class)).isZero();
        assertThat(view.retainUntil()).isEqualTo(now.truncatedTo(ChronoUnit.MICROS).plus(Duration.ofDays(30)));
        assertThat(view.action().retainUntil()).isEqualTo(view.retainUntil());
        assertThat(view.notification().retainUntil()).isEqualTo(view.retainUntil());
        assertCounts(event, 1, 1, 3);
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create(
                    "http://127.0.0.1:" + port + "/api/v1/triage/events/" + event))
                    .timeout(Duration.ofSeconds(20)).header("Authorization", "Bearer " + OPERATOR).GET().build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json.readTree(response.body()).at("/action/executionStatus").stringValue())
                    .isEqualTo("NOT_REQUESTED");
            assertThat(response.body()).doesNotContain(key, "_triageEvidence", "configJson", "contextJson");
            assertThat(client.send(HttpRequest.newBuilder(request.uri()).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void eightCompetingTransactionsAndRetriesCreateOnlyOneActionHistoryAndIntent() throws Exception {

        long event = analyzed("concurrent");
        Candidate candidate = candidate(event);
        var fixed = snapshots.prepare(candidate, "");
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                tasks.add(() -> approvals.prepare(candidate, fixed));
            }
            for (var result : executor.invokeAll(tasks)) {
                assertThat(result.get()).isTrue();
            }
        }
        Instant retain = events.find(event).retainUntil();
        now = now.plusSeconds(10);
        assertThat(approvals.prepare(candidate, fixed)).isTrue();
        assertThat(worker().runBatch()).isZero();
        assertCounts(event, 1, 1, 3);
        assertThat(events.find(event).retainUntil()).isEqualTo(retain);
    }

    @Test
    void failuresAtActionHistoryAndNotificationInsertsRollbackAndResumeTheSameStoredAnalysis() {

        for (String stage : List.of("action", "history", "notification")) {
            long event = analyzed("rollback-" + stage);
            Candidate candidate = candidate(event);
            var fixed = snapshots.prepare(candidate, "");
            long before = events.find(event).version();
            Instant retain = events.find(event).retainUntil();
            if (stage.equals("action")) {
                admin.update("""
                        INSERT INTO CT_TRIAGE_ACTION
                        (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_SN,ANALYSIS_VERSION_CNT,ACTION_TYPE_CD,ACTION_SNAPSHOT_CN,
                         ACTION_HASH_CN,EXECUTION_STATUS_CD,VERSION_CNT,RETAIN_UNTIL_DT,FRST_REGIST_DT,LAST_UPDT_DT)
                        VALUES (?,?,1,'CREATE_ISSUE',?,?,'NOT_REQUESTED',0,?,?,?)
                        """, event, candidate.analysisId(), fixed.snapshotJson(), fixed.hash(),
                        Timestamp.from(now.plus(Duration.ofDays(30))), Timestamp.from(now), Timestamp.from(now));
            } else if (stage.equals("history")) {
                admin.update("""
                        INSERT INTO TH_TRIAGE_EVENT_STATE
                        (TRIAGE_EVENT_SN,EVENT_VERSION_CNT,PREVIOUS_STATUS_CD,STATUS_CD,REASON_CD,ACTOR_TYPE_CD,
                         ACTOR_ID,FRST_REGIST_DT)
                        VALUES (?,2,'ANALYZED','PENDING_APPROVAL','SYNTHETIC_FAILURE','SYSTEM','test-fixture',?)
                        """, event, Timestamp.from(now));
            } else {
                admin.update("""
                        INSERT INTO CT_TRIAGE_NOTIFICATION
                        (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_SN,KIND_CD,TARGET_REFERENCE_CN,STATUS_CD,
                         RETAIN_UNTIL_DT,FRST_REGIST_DT)
                        VALUES (?,?,'APPROVAL_REQUEST','operator-review','PENDING',?,?)
                        """, event, candidate.analysisId(), Timestamp.from(now.plus(Duration.ofDays(30))),
                        Timestamp.from(now));
            }
            assertThatThrownBy(() -> approvals.prepare(candidate, fixed)).isInstanceOf(DataAccessException.class);
            assertThat(events.find(event).status()).isEqualTo(TriageStatus.ANALYZED);
            assertThat(events.find(event).version()).isEqualTo(before);
            assertThat(events.find(event).retainUntil()).isEqualTo(retain);
            assertThat(analysis(event)).isEqualTo(candidate.resultJson());
            admin.update("DELETE FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?", event);
            admin.update("DELETE FROM CT_TRIAGE_NOTIFICATION WHERE TRIAGE_EVENT_SN=?", event);
            admin.update("DELETE FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=? AND EVENT_VERSION_CNT=2", event);
            assertCounts(event, 0, 0, 2);
            assertThat(approvals.prepare(candidate, fixed)).isTrue();
            assertCounts(event, 1, 1, 3);
        }
    }

    @Test
    void disabledSourceStillGetsABlockedFixedProposalWithoutChangingTheSavedAnalysis() {

        long event = analyzed("disabled");
        String original = analysis(event);
        new TransactionTemplate(manager).executeWithoutResult(
                tx -> sources.findById(sourceId).orElseThrow().disable(now));
        assertThat(worker().runBatch()).isEqualTo(1);
        assertThat(events.find(event).action().blockReason()).isEqualTo("SOURCE_DISABLED");
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
        assertThat(analysis(event)).isEqualTo(original);
    }

    @Test
    void keysetScanningPassesAnExpiredAndNineMalformedLeadersToTheNextValidAnalysis() {

        long expired = analyzed("expired");
        now = now.plus(Duration.ofDays(31));
        for (int index = 0; index < 9; index++) {
            long malformed = analyzed("bad-" + index);
            admin.update("UPDATE CT_TRIAGE_ANALYSIS SET RESULT_CN='{}' WHERE TRIAGE_EVENT_SN=?", malformed);
        }
        long valid = analyzed("after-poison");
        var worker = worker();
        assertThat(worker.runBatch()).isZero();
        assertThat(worker.runBatch()).isEqualTo(1);
        assertThat(events.find(valid).status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?",
                Long.class, expired)).isZero();
    }

    @Test
    void unsafeOrHashMismatchedSnapshotsNeverExposeSecretsFromQueries() {

        long event = analyzed("safe-view");
        worker().runBatch();
        String changed = "{\"type\":\"CREATE_ISSUE\",\"targetRef\":\"sample-tracker\",\"parameters\":{"
                + "\"title\":\"password=synthetic-private\",\"description\":\"review\"}}";
        admin.update("UPDATE CT_TRIAGE_ACTION SET ACTION_SNAPSHOT_CN=? WHERE TRIAGE_EVENT_SN=?", changed, event);
        var view = events.find(event);
        assertThat(view.action().proposal()).isNull();
        assertThat(view.action().blockReason()).isEqualTo("STORED_ACTION_INVALID");
        assertThat(json.writeValueAsString(view)).doesNotContain("synthetic-private");
    }

    @Test
    void listLoadsActionAndNotificationProjectionsInBatches() {

        for (int index = 0; index < 3; index++) {
            analyzed("batch-" + index);
        }
        worker().runBatch();
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            assertThat(events.list(TriageStatus.PENDING_APPROVAL, 100, null).items()).hasSize(3)
                    .allSatisfy(item -> assertThat(item.action()).isNotNull());
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(5);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void duplicatesFallbackAndTerminalEventsNeverCreateAnotherProposal() {

        long event = analyzed("representative");
        worker().runBatch();
        assertThat(receive("new-occurrence").status()).isEqualTo(TriageStatus.DUPLICATED);
        assertThat(receive("representative").replayed()).isTrue();
        now = now.plusSeconds(600);
        long fallback = receive("fallback").eventId();
        analyses.finish(analyses.claim(settings.snapshot()), TriageAnalysisPersistence.Resolution.fallback("TIMEOUT"));
        admin.update("UPDATE CT_TRIAGE_EVENT SET STATUS_CD='APPROVED' WHERE TRIAGE_EVENT_SN=?", event);
        assertThat(worker().runBatch()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION WHERE TRIAGE_EVENT_SN=?",
                Long.class, fallback)).isEqualTo(1);
        assertCounts(event, 1, 1, 3);
    }

    @Test
    void parentRetentionAndRuntimePrivilegesProtectTheFixedAction() {

        long event = analyzed("retention");
        Instant higher = now.plus(Duration.ofDays(45)).truncatedTo(ChronoUnit.MICROS);
        admin.update("UPDATE TB_TRIAGE_FINGERPRINT SET RETAIN_UNTIL_DT=? WHERE TRIAGE_EVENT_SN=?",
                Timestamp.from(higher), event);
        worker().runBatch();
        assertThat(events.find(event).retainUntil()).isEqualTo(higher);
        assertThat(events.find(event).action().retainUntil()).isEqualTo(higher);
        assertThat(events.find(event).notification().retainUntil()).isEqualTo(higher);
        for (String sql : List.of("UPDATE CT_TRIAGE_ACTION SET ACTION_HASH_CN=ACTION_HASH_CN WHERE TRIAGE_EVENT_SN=?",
                "DELETE FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?")) {
            assertThatThrownBy(() -> jdbc.update(sql, event)).isInstanceOf(DataAccessException.class);
        }
        Candidate candidate = candidate(event);
        assertThatThrownBy(() -> admin.update(
                "UPDATE CT_TRIAGE_ACTION SET ANALYSIS_VERSION_CNT=2 WHERE TRIAGE_EVENT_SN=?",
                event)).isInstanceOf(DataAccessException.class);
        assertThat(candidate.analysisVersion()).isEqualTo(1);
    }


    @Test
    void concurrentNotificationClaimsIssueOnlyOneSendPermitAndLeaveTheBusinessStateUnchanged() throws Exception {

        long event = analyzed("notification-concurrent");
        worker().runBatch();
        var original = events.find(event);
        long id = original.notification().notificationId();
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<io.aegistriage.triage.TriageNotificationPersistence.Claim>> tasks = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                tasks.add(() -> notifications.claim(id, Duration.ofSeconds(30)));
            }
            List<io.aegistriage.triage.TriageNotificationPersistence.Claim> claims = new ArrayList<>();
            for (var future : executor.invokeAll(tasks)) {
                var claim = future.get();
                if (claim != null) {
                    claims.add(claim);
                }
            }
            assertThat(claims).hasSize(1);
            var permitted = permit(claims.getFirst());
            assertThat(permitted.attemptCount()).isEqualTo(1);
            assertThat(notifications.finish(permitted, delivery("SENT", null, null))).isTrue();
            assertThat(notifications.finish(permitted, delivery("SENT", null, null))).isFalse();
        }
        var after = events.find(event);
        assertThat(after.status()).isEqualTo(original.status());
        assertThat(after.version()).isEqualTo(original.version());
        assertThat(after.action()).isEqualTo(original.action());
        assertThat(after.analysis()).isEqualTo(original.analysis());
        assertThat(after.retainUntil()).isEqualTo(original.retainUntil());
        assertThat(after.notification().status()).isEqualTo("SENT");
        assertThat(after.notification().attemptCount()).isEqualTo(1);
        assertThat(after.notification().sentAt()).isEqualTo(now.truncatedTo(ChronoUnit.MICROS));
        assertThat(json.writeValueAsString(after)).doesNotContain("EXECUTION_ID", "webhookUrl", "CONFIG_SNAPSHOT_CN");
    }

    @Test
    void globalGateAppliesSettlementSpacingAndRetryAfterAcrossDifferentNotifications() {

        long first = analyzed("rate-first");
        long second = analyzed("rate-second");
        long third = analyzed("rate-third");
        worker().runBatch();
        long a = events.find(first).notification().notificationId();
        long b = events.find(second).notification().notificationId();
        var claim = notifications.claim(a, Duration.ofSeconds(30));
        assertThat(notifications.claim(b, Duration.ofSeconds(30))).isNull();
        var permit = permit(claim);
        now = now.plusSeconds(7); // 늦은 첫 HTTP도 결과 정산 이후 간격으로 제어.
        assertThat(notifications.finish(permit, delivery("RETRY", "RATE_LIMITED", Duration.ofSeconds(3)))).isTrue();
        assertThat(notifications.claim(b, Duration.ofSeconds(30))).isNull();
        now = now.plusSeconds(3).minusNanos(1000);
        assertThat(notifications.claim(b, Duration.ofSeconds(30))).isNull();
        now = now.plusNanos(1000);
        var next = permit(notifications.claim(b, Duration.ofSeconds(30)));
        notifications.finish(next, delivery("SENT", null, null));
        assertThat(notifications.claim(a, Duration.ofSeconds(30))).isNull();
        now = now.plusSeconds(1);
        var retry = permit(notifications.claim(a, Duration.ofSeconds(30)));
        notifications.finish(retry, delivery("RETRY", "RATE_LIMITED", Duration.ofSeconds(1)));
        now = now.plusSeconds(1);
        var last = permit(notifications.claim(a, Duration.ofSeconds(30)));
        notifications.finish(last, delivery("RETRY", "RATE_LIMITED", Duration.ofSeconds(1)));
        assertThat(notifications.claim(events.find(third).notification().notificationId(),
                Duration.ofSeconds(30))).isNull();
        now = now.plusSeconds(301);
        assertThat(notifications.claim(a, Duration.ofSeconds(30))).isNull();
        assertThat(events.find(first).notification().status()).isEqualTo("FAILED");
        assertThat(events.find(first).notification().attemptCount()).isEqualTo(3);
    }

    @Test
    void expiredPermitBecomesUnknownAndLateCompletionCannotOverwriteItOrCauseAnotherSend() {

        long event = analyzed("expired-permit");
        worker().runBatch();
        long id = events.find(event).notification().notificationId();
        var permit = permit(notifications.claim(id, Duration.ofSeconds(30)));
        now = now.plusSeconds(30);
        notifications.recoverExpired();
        assertThat(events.find(event).notification().status()).isEqualTo("UNKNOWN");
        assertThat(events.find(event).notification().errorCode()).isEqualTo("LEASE_EXPIRED");
        assertThat(notifications.finish(permit, delivery("SENT", null, null))).isFalse();
        now = now.plusSeconds(100);
        assertThat(notifications.claim(id, Duration.ofSeconds(30))).isNull();
        assertThat(events.find(event).notification().attemptCount()).isEqualTo(1);
    }

    @Test
    void disabledSourcesAndExpiredHeadsNeverSendAndDoNotStarveTheFollowingValidNotification() {

        long revoked = analyzed("revoked-notification");
        worker().runBatch();
        var claim = notifications.claim(events.find(revoked).notification().notificationId(), Duration.ofSeconds(30));
        admin.update("UPDATE TM_TRIAGE_SOURCE SET USE_YN='N',DISABLED_DT=? WHERE TRIAGE_SOURCE_SN=?",
                Timestamp.from(now), sourceId);
        assertThat(permit(claim)).isNull();
        assertThat(events.find(revoked).notification().errorCode()).isEqualTo("SOURCE_DISABLED");
        admin.update("UPDATE TM_TRIAGE_SOURCE SET USE_YN='Y',DISABLED_DT=NULL WHERE TRIAGE_SOURCE_SN=?", sourceId);
        now = now.plusSeconds(1);
        List<Long> expired = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            expired.add(analyzed("expired-head-" + index));
        }
        worker().runBatch();
        now = now.plus(Duration.ofDays(31));
        long valid = analyzed("after-expired-heads");
        worker().runBatch();
        var slack = org.mockito.Mockito.mock(SlackIncomingWebhook.class);
        org.mockito.Mockito.when(slack.send(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new SlackIncomingWebhook.Delivery(SlackIncomingWebhook.Kind.SENT, "DELIVERED", null));
        var delivery = new TriageNotificationWorker(notifications, notificationRenderer, slack,
                notificationSettings(), Clock.systemUTC());
        assertThat(delivery.runBatch()).isZero();
        assertThat(delivery.runBatch()).isEqualTo(1);
        assertThat(events.find(valid).notification().status()).isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION WHERE STATUS_CD='FAILED' "
                + "AND ERROR_CD='EVENT_EXPIRED' AND TRIAGE_EVENT_SN IN (SELECT TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT "
                + "WHERE TRIAGE_SOURCE_SN=?)", Long.class, sourceId)).isEqualTo(10);
        org.mockito.Mockito.verify(slack, org.mockito.Mockito.times(1))
                .send(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void postSendStorageFailureRollsBackAndResumesTheSameResultWithoutAnotherHttpCall() {

        long event = analyzed("post-send-storage");
        worker().runBatch();
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(notifications);
        var original = (jakarta.persistence.EntityManager) org.springframework.test.util.ReflectionTestUtils
                .getField(target, "entityManager");
        var failing = org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class,
                org.mockito.AdditionalAnswers.delegatesTo(original));
        var failures = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            original.flush();
            if (failures.getAndIncrement() == 0) {
                throw new org.springframework.dao.DataAccessResourceFailureException("synthetic post-send failure");
            }
            return null;
        }).when(failing).flush();
        org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", failing);
        try {
            assertThatThrownBy(() -> notifications.claim(
                    events.find(event).notification().notificationId(), Duration.ofSeconds(30)))
                    .isInstanceOf(DataAccessException.class);
            assertThat(events.find(event).notification().status()).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("SELECT TRIAGE_NOTIFICATION_SN FROM TB_TRIAGE_NOTIFICATION_GATE",
                    Long.class)).isNull();
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", original);
        }
        failures.set(0);
        // 선점/허가는 실제 DB로 완료한 뒤 결과 저장의 늦은 flush만 실패시킴.
        var permit = permit(notifications.claim(
                events.find(event).notification().notificationId(), Duration.ofSeconds(30)));
        org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", failing);
        try {
            assertThatThrownBy(() -> notifications.finish(permit, delivery("SENT", null, null)))
                    .isInstanceOf(DataAccessException.class);
            assertThat(events.find(event).notification().status()).isEqualTo("RUNNING");
            assertThat(notifications.finish(permit, delivery("SENT", null, null))).isTrue();
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", original);
        }
        assertThat(events.find(event).notification().status()).isEqualTo("SENT");
        assertThat(events.find(event).notification().attemptCount()).isEqualTo(1);
    }

    @Test
    void fallbackDeliveryHasNoActionAndRuntimeCannotMutateBusinessNotificationFieldsOrGateSeed() {

        long event = receive("fallback-delivery").eventId();
        analyses.finish(analyses.claim(settings.snapshot()), TriageAnalysisPersistence.Resolution.fallback("TIMEOUT"));
        var claim = notifications.claim(events.find(event).notification().notificationId(), Duration.ofSeconds(30));
        assertThat(notificationRenderer.render(claim)).contains("수동 점검").doesNotContain("CREATE_ISSUE", "0.75");
        var permit = permit(claim);
        notifications.finish(permit, delivery("UNKNOWN", "TIMEOUT", null));
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.FALLBACK_COMPLETED);
        assertThat(events.find(event).action()).isNull();
        assertThat(events.find(event).notification().status()).isEqualTo("UNKNOWN");
        for (String sql : List.of("UPDATE CT_TRIAGE_NOTIFICATION SET TARGET_REFERENCE_CN='operator-review'",
                "UPDATE CT_TRIAGE_NOTIFICATION SET RETAIN_UNTIL_DT=RETAIN_UNTIL_DT",
                "DELETE FROM TB_TRIAGE_NOTIFICATION_GATE",
                "INSERT INTO TB_TRIAGE_NOTIFICATION_GATE (TARGET_REFERENCE_CN) VALUES ('other')")) {
            assertThatThrownBy(() -> jdbc.update(sql)).isInstanceOf(DataAccessException.class);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT", Long.class)).isZero();
    }


    @Test
    void aProcessKilledAfterDurableSendPermissionRecoversAsUnknownWithoutAnotherPost() throws Exception {

        now = Instant.now().minusSeconds(600);
        long event = analyzed("killed-process");
        worker().runBatch();
        long id = events.find(event).notification().notificationId();
        String executable = java.nio.file.Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        Process process = new ProcessBuilder(executable, "-cp", System.getProperty("aegis.test.classpath"),
                NotificationCrashProcess.class.getName(), Long.toString(id))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertThat(process.waitFor(45, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertThat(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            }
        }
        assertThat(events.find(event).notification().status()).isEqualTo("RUNNING");
        now = now.plusSeconds(90);
        notifications.recoverExpired();
        assertThat(events.find(event).notification().status()).isEqualTo("UNKNOWN");
        assertThat(events.find(event).notification().attemptCount()).isEqualTo(1);
        assertThat(notifications.claim(id, Duration.ofSeconds(30))).isNull();
    }


    @Test
    void retryAfterRestartReusesTheFrozenBytesDespiteNewOccurrencesAndChangedCurrentTargets() {

        long event = analyzed("frozen-retry");
        worker().runBatch();
        long id = events.find(event).notification().notificationId();
        var first = permit(notifications.claim(id, Duration.ofSeconds(30)));
        String payload = first.payloadJson();
        String hash = first.payloadHash();
        notifications.finish(first, delivery("RETRY", "RATE_LIMITED", Duration.ofSeconds(1)));
        receive("new-occurrence-after-rate");
        now = now.plusSeconds(1);
        var restarted = notifications.claim(id, Duration.ofSeconds(30));
        assertThat(restarted.message().occurrenceCount()).isEqualTo(2);
        var emptyAi = new org.springframework.boot.context.properties.bind.Binder(
                new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
                    Map.of("aegis.ai.enabled", "false")))
                .bind("aegis.ai", org.springframework.boot.context.properties.bind.Bindable.of(TriageAiSettings.class))
                .get();
        assertThat(new TriageNotificationRenderer(snapshots, emptyAi, notificationSettings()).render(restarted))
                .isEqualTo(payload);
        assertThat(restarted.payloadHash()).isEqualTo(hash);
        notifications.finish(restarted, delivery("FAILED", "SYNTHETIC_STOP", null));
        assertThat(events.find(event).occurrenceCount()).isEqualTo(2);
        assertThat(events.find(event).version()).isEqualTo(2);
    }

    @Test
    void corruptFrozenHashIsFailedWithoutSendingOrChangingTheStoredAnalysis() {

        long event = analyzed("corrupt-frozen-hash");
        worker().runBatch();
        long id = events.find(event).notification().notificationId();
        var first = permit(notifications.claim(id, Duration.ofSeconds(30)));
        notifications.finish(first, delivery("RETRY", "RATE_LIMITED", Duration.ofSeconds(1)));
        admin.update("UPDATE CT_TRIAGE_NOTIFICATION SET PAYLOAD_HASH_CN=? WHERE TRIAGE_NOTIFICATION_SN=?",
                "0".repeat(64), id);
        now = now.plusSeconds(1);
        var slack = org.mockito.Mockito.mock(SlackIncomingWebhook.class);
        assertThat(new TriageNotificationWorker(notifications, notificationRenderer, slack,
                notificationSettings(), Clock.systemUTC()).runBatch()).isZero();
        assertThat(events.find(event).notification().status()).isEqualTo("FAILED");
        assertThat(events.find(event).notification().errorCode()).isEqualTo("STORED_NOTIFICATION_INVALID");
        org.mockito.Mockito.verifyNoInteractions(slack);
    }

    private io.aegistriage.triage.TriageNotificationPersistence.Claim permit(
            io.aegistriage.triage.TriageNotificationPersistence.Claim claim) {

        return notifications.authorize(notifications.freeze(claim, notificationRenderer.render(claim)));
    }

    private TriageNotificationSettings notificationSettings() {

        return new TriageNotificationSettings(true,
                "https://hooks.slack.com/services/TTEST/BTEST/synthetic_secret", Duration.ofSeconds(3),
                Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(1));
    }

    private io.aegistriage.triage.TriageNotificationPersistence.Outcome delivery(
            String kind, String reason, Duration retry) {

        return new io.aegistriage.triage.TriageNotificationPersistence.Outcome(
                io.aegistriage.triage.TriageNotificationPersistence.Result.valueOf(kind), reason, retry);
    }

    private long analyzed(String occurrence) {

        now = now.plusSeconds(600);
        long event = receive(occurrence).eventId();
        var work = analyses.claim(settings.snapshot());
        String stored = jdbc.queryForObject("SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?",
                String.class, event);
        var context = new TriageAnalysisContext(new TriageEvidence(fingerprints), Map.of(), Set.of(),
                new TriageAnalysisContext.Limits()).select(stored, false, List.of(), text -> 100, 0);
        admin.update("UPDATE CT_TRIAGE_ANALYSIS_JOB SET CONTEXT_CN=? WHERE TRIAGE_EVENT_SN=?",
                context.contextJson(), event);
        assertThat(analyses.finish(work, new TriageAnalysisPersistence.Resolution(false, null, RESULT))).isTrue();
        return event;
    }

    private Candidate candidate(long event) {

        return admin.queryForObject("""
                SELECT event.TRIAGE_EVENT_SN,analysis.TRIAGE_ANALYSIS_SN,analysis.ANALYSIS_VERSION_CNT,
                       analysis.RESULT_CN,job.CONTEXT_CN,job.CONFIG_SNAPSHOT_CN
                FROM CT_TRIAGE_EVENT event JOIN CT_TRIAGE_ANALYSIS analysis
                ON analysis.TRIAGE_EVENT_SN=event.TRIAGE_EVENT_SN
                JOIN CT_TRIAGE_ANALYSIS_JOB job ON job.TRIAGE_ANALYSIS_JOB_SN=analysis.TRIAGE_ANALYSIS_JOB_SN
                WHERE event.TRIAGE_EVENT_SN=?
                """, (row, number) -> new Candidate(row.getLong(1), row.getLong(2), row.getLong(3),
                        row.getString(4), row.getString(5), row.getString(6)), event);
    }

    private String analysis(long event) {

        return jdbc.queryForObject("SELECT RESULT_CN FROM CT_TRIAGE_ANALYSIS WHERE TRIAGE_EVENT_SN=?",
                String.class, event);
    }

    private TriageEventService.Receipt receive(String occurrence) {

        var input = json.createObjectNode().put("source", sourceCode).put("service", "sadari-api")
                .put("environment", "prod").put("sourceEventId", occurrence).put("occurredAt", now.toString())
                .put("eventType", "UNHANDLED_EXCEPTION");
        input.set("exception", json.readTree("""
                {"type":"java.lang.RuntimeException","message":"connection failed",
                 "stackTrace":["at org.our.sadari.Database.connect(Database.java:12)"]}
                """));
        var credentials = new TriageAccessFilter.Credentials(sourceId, TriageApiSettings.sha256(key), key,
                sourceCode, "sadari-api", "prod");
        return events.receive(payloads.parse(input.toString().getBytes(StandardCharsets.UTF_8), null, credentials),
                sourceId, credentials.keyHash);
    }

    private TriageApprovalWorker worker() {

        return new TriageApprovalWorker(approvals, snapshots, settings, clock);
    }

    private void assertCounts(long event, long action, long notification, long history) {

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event))
                .isEqualTo(action);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(notification);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event))
                .isEqualTo(history);
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing isolated integration-test setting: " + name);
        }
        return value;
    }
}

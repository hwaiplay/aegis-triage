package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import io.aegistriage.triage.AnalysisFixtureCleanup;
import io.aegistriage.triage.TriageAnalysisPersistence;
import io.aegistriage.triage.TriageApprovalPersistence;
import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageEvent;
import io.aegistriage.triage.TriageNotificationPersistence;
import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import io.aegistriage.triage.TriageStatus;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {"aegis.ai.enabled=false", "aegis.decision.enabled=true", "aegis.notification.enabled=false", "aegis.approval.enabled=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("db")
class TriageDecisionIntegrationTests {

    private static final String OPERATOR = "synthetic_operator_token_for_task5a_tests_only";
    private static final String KEY = "synthetic-task4a-key";
    private static final String RESULT = """
            {"schemaVersion":"1","summary":"장애 검토","severity":"HIGH","rootCause":"연결 확인",
             "evidence":[{"stackFrameIndexes":[0]}],"confidence":0.75,
             "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
             "parameters":{"title":"장애 검토","description":"수동 확인"}}}
            """;
    private final JsonMapper json = JsonMapper.builder().build();
    @Autowired private TriageEventService events;
    @Autowired private TriageDecisionService decisions;
    @Autowired private io.aegistriage.triage.TriageDecisionPersistence decisionStore;
    @Autowired private TriageDecisionSettings decisionSettings;
    @Autowired private TriageDecisionPayload decisionPayloads;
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
        registry.add("aegis.decision.sources", () -> "T5A_TEST,T5A_OTHER");
        registry.add("aegis.decision.operator-id", () -> "operator-t5a");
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
        sourceCode = "T5A_TEST";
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
    void retiredDecisionKeyCannotBeAppliedToAnotherPendingEvent() {

        long first = pending("retired-decision");
        assertThat(decisions.decide(command(first, false, "retained-key", "확인")).status()).isEqualTo("REJECTED");
        // 실제 API의 원자 guard는 보존하고 자기 결정 내용/참조 이력만 제거합니다.
        admin.update("DELETE FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=? "
                + "AND TRIAGE_ACTION_DECISION_SN IS NOT NULL", first);
        admin.update("DELETE FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?", first);
        long originalSource = sourceId;
        String originalCode = sourceCode;
        String originalKey = key;
        try {
            sourceCode = "T5A_OTHER";
            key = KEY + UUID.randomUUID().toString().replace("-", "");
            sourceId = new TransactionTemplate(manager).execute(tx -> sources.save(
                    TriageSource.register(sourceCode, "sadari-api", TriageApiSettings.sha256(key), now)).getId());
            long other = pending("fresh-other-source-decision");
            assertThatThrownBy(() -> decisions.decide(command(other, true, "retained-key", "확인")))
                    .isInstanceOf(ApiFailure.class).hasMessage("TRIAGE_STATE_CONFLICT");
            assertThat(events.find(other).status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
            assertThat(admin.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_REPLAY_GUARD "
                    + "WHERE DOMAIN_CD='DECISION' AND TRIAGE_SOURCE_SN=?", Long.class, originalSource)).isEqualTo(1);
        } finally {
            if (sourceId != originalSource) {
                cleanupOwnedRows();
            }
            sourceId = originalSource;
            sourceCode = originalCode;
            key = originalKey;
        }
    }

    @Test
    void approvalAndExactReplayReturnOneDurableDecisionAndWaitingWithoutExternalExecution() throws Exception {

        long event = pending("approve");
        var before = events.find(event);
        now = now.plus(Duration.ofDays(2));
        String body = decisionBody(event, "검토 " + OPERATOR + " user@example.com");
        var first = post(event, true, "approve-key", body, OPERATOR);
        assertThat(first.statusCode()).isEqualTo(202);
        var replay = post(event, true, "approve-key", body, OPERATOR);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(json.readTree(replay.body())).isEqualTo(json.readTree(first.body()));
        var after = events.find(event);
        assertThat(after.status()).isEqualTo(TriageStatus.APPROVED);
        assertThat(after.version()).isEqualTo(3);
        assertThat(after.action().executionStatus()).isEqualTo("WAITING");
        assertThat(after.action().actionVersion()).isEqualTo(1);
        assertThat(after.analysis()).isEqualTo(before.analysis());
        assertThat(after.action().proposal()).isEqualTo(before.action().proposal());
        assertThat(after.notification()).isEqualTo(before.notification());
        assertThat(after.retainUntil()).isEqualTo(now.truncatedTo(ChronoUnit.MICROS).plus(Duration.ofDays(30)));
        assertThat(jdbc.queryForObject("SELECT REASON_CN FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?",
                String.class, event)).doesNotContain(OPERATOR, "user@example.com");
        assertDecision(event, 1, 4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT", Long.class)).isZero();
    }

    @Test
    void notificationClaimReadsCurrentActionAfterWaitingForApprovalCommit() throws Exception {

        assertCurrentNotificationAfterDecision(true);
    }

    @Test
    void notificationClaimReadsCurrentActionAfterWaitingForRejectionCommit() throws Exception {

        assertCurrentNotificationAfterDecision(false);
    }

    private void assertCurrentNotificationAfterDecision(boolean approve) throws Exception {

        long event = pending("notification-current-action");
        long notification = jdbc.queryForObject("SELECT TRIAGE_NOTIFICATION_SN FROM CT_TRIAGE_NOTIFICATION "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, event);
        var decision = command(event, approve, "notification-current-action", "합성 검토");
        EntityManager shared = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        CountDownLatch snapshotRead = new CountDownLatch(1);
        EntityManager intercepted = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(),
                new Class<?>[] {EntityManager.class}, (proxy, method, arguments) -> {
                    try {
                        Object result = method.invoke(shared, arguments);
                        if (method.getName().equals("find") && arguments.length == 2
                                && arguments[0] == TriageEvent.class) {
                            snapshotRead.countDown();
                        }
                        return result;
                    } catch (InvocationTargetException exception) {
                        throw exception.getCause();
                    }
                });
        var store = new TriageNotificationPersistence(intercepted, manager, clock);
        try (var executor = Executors.newSingleThreadExecutor()) {
            AtomicReference<java.util.concurrent.Future<TriageNotificationPersistence.Claim>> result =
                    new AtomicReference<>();
            new TransactionTemplate(manager).executeWithoutResult(transaction -> {
                shared.find(TriageSource.class, sourceId, LockModeType.PESSIMISTIC_WRITE);
                result.set(executor.submit(() -> store.claim(notification, Duration.ofSeconds(30))));
                try {
                    assertThat(snapshotRead.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("NOTIFICATION_TEST_INTERRUPTED");
                }
                decisions.decide(decision);
            });
            var claim = result.get().get(15, TimeUnit.SECONDS);
            var current = events.find(event);
            assertThat(claim).isNotNull();
            assertThat(claim.message().eventStatus()).isEqualTo(approve ? "APPROVED" : "REJECTED");
            assertThat(claim.message().eventVersion()).isEqualTo(current.version());
            assertThat(claim.message().actionVersion()).isEqualTo(current.action().actionVersion()).isEqualTo(1);
            assertThat(claim.message().actionId()).isEqualTo(current.action().actionId());
            assertThat(claim.payloadJson()).isNull();
            assertDecision(event, 1, 4);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT", Long.class)).isZero();
        }
    }

    @Test
    void rejectionAtTheSameMicrosecondAndLongerRetentionStillIncrementsExactlyOneActionVersion() throws Exception {

        long event = pending("reject-same-time");
        Instant longer = now.plus(Duration.ofDays(45)).truncatedTo(ChronoUnit.MICROS);
        admin.update("UPDATE TB_TRIAGE_FINGERPRINT SET RETAIN_UNTIL_DT=? WHERE TRIAGE_EVENT_SN=?",
                Timestamp.from(longer), event);
        admin.update("UPDATE CT_TRIAGE_ACTION SET RETAIN_UNTIL_DT=? WHERE TRIAGE_EVENT_SN=?",
                Timestamp.from(longer), event);
        var result = post(event, false, "reject-key", decisionBody(event, "반려"), OPERATOR);
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.REJECTED);
        assertThat(events.find(event).action().actionVersion()).isEqualTo(1);
        assertThat(events.find(event).action().executionStatus()).isEqualTo("NOT_REQUESTED");
        assertThat(events.find(event).retainUntil()).isEqualTo(longer);
        assertDecision(event, 1, 4);
    }

    @Test
    void authenticationAndSourceAuthorizationPrecedeMalformedBodyAndNeverWrite() throws Exception {

        long event = pending("permission");
        assertThat(post(event, true, "key", "malformed private input", "wrong").statusCode()).isEqualTo(401);
        var scoped = new TriageDecisionService(decisionStore,
                new TriageDecisionSettings(true, "operator-t5a", Set.of("OTHER")), snapshots, settings);
        assertThatThrownBy(() -> scoped.authorize(event)).isInstanceOfSatisfying(ApiFailure.class,
                failure -> assertThat(failure.reason).isEqualTo(ApiFailure.Reason.FORBIDDEN));
        assertThat(post(event, true, "key", "malformed private input", OPERATOR).statusCode()).isEqualTo(400);
        assertThat(post(event, true, "key", "x".repeat(8193), OPERATOR).statusCode()).isEqualTo(413);
        assertDecision(event, 0, 3);
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
    }

    @Test
    void staleIdentifiersAndChangedOriginalReasonCannotBypassTerminalOrIdempotencyChecks() throws Exception {

        long event = pending("conflicts");
        String body = decisionBody(event, "password=first-secret");
        for (String invalid : List.of(body.replace("\"expectedVersion\":2", "\"expectedVersion\":1"),
                body.replace("\"analysisVersion\":1", "\"analysisVersion\":2"),
                body.replace("\"actionId\":" + events.find(event).action().actionId(), "\"actionId\":999999"))) {
            assertThat(post(event, true, UUID.randomUUID().toString(), invalid, OPERATOR).statusCode()).isEqualTo(409);
        }
        assertThat(post(event, true, "same-key", body, OPERATOR).statusCode()).isEqualTo(202);
        assertThat(post(event, true, "same-key", decisionBody(event, "password=other-secret"), OPERATOR).statusCode())
                .isEqualTo(409);
        assertThat(post(event, false, "same-key", body, OPERATOR).statusCode()).isEqualTo(409);
        assertThat(post(event, true, "new-key", body, OPERATOR).statusCode()).isEqualTo(409);
        assertDecision(event, 1, 4);
    }

    @Test
    void revokedSourceAndRemovedTargetBlockApprovalButStillAllowRejectionOfTheUnchangedProposal() {

        long event = pending("revoked");
        String original = analysis(event);
        admin.update("UPDATE TM_TRIAGE_SOURCE SET USE_YN='N',DISABLED_DT=? WHERE TRIAGE_SOURCE_SN=?",
                Timestamp.from(now), sourceId);
        var emptyAi = new org.springframework.boot.context.properties.bind.Binder(
                new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
                    Map.of("aegis.ai.enabled", "false")))
                .bind("aegis.ai", org.springframework.boot.context.properties.bind.Bindable.of(TriageAiSettings.class))
                .get();
        var current = new TriageDecisionService(decisionStore, decisionSettings, snapshots, emptyAi);
        assertThatThrownBy(() -> current.decide(command(event, true, "revoked-key", "확인")))
                .isInstanceOfSatisfying(ApiFailure.class,
                    failure -> assertThat(failure.reason).isEqualTo(ApiFailure.Reason.STATE_CONFLICT));
        assertThat(current.decide(command(event, false, "reject-revoked", "실행하지 않음")).status())
                .isEqualTo("REJECTED");
        assertThat(analysis(event)).isEqualTo(original);
    }

    @Test
    void eightConcurrentCopiesReplayOneDecisionAndOppositeNewDecisionsConflict() throws Exception {

        long event = pending("eight");
        var command = command(event, true, "concurrent-key", "확인");
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<io.aegistriage.triage.TriageDecisionPersistence.Receipt>> tasks = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                tasks.add(() -> decisions.decide(command));
            }
            int fresh = 0;
            for (var future : executor.invokeAll(tasks)) {
                var receipt = future.get();
                assertThat(receipt.status()).isEqualTo("APPROVED");
                fresh += receipt.replayed() ? 0 : 1;
            }
            assertThat(fresh).isEqualTo(1);
        }
        assertDecision(event, 1, 4);
        long opposite = pending("opposite-race");
        var approve = command(opposite, true, "approve-race", "확인");
        var reject = command(opposite, false, "reject-race", "반려");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var latch = new java.util.concurrent.CountDownLatch(2);
            List<Callable<Integer>> calls = List.of(() -> raced(approve, latch), () -> raced(reject, latch));
            List<Integer> statuses = new ArrayList<>();
            for (var future : executor.invokeAll(calls)) {
                statuses.add(future.get());
            }
            assertThat(statuses.stream().filter(value -> value == 409).count()).isEqualTo(1);
            assertThat(statuses.stream().filter(value -> value == 200 || value == 202).count()).isEqualTo(1);
        }
        assertDecision(opposite, 1, 4);
    }

    @Test
    void theSameGlobalActorKeyAcrossDifferentSourcesHasOneWinnerAndOneSafeConflict() throws Exception {

        long first = pending("source-first");
        long previousSource = sourceId;
        String previousCode = sourceCode;
        String previousKey = key;
        long other = new TransactionTemplate(manager).execute(tx -> sources.save(
                TriageSource.register("T5A_OTHER", "sadari-api", TriageApiSettings.sha256("other-key"), now)).getId());
        try {
            sourceId = other;
            sourceCode = "T5A_OTHER";
            key = "other-key";
            long second = pending("source-second");
            var a = command(first, true, "global-key", "확인");
            var b = command(second, true, "global-key", "확인");
            try (var executor = Executors.newFixedThreadPool(2)) {
                var latch = new java.util.concurrent.CountDownLatch(2);
                List<Callable<Integer>> calls = List.of(() -> raced(a, latch), () -> raced(b, latch));
                List<Integer> statuses = new ArrayList<>();
                for (var future : executor.invokeAll(calls)) {
                    statuses.add(future.get());
                }
                assertThat(statuses).containsExactlyInAnyOrder(202, 409);
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION WHERE ACTOR_ID=?",
                    Long.class, decisionSettings.operatorId())).isEqualTo(1);
            assertThat(List.of(events.find(first).status(), events.find(second).status()))
                    .containsExactlyInAnyOrder(TriageStatus.APPROVED, TriageStatus.PENDING_APPROVAL);
        } finally {
            sourceId = other;
            cleanupOwnedRows();
            sourceId = previousSource;
            sourceCode = previousCode;
            key = previousKey;
        }
    }

    @Test
    void aLateHistoryFailureRollsBackDecisionActionEventAndCanResumeWithoutExternalCalls() {

        long event = pending("rollback");
        var request = command(event, true, "rollback-key", "확인");
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(decisionStore);
        var original = (jakarta.persistence.EntityManager) org.springframework.test.util.ReflectionTestUtils
                .getField(target, "entityManager");
        var failing = org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class,
                org.mockito.AdditionalAnswers.delegatesTo(original));
        org.mockito.Mockito.doAnswer(invocation -> {
            Object value = invocation.getArgument(0);
            if (value.getClass().getSimpleName().equals("TriageEventState")) {
                throw new org.springframework.dao.DataAccessResourceFailureException("synthetic history failure");
            }
            original.persist(value);
            return null;
        }).when(failing).persist(org.mockito.ArgumentMatchers.any());
        org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", failing);
        try {
            assertThatThrownBy(() -> decisions.decide(request)).isInstanceOf(DataAccessException.class);
            assertDecision(event, 0, 3);
            assertThat(events.find(event).status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
            assertThat(events.find(event).action().actionVersion()).isZero();
            assertThat(events.find(event).action().executionStatus()).isEqualTo("NOT_REQUESTED");
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", original);
        }
        assertThat(decisions.decide(request).status()).isEqualTo("APPROVED");
        assertDecision(event, 1, 4);
    }

    @Test
    void replayAfterNewServiceAndKeyRotationUsesStoredResultAndMissingHistoricalKeyIsUnavailable() {

        long event = pending("rotation");
        String body = decisionBody(event, "확인");
        var first = decisions.decide(command(event, true, "rotate-key", "확인"));
        var rotated = new TriageDecisionPayload(new TriageApiSettings(TriageApiSettings.sha256(OPERATOR), "k2",
                Map.of("k1", "c".repeat(64), "k2", "d".repeat(64)), Set.of()), decisionSettings);
        var restarted = new TriageDecisionService(decisionStore, decisionSettings, snapshots, settings);
        var replay = restarted.decide(rotated.parse(body.getBytes(StandardCharsets.UTF_8), "rotate-key", event,
                true, OPERATOR));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.decisionId()).isEqualTo(first.decisionId());
        var missing = new TriageDecisionPayload(new TriageApiSettings(TriageApiSettings.sha256(OPERATOR), "k2",
                Map.of("k2", "d".repeat(64)), Set.of()), decisionSettings);
        assertThatThrownBy(() -> restarted.decide(missing.parse(body.getBytes(StandardCharsets.UTF_8),
                "rotate-key", event, true, OPERATOR))).isInstanceOfSatisfying(ApiFailure.class,
                    failure -> assertThat(failure.reason).isEqualTo(ApiFailure.Reason.UNAVAILABLE));
        var expiredReplay = command(event, true, "rotate-key", "확인");
        now = events.find(event).retainUntil();
        assertThatThrownBy(() -> restarted.decide(expiredReplay))
                .isInstanceOfSatisfying(ApiFailure.class,
                    failure -> assertThat(failure.reason).isEqualTo(ApiFailure.Reason.STATE_CONFLICT));
    }

    @Test
    void immutableAuditsAndFixedProposalColumnsRemainProtectedAfterDecision() {

        long event = pending("privileges");
        decisions.decide(command(event, false, "privilege-key", "확인"));
        for (String sql : List.of("UPDATE TH_TRIAGE_ACTION_DECISION SET REASON_CN='changed'",
                "DELETE FROM TH_TRIAGE_ACTION_DECISION",
                "UPDATE CT_TRIAGE_ACTION SET ACTION_HASH_CN=ACTION_HASH_CN",
                "UPDATE CT_TRIAGE_ACTION SET ACTION_SNAPSHOT_CN=ACTION_SNAPSHOT_CN")) {
            assertThatThrownBy(() -> jdbc.update(sql)).isInstanceOf(DataAccessException.class);
        }
        assertThatThrownBy(() -> admin.update("UPDATE TH_TRIAGE_EVENT_STATE SET TRIAGE_ACTION_DECISION_SN=999999 "
                + "WHERE TRIAGE_EVENT_SN=? AND STATUS_CD='REJECTED'", event)).isInstanceOf(DataAccessException.class);
    }

    @Test
    void nonPendingEventsAndTamperedStoredProposalsCannotReceiveEitherDecision() throws Exception {

        long received = receive("not-analyzed").eventId();
        String request = "{\"expectedVersion\":0,\"analysisVersion\":1,\"actionId\":999,\"reason\":\"검토\"}";
        assertThat(post(received, true, "received-key", request, OPERATOR).statusCode()).isEqualTo(409);
        analyses.finish(analyses.claim(settings.snapshot()), TriageAnalysisPersistence.Resolution.fallback("TIMEOUT"));
        assertThat(post(received, false, "fallback-key", request, OPERATOR).statusCode()).isEqualTo(409);
        long duplicate = receive("duplicated").eventId();
        assertThat(events.find(duplicate).status()).isEqualTo(TriageStatus.DUPLICATED);
        assertThat(post(duplicate, true, "duplicate-key", request, OPERATOR).statusCode()).isEqualTo(409);
        long pending = pending("tampered");
        admin.update("UPDATE CT_TRIAGE_ACTION SET ACTION_HASH_CN=? WHERE TRIAGE_EVENT_SN=?", "0".repeat(64), pending);
        for (boolean approve : new boolean[] {true, false}) {
            assertThatThrownBy(() -> decisions.decide(command(pending, approve, "tamper-" + approve, "확인")))
                    .isInstanceOfSatisfying(ApiFailure.class,
                        failure -> assertThat(failure.reason).isEqualTo(ApiFailure.Reason.STATE_CONFLICT));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION", Long.class)).isZero();
    }

    private int raced(io.aegistriage.triage.TriageDecisionPersistence.Command command,
            java.util.concurrent.CountDownLatch latch) throws Exception {

        latch.countDown();
        assertThat(latch.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        try {
            return decisions.decide(command).status().equals("APPROVED") ? 202 : 200;
        } catch (ApiFailure failure) {
            return failure.reason.status;
        }
    }

    private long pending(String occurrence) {

        long id = analyzed(occurrence);
        worker().runBatch();
        return id;
    }

    private String decisionBody(long event, String reason) {

        return json.writeValueAsString(json.createObjectNode().put("expectedVersion", 2)
                .put("analysisVersion", 1).put("actionId", events.find(event).action().actionId()).put("reason", reason));
    }

    private io.aegistriage.triage.TriageDecisionPersistence.Command command(
            long event, boolean approve, String key, String reason) {

        return decisionPayloads.parse(decisionBody(event, reason).getBytes(StandardCharsets.UTF_8),
                key, event, approve, OPERATOR);
    }

    private HttpResponse<String> post(long event, boolean approve, String key, String body, String token)
            throws Exception {

        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                    + "/api/v1/triage/events/" + event + (approve ? "/approvals" : "/rejections")))
                    .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private void assertDecision(long event, long decisions, long history) {

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(decisions);
        assertCounts(event, 1, 1, history);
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

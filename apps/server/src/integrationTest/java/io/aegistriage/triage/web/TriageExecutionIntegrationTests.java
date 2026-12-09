package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.aegistriage.triage.AnalysisFixtureCleanup;
import io.aegistriage.triage.TriageAnalysisPersistence;
import io.aegistriage.triage.TriageApprovalPersistence;
import io.aegistriage.triage.TriageApprovalPersistence.Candidate;
import io.aegistriage.triage.TriageDecisionPersistence;
import io.aegistriage.triage.TriageExecutionPersistence;
import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import io.aegistriage.triage.TriageStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {"aegis.ai.enabled=false", "aegis.decision.enabled=true",
        "aegis.execution.enabled=false", "aegis.notification.enabled=false", "aegis.approval.enabled=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("db")
class TriageExecutionIntegrationTests {

    private static final String SOURCE = "T5BC_TEST";
    private static final String OPERATOR = "synthetic_t5bc_operator_for_tests_only";
    private static final String KEY = "synthetic_t5bc_webhook_only";
    private static final String TOKEN = "synthetic_t5bc_github_only";
    private static final String RESULT = """
            {"schemaVersion":"1","summary":"장애 검토","severity":"HIGH","rootCause":"연결 확인",
             "evidence":[{"stackFrameIndexes":[0]}],"confidence":0.75,
             "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
             "parameters":{"title":"정제 오류 확인","description":"정제 근거만 검토"}}}
            """;
    private final JsonMapper json = JsonMapper.builder().build();
    @Autowired private TriageEventService events;
    @Autowired private WebhookPayload payloads;
    @Autowired private TriageSourceRepository sources;
    @Autowired private TriageAnalysisPersistence analyses;
    @Autowired private TriageApprovalPersistence approvals;
    @Autowired private TriageApprovalSnapshot snapshots;
    @Autowired private TriageDecisionService decisions;
    @Autowired private TriageDecisionPersistence decisionStore;
    @Autowired private TriageDecisionPayload decisionPayloads;
    @Autowired private TriageDecisionSettings decisionSettings;
    @Autowired private TriageExecutionSettings executionSettings;
    @Autowired private TriageExecutionPersistence executions;
    @Autowired private io.aegistriage.triage.TriageNotificationPersistence notifications;
    @Autowired private TriageNotificationRenderer notificationRenderer;
    @Autowired private TriageAiSettings ai;
    @Autowired private FingerprintV1 fingerprints;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @MockitoBean private Clock clock;
    @LocalServerPort private int port;
    private JdbcTemplate admin;
    private Instant now;
    private long sourceId;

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
        registry.add("aegis.ai.targets", () -> "sample-tracker");
        registry.add("aegis.decision.sources", () -> SOURCE);
        registry.add("aegis.execution.sources", () -> SOURCE);
        registry.add("aegis.execution.target-ref", () -> "sample-tracker");
        registry.add("aegis.execution.repository", () -> "sample/issues-test");
        registry.add("aegis.execution.repository-id", () -> "123");
        registry.add("aegis.execution.token", () -> TOKEN);
    }

    @BeforeEach
    void prepare() {

        now = Instant.parse("2037-01-01T00:00:00Z");
        when(clock.instant()).thenAnswer(invocation -> now);
        admin = new JdbcTemplate(new DriverManagerDataSource(required("AEGIS_TEST_DB_URL"),
                required("AEGIS_TEST_MIGRATION_USERNAME"), required("AEGIS_TEST_MIGRATION_PASSWORD")));
        admin.update("UPDATE TB_TRIAGE_EXECUTION_GATE SET ACTIVE_EXECUTION_SN=NULL,LEASE_UNTIL_DT=NULL,"
                + "NEXT_PERMIT_DT=NULL,UTC_DAY_DT=NULL,PERMIT_CNT=0");
        admin.update("UPDATE TB_TRIAGE_NOTIFICATION_GATE SET NEXT_ALLOWED_DT='1970-01-01 00:00:00' "
                + "WHERE TRIAGE_NOTIFICATION_SN IS NULL");
        sourceId = new TransactionTemplate(manager).execute(tx -> sources.save(
                TriageSource.register(SOURCE, "sadari-api", TriageApiSettings.sha256(KEY), now)).getId());
    }

    @AfterEach
    void cleanup() {

        AnalysisFixtureCleanup.forSource(admin, sourceId);
        admin.update("DELETE history FROM TH_TRIAGE_EVENT_STATE history JOIN CT_TRIAGE_EVENT event "
                + "ON event.TRIAGE_EVENT_SN=history.TRIAGE_EVENT_SN WHERE event.TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("UPDATE CT_TRIAGE_EVENT SET TRIAGE_FINGERPRINT_SN=NULL WHERE TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("DELETE FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN=?", sourceId);
        admin.update("DELETE FROM TM_TRIAGE_ACTION_TARGET WHERE TARGET_REFERENCE_CN='sample-tracker'");
    }

    @Test
    void humanHttpApprovalCommitsBeforeOneRealAdapterPostAndReplayNeverChangesItsOriginalReceipt() throws Exception {

        long event = pending("normal", true);
        String body = decisionBody(event);
        JsonNode approved;
        try (HttpClient client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                    + "/api/v1/triage/events/" + event + "/approvals"))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + OPERATOR)
                    .header("Idempotency-Key", "normal-key").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(202);
            approved = json.readTree(response.body());
        }
        assertThat(executions.view(event).status()).isEqualTo("WAITING");
        assertThat(events.find(event).action().proposal().path("snapshotVersion").asText()).isEqualTo("2");
        AtomicInteger posts = new AtomicInteger();
        AtomicReference<String> sent = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String response;
            int status;
            if (exchange.getRequestMethod().equals("GET")) {
                // 커밋 후 네트워크: 다른 연결이 같은 출처 잠금을 즉시 얻을 수 있음.
                admin.queryForObject("SELECT TRIAGE_SOURCE_SN FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN=? "
                        + "FOR UPDATE", Long.class, sourceId);
                status = 200;
                response = "{\"id\":123,\"node_id\":\"R_TEST_123\",\"full_name\":\"sample/issues-test\",\"has_issues\":true,"
                        + "\"archived\":false,\"disabled\":false}";
            } else {
                posts.incrementAndGet();
                sent.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                assertThat(exchange.getRequestURI().getPath()).isEqualTo("/graphql");
                JsonNode request = json.readTree(sent.get());
                assertThat(request.at("/variables/input/repositoryId").asText()).isEqualTo("R_TEST_123");
                status = 200;
                response = "{\"data\":{\"createIssue\":{\"clientMutationId\":\""
                        + request.at("/variables/input/clientMutationId").asText()
                        + "\",\"issue\":{\"number\":7,\"url\":\"https://github.com/sample/issues-test/issues/7\","
                        + "\"repository\":{\"id\":\"R_TEST_123\"}}}}}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        var enabled = enabledSettings();
        try (GitHubIssues github = new GitHubIssues(enabled, clock,
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"))) {
            var worker = new TriageExecutionWorker(executions, snapshots, enabled, decisionSettings, ai, github);
            now = now.plusSeconds(2);
            assertThat(worker.runBatch()).isEqualTo(1);
            assertThat(worker.runBatch()).isZero();
            assertThat(new TriageExecutionWorker(executions, snapshots, enabled, decisionSettings, ai, github)
                    .runBatch()).isZero();
        } finally {
            server.stop(0);
        }
        assertThat(posts).hasValue(1);
        assertThat(json.readTree(sent.get()).at("/variables/input/title").asText()).isEqualTo("정제 오류 확인");
        assertThat(sent.get()).doesNotContain(TOKEN, OPERATOR, KEY);
        var current = events.find(event);
        assertThat(current.status()).isEqualTo(TriageStatus.APPROVED);
        assertThat(current.version()).isEqualTo(3);
        assertThat(current.action().actionVersion()).isEqualTo(3);
        assertThat(current.action().execution().issueNumber()).isEqualTo(7);
        assertThat(current.action().execution().status()).isEqualTo("SUCCEEDED");
        var replay = decisions.decide(decisionPayloads.parse(body.getBytes(StandardCharsets.UTF_8),
                "normal-key", event, true, OPERATOR));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.executionStatus()).isEqualTo("WAITING");
        assertThat(replay.actionVersion()).isEqualTo(1);
        assertThat(replay.decisionId()).isEqualTo(approved.path("decisionId").longValue());
        assertThat(current.retainUntil()).isEqualTo(now.plus(Duration.ofDays(30)));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(4);
    }

    @Test
    void legacyUnsafeActionIsNotifiedOnceAsReviewOnlyAndCanBeRejectedButNeverApproved() throws Exception {

        long event = analyzed("legacy-review", RESULT.replace("정제 오류 확인", "Inspect @oncall"));
        Candidate original = candidate(event);
        var fixed = snapshots.prepare(original, "");
        var worker = new TriageApprovalWorker(approvals, snapshots, ai, clock);
        assertThat(worker.runBatch()).isEqualTo(1);
        assertThat(worker.runBatch()).isZero();
        assertThat(new TriageApprovalWorker(approvals, snapshots, ai, clock).runBatch()).isZero();
        assertThat(approvals.prepare(original, snapshots.prepareNew(original, ""))).isTrue();
        var view = events.find(event);
        assertThat(view.status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
        assertThat(view.version()).isEqualTo(2);
        assertThat(view.action().blockReason()).isEqualTo("ACTION_REVIEW_ONLY");
        assertThat(view.action().proposal().has("snapshotVersion")).isFalse();
        assertThat(view.action().proposal().at("/parameters/title").asText()).isEqualTo("Inspect @oncall");
        assertThat(view.action().actionHash()).isEqualTo(fixed.hash());
        assertThat(candidate(event)).isEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(3);
        now = now.plusSeconds(2);
        var claim = notifications.claim(view.notification().notificationId(), Duration.ofSeconds(30));
        assertThat(claim).isNotNull();
        assertThat(notificationRenderer.render(claim)).contains("ACTION_REVIEW_ONLY", "승인·외부 실행 불가", "반려 가능")
                .doesNotContain("@oncall");
        String body = decisionBody(event);
        try (HttpClient client = HttpClient.newHttpClient()) {
            var get = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                    + "/api/v1/triage/events/" + event)).header("Authorization", "Bearer " + OPERATOR).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(get.statusCode()).isEqualTo(200);
            assertThat(json.readTree(get.body()).at("/action/blockReason").asText()).isEqualTo("ACTION_REVIEW_ONLY");
            assertThat(httpDecision(client, event, "approvals", "review-approve", body).statusCode()).isEqualTo(409);
            assertThat(events.find(event).status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?",
                    Long.class, event)).isZero();
            var rejected = httpDecision(client, event, "rejections", "review-reject", body);
            assertThat(rejected.statusCode()).isEqualTo(200);
            var replay = httpDecision(client, event, "rejections", "review-reject", body);
            assertThat(replay.statusCode()).isEqualTo(200);
            assertThat(json.readTree(replay.body()).path("decisionId"))
                    .isEqualTo(json.readTree(rejected.body()).path("decisionId"));
        }
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.REJECTED);
        assertThat(events.find(event).action().actionHash()).isEqualTo(fixed.hash());
        assertThat(events.find(event).action().proposal().at("/parameters/title").asText())
                .isEqualTo("Inspect @oncall");
        assertThat(candidate(event)).isEqualTo(original);
        assertThat(executions.view(event)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ACTION_EXECUTION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(1);
    }

    @Test
    void completedLegacyMentionApprovalStillReplaysItsOriginalReceiptWithoutNewPermission() throws Exception {

        long event = analyzed("legacy-approved-review", RESULT.replace("정제 오류 확인", "Inspect @oncall"));
        Candidate original = candidate(event);
        assertThat(approvals.prepare(original, snapshots.prepare(original, ""))).isTrue();
        String body = decisionBody(event);
        var command = decisionPayloads.parse(body.getBytes(StandardCharsets.UTF_8), "old-approved-key", event,
                true, OPERATOR);
        // 변경 전 허용되던 v1 결정을 준비하고 새 정책의 완료 재전송 호환성을 확인
        var prior = decisionStore.decide(command, decisionSettings.authority(), review -> true);
        assertThat(prior.status()).isEqualTo("APPROVED");
        var replay = decisions.decide(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.decisionId()).isEqualTo(prior.decisionId());
        assertThat(replay.version()).isEqualTo(prior.version());
        assertThat(replay.executionStatus()).isEqualTo("WAITING");
        try (HttpClient client = HttpClient.newHttpClient()) {
            var response = httpDecision(client, event, "approvals", "old-approved-key", body);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json.readTree(response.body()).path("decisionId").longValue()).isEqualTo(prior.decisionId());
        }
        assertThat(executions.view(event)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(4);
        assertThat(candidate(event)).isEqualTo(original);
    }

    @Test
    void oldV1ApprovalsAndRejectedV2ActionsNeverGetAnExecutionIntent() {

        long old = pending("legacy", false);
        decisions.decide(command(old, true, "legacy-key"));
        assertThat(events.find(old).action().executionStatus()).isEqualTo("WAITING");
        assertThat(executions.view(old)).isNull();
        long rejected = pending("reject", true);
        decisions.decide(command(rejected, false, "reject-key"));
        assertThat(events.find(rejected).status()).isEqualTo(TriageStatus.REJECTED);
        assertThat(executions.view(rejected)).isNull();
        assertThat(executions.candidates()).isEmpty();
    }

    @Test
    void competingWorkersReceiveOnePermitAndLateOrRepeatedResultsCannotOverwriteIt() throws Exception {

        long event = approve("race");
        long id = executions.view(event).executionId();
        List<TriageExecutionPersistence.Permit> permits = new ArrayList<>();
        CountDownLatch ready = new CountDownLatch(8);
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<TriageExecutionPersistence.Permit>> tasks = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                tasks.add(() -> {
                    ready.countDown();
                    assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                    return claim(id, 10);
                });
            }
            for (var future : pool.invokeAll(tasks)) {
                var permit = future.get();
                if (permit != null) { permits.add(permit); }
            }
        }
        assertThat(permits).hasSize(1);
        assertThat(executions.complete(permits.getFirst(), new TriageExecutionPersistence.Result(
                "SUCCEEDED", "ISSUE_CREATED", 7L))).isTrue();
        assertThat(executions.complete(permits.getFirst(), new TriageExecutionPersistence.Result(
                "FAILED", "PROVIDER_REJECTED", null))).isFalse();
        assertThat(executions.view(event).issueNumber()).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT PERMIT_CNT FROM TB_TRIAGE_EXECUTION_GATE", Integer.class)).isEqualTo(1);
    }

    @Test
    void expiredPermitRecoversOnlyToUnknownAndNeverIssuesAnotherWritePermit() {

        long event = approve("expire");
        var permit = claim(executions.view(event).executionId(), 10);
        now = permit.deadline();
        assertThat(claim(permit.id(), 10)).isNull();
        assertThat(executions.view(event).status()).isEqualTo("UNKNOWN");
        assertThat(executions.complete(permit, new TriageExecutionPersistence.Result(
                "SUCCEEDED", "ISSUE_CREATED", 7L))).isFalse();
        assertThat(claim(permit.id(), 10)).isNull();
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.APPROVED);
    }

    @Test
    void processDeathAfterCommittedPermitRecoversWithoutASecondProviderPermission() throws Exception {

        long event = approve("process-crash");
        long id = executions.view(event).executionId();
        var output = java.nio.file.Files.createTempFile("aegis-execution-crash-", ".log");
        Process process = null;
        try {
            String javaExecutable = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
            process = new ProcessBuilder(javaExecutable, "-cp", System.getProperty("aegis.test.classpath"),
                    ExecutionCrashProcess.class.getName(), Long.toString(id), now.toString())
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            assertThat(process.waitFor(90, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
            assertThat(executions.view(event).status()).isEqualTo("RUNNING");
            now = now.plusSeconds(30);
            assertThat(claim(id, 10)).isNull();
            assertThat(executions.view(event).status()).isEqualTo("UNKNOWN");
            assertThat(claim(id, 10)).isNull();
            assertThat(jdbc.queryForObject("SELECT PERMIT_CNT FROM TB_TRIAGE_EXECUTION_GATE", Integer.class))
                    .isEqualTo(1);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
            java.nio.file.Files.deleteIfExists(output);
        }
    }

    @Test
    void expiredHigherIdExecutionIsRecoveredBeforeTenOlderWaitingRows() {

        long last = 0;
        for (int index = 0; index < 11; index++) {
            last = approve("priority-" + index);
        }
        var permit = claim(executions.view(last).executionId(), 100);
        now = permit.deadline();
        assertThat(executions.candidates().getFirst()).isEqualTo(permit.id());
        assertThat(claim(permit.id(), 100)).isNull();
        assertThat(executions.view(last).status()).isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT ACTIVE_EXECUTION_SN FROM TB_TRIAGE_EXECUTION_GATE", Long.class)).isNull();
    }

    @Test
    void revokedSourceExpiredRetentionAndRevokedRoleFailWithoutAWritePermit() {

        for (String mode : List.of("source", "retention", "role", "actor")) {
            long event = approve("revoke-" + mode);
            if (mode.equals("source")) {
                admin.update("UPDATE TM_TRIAGE_SOURCE SET USE_YN='N',DISABLED_DT=LAST_UPDT_DT "
                        + "WHERE TRIAGE_SOURCE_SN=?", sourceId);
            } else if (mode.equals("retention")) {
                now = events.find(event).retainUntil();
            }
            var authority = new TriageExecutionPersistence.Authority(
                    mode.equals("actor") ? "revoked-operator" : decisionSettings.operatorId(),
                    !mode.equals("role"), Set.of(SOURCE));
            assertThat(executions.claim(executions.view(event).executionId(), authority, Duration.ofSeconds(30), 10,
                    review -> true)).isNull();
            assertThat(executions.view(event).status()).isEqualTo("FAILED");
            if (mode.equals("actor")) {
                assertThat(executions.view(event).reasonCode()).isEqualTo("ACTOR_AUTHORITY_REVOKED");
            }
            assertThat(jdbc.queryForObject("SELECT PERMIT_CNT FROM TB_TRIAGE_EXECUTION_GATE", Integer.class)).isZero();
            admin.update("UPDATE TM_TRIAGE_SOURCE SET USE_YN='Y',DISABLED_DT=NULL WHERE TRIAGE_SOURCE_SN=?", sourceId);
        }
    }

    @Test
    void dailyPermissionLimitAndClockRollbackCannotResetTheCounter() {

        long first = approve("daily-first");
        long second = approve("daily-second");
        var permit = claim(executions.view(first).executionId(), 1);
        executions.complete(permit, new TriageExecutionPersistence.Result("FAILED", "PROVIDER_REJECTED", null));
        now = now.plusSeconds(1);
        assertThat(claim(executions.view(second).executionId(), 1)).isNull();
        assertThat(executions.view(second).reasonCode()).isEqualTo("DAILY_LIMIT");
        long third = approve("clock-backward");
        admin.update("UPDATE TB_TRIAGE_EXECUTION_GATE SET UTC_DAY_DT=DATE_ADD(UTC_DAY_DT,INTERVAL 1 DAY)");
        assertThat(claim(executions.view(third).executionId(), 100)).isNull();
        assertThat(executions.view(third).reasonCode()).isEqualTo("CLOCK_ROLLBACK");
        assertThat(jdbc.queryForObject("SELECT PERMIT_CNT FROM TB_TRIAGE_EXECUTION_GATE", Integer.class)).isEqualTo(1);
    }

    @Test
    void nextUtcDayGetsANewBoundedAllowanceWithoutResettingPriorDecisions() {

        long first = approve("utc-first");
        var permit = claim(executions.view(first).executionId(), 1);
        executions.complete(permit, new TriageExecutionPersistence.Result("FAILED", "PROVIDER_REJECTED", null));
        now = now.plus(Duration.ofDays(1));
        long second = approve("utc-next-day");
        assertThat(claim(executions.view(second).executionId(), 1)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT PERMIT_CNT FROM TB_TRIAGE_EXECUTION_GATE", Integer.class)).isEqualTo(1);
        assertThat(executions.view(first).status()).isEqualTo("FAILED");
        assertThat(events.find(first).status()).isEqualTo(TriageStatus.APPROVED);
    }

    @Test
    void targetChangeAfterApprovalBlocksTheRealWorkerBeforeAnyProviderCall() {

        long event = approve("worker-revoked-target");
        var other = new TriageExecutionSettings(true, "sample-tracker", "other/repo", 999, TOKEN, Set.of(SOURCE), 10,
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(10));
        var changed = new TriageApprovalSnapshot(fingerprints, other, executions);
        var github = org.mockito.Mockito.mock(GitHubIssues.class);
        var worker = new TriageExecutionWorker(executions, changed, other, decisionSettings, ai, github);
        assertThat(worker.runBatch()).isZero();
        org.mockito.Mockito.verifyNoInteractions(github);
        assertThat(executions.view(event).status()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT PERMIT_CNT FROM TB_TRIAGE_EXECUTION_GATE", Integer.class)).isZero();
    }

    @Test
    void executionAndRegistryViewsAreBatchedForBothSmallAndLargeEventPages() {

        pending("page-first", true);
        pending("page-second", true);
        var statistics = entityManagerFactory.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        boolean original = statistics.isStatisticsEnabled();
        try {
            statistics.setStatisticsEnabled(true);
            statistics.clear();
            assertThat(events.list(null, 100, null).items()).hasSize(2);
            long small = statistics.getPrepareStatementCount();
            for (int index = 0; index < 8; index++) { pending("page-more-" + index, true); }
            statistics.clear();
            assertThat(events.list(null, 100, null).items()).hasSize(10);
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(small);
        } finally {
            statistics.setStatisticsEnabled(original);
        }
    }

    @Test
    void permanentRegistryPreventsRemappingButAWithdrawnTargetStillAllowsHumanRejection() {

        long event = pending("registry", true);
        var binding = executionSettings.binding();
        assertThat(executions.register(executionSettings.targetRef(), binding.provider(), "other/repo#999",
                binding.registryRevision())).isFalse();
        var other = new TriageExecutionSettings(false, "sample-tracker", "other/repo", 999, "", Set.of(), 10,
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(10));
        var changed = new TriageApprovalSnapshot(fingerprints, other, executions);
        assertThatThrownBy(() -> changed.prepareNew(candidate(event), ""))
                .isInstanceOf(TriageApprovalSnapshot.InvalidSnapshot.class);
        var withdrawn = new TriageDecisionService(decisionStore, decisionSettings, changed, ai);
        assertThatThrownBy(() -> withdrawn.decide(command(event, true, "withdrawn-approve")))
                .isInstanceOf(ApiFailure.class);
        assertThat(withdrawn.decide(command(event, false, "withdrawn-reject")).status()).isEqualTo("REJECTED");
        assertThat(executions.view(event)).isNull();
    }

    @Test
    void tailFailureRollsBackApprovalAuditAndExecutionIntentTogether() {

        long event = pending("approval-rollback", true);
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(decisionStore);
        EntityManager original = (EntityManager) org.springframework.test.util.ReflectionTestUtils
                .getField(target, "entityManager");
        EntityManager failing = org.mockito.Mockito.mock(EntityManager.class,
                org.mockito.AdditionalAnswers.delegatesTo(original));
        org.mockito.Mockito.doAnswer(invocation -> {
            Object value = invocation.getArgument(0);
            if (value.getClass().getSimpleName().equals("TriageEventState")) {
                throw new org.springframework.dao.DataAccessResourceFailureException("synthetic tail failure");
            }
            original.persist(value);
            return null;
        }).when(failing).persist(org.mockito.ArgumentMatchers.any());
        org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", failing);
        try {
            assertThatThrownBy(() -> decisions.decide(command(event, true, "rollback-key")))
                    .isInstanceOf(DataAccessException.class);
            assertThat(executions.view(event)).isNull();
            assertThat(events.find(event).status()).isEqualTo(TriageStatus.PENDING_APPROVAL);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?",
                    Long.class, event)).isZero();
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", original);
        }
        decisions.decide(command(event, true, "rollback-key"));
        assertThat(executions.view(event).status()).isEqualTo("WAITING");
    }

    @Test
    void resultStorageRollbackCanRetryOnlyTheSameResultWithoutChangingApprovedEventHistory() {

        long event = approve("result-rollback");
        var permit = claim(executions.view(event).executionId(), 10);
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(executions);
        EntityManager original = (EntityManager) org.springframework.test.util.ReflectionTestUtils
                .getField(target, "entityManager");
        EntityManager failing = org.mockito.Mockito.mock(EntityManager.class,
                org.mockito.AdditionalAnswers.delegatesTo(original));
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic commit"))
                .when(failing).flush();
        org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", failing);
        var result = new TriageExecutionPersistence.Result("SUCCEEDED", "ISSUE_CREATED", 7L);
        try {
            assertThatThrownBy(() -> executions.complete(permit, result)).isInstanceOf(DataAccessException.class);
            assertThat(executions.view(event).status()).isEqualTo("RUNNING");
            assertThat(events.find(event).action().executionStatus()).isEqualTo("RUNNING");
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", original);
        }
        assertThat(executions.complete(permit, result)).isTrue();
        assertThat(events.find(event).version()).isEqualTo(3);
        assertThat(executions.view(event).status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void executionScopeConstraintsAndColumnPrivilegesProtectTheApprovedSnapshot() {

        long first = approve("scope-first");
        long second = approve("scope-second");
        long secondDecision = jdbc.queryForObject("SELECT TRIAGE_ACTION_DECISION_SN FROM TH_TRIAGE_ACTION_DECISION "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, second);
        assertThatThrownBy(() -> admin.update("UPDATE CT_TRIAGE_ACTION_EXECUTION SET TRIAGE_ACTION_DECISION_SN=? "
                + "WHERE TRIAGE_EVENT_SN=?", secondDecision, first)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> admin.update("UPDATE CT_TRIAGE_ACTION_EXECUTION SET STATUS_CD='SUCCEEDED',"
                + "RUN_ID_CN=?,VERSION_CNT=2,EXTERNAL_ISSUE_SN=NULL WHERE TRIAGE_EVENT_SN=?",
                UUID.randomUUID().toString(), first)).isInstanceOf(DataAccessException.class);
        for (String sql : List.of("UPDATE TM_TRIAGE_ACTION_TARGET SET DESTINATION_ID_CN=DESTINATION_ID_CN",
                "DELETE FROM TM_TRIAGE_ACTION_TARGET", "UPDATE CT_TRIAGE_ACTION_EXECUTION SET ACTION_HASH_CN=ACTION_HASH_CN",
                "DELETE FROM CT_TRIAGE_ACTION_EXECUTION", "INSERT INTO TB_TRIAGE_EXECUTION_GATE "
                    + "(TRIAGE_EXECUTION_GATE_SN) VALUES(2)")) {
            assertThatThrownBy(() -> jdbc.update(sql)).isInstanceOf(DataAccessException.class);
        }
    }

    private long approve(String occurrence) {

        long event = pending(occurrence, true);
        decisions.decide(command(event, true, occurrence + "-key"));
        return event;
    }

    private long pending(String occurrence, boolean bound) {

        long event = analyzed(occurrence, RESULT);
        Candidate candidate = candidate(event);
        var proposal = bound ? snapshots.prepareNew(candidate, "") : snapshots.prepare(candidate, "");
        assertThat(approvals.prepare(candidate, proposal)).isTrue();
        return event;
    }

    private long analyzed(String occurrence, String result) {

        now = now.plusSeconds(600);
        var input = json.createObjectNode().put("source", SOURCE).put("service", "sadari-api")
                .put("environment", "prod").put("sourceEventId", occurrence).put("occurredAt", now.toString())
                .put("eventType", "UNHANDLED_EXCEPTION");
        input.set("exception", json.readTree("""
                {"type":"java.lang.RuntimeException","message":"connection failed",
                 "stackTrace":["at org.our.sadari.Database.connect(Database.java:12)"]}
                """));
        var credentials = new TriageAccessFilter.Credentials(sourceId, TriageApiSettings.sha256(KEY), KEY,
                SOURCE, "sadari-api", "prod");
        long event = events.receive(payloads.parse(input.toString().getBytes(StandardCharsets.UTF_8), null, credentials),
                sourceId, credentials.keyHash).eventId();
        var work = analyses.claim(ai.snapshot());
        String stored = jdbc.queryForObject("SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?",
                String.class, event);
        var context = new TriageAnalysisContext(new TriageEvidence(fingerprints), Map.of(), Set.of(),
                new TriageAnalysisContext.Limits()).select(stored, false, List.of(), text -> 100, 0);
        admin.update("UPDATE CT_TRIAGE_ANALYSIS_JOB SET CONTEXT_CN=? WHERE TRIAGE_EVENT_SN=?",
                context.contextJson(), event);
        assertThat(analyses.finish(work, new TriageAnalysisPersistence.Resolution(false, null, result))).isTrue();
        return event;
    }

    private HttpResponse<String> httpDecision(HttpClient client, long event, String operation, String key,
            String body) throws Exception {

        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/api/v1/triage/events/" + event + "/" + operation))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + OPERATOR)
                .header("Idempotency-Key", key).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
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

    private String decisionBody(long event) {

        return json.writeValueAsString(json.createObjectNode().put("expectedVersion", 2).put("analysisVersion", 1)
                .put("actionId", events.find(event).action().actionId()).put("reason", "정제 고정 제안을 확인했습니다."));
    }

    private TriageDecisionPersistence.Command command(long event, boolean approved, String key) {

        return decisionPayloads.parse(decisionBody(event).getBytes(StandardCharsets.UTF_8), key, event, approved, OPERATOR);
    }

    private TriageExecutionPersistence.Permit claim(long id, int limit) {

        return executions.claim(id, new TriageExecutionPersistence.Authority(decisionSettings.operatorId(),
                true, Set.of(SOURCE)),
                Duration.ofSeconds(30), limit, review -> snapshots.executable(snapshots.safeView(
                    review.actionJson(), review.actionHash(), "")) && snapshots.matches(
                        new Candidate(review.eventId(), review.analysisId(), review.analysisVersion(),
                            review.resultJson(), review.contextJson(), review.configJson()),
                        review.actionJson(), review.actionHash(), ""));
    }

    private TriageExecutionSettings enabledSettings() {

        return new TriageExecutionSettings(true, "sample-tracker", "sample/issues-test", 123, TOKEN,
                Set.of(SOURCE), 10, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(10));
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing isolated test setting: " + name);
        }
        return value;
    }
}

package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.aegistriage.triage.AnalysisFixtureCleanup;
import io.aegistriage.triage.TriageAnalysisPersistence;
import io.aegistriage.triage.TriageAnalysisPersistence.Resolution;
import io.aegistriage.triage.TriageAnalysisPersistence.Work;
import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import io.aegistriage.triage.TriageStatus;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest(properties = {"aegis.ai.enabled=false", "aegis.decision.enabled=false", "aegis.notification.enabled=false", "aegis.approval.enabled=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("db")
class TriageAnalysisIntegrationTests {

    private static final AtomicInteger DAY = new AtomicInteger();
    private static final String OPERATOR = "synthetic_operator_token_for_task3c_tests_only";
    @org.springframework.boot.test.web.server.LocalServerPort private int port;
    private static final String KEY = "synthetic-analysis-webhook-key";
    private static final String VALID = """
            {"schemaVersion":"1","summary":"연결 장애 password=private-password","severity":"HIGH",
             "rootCause":"수동 점검이 필요합니다.","evidence":[{"stackFrameIndexes":[0]}],"confidence":0.75,
             "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
             "parameters":{"title":"연결 장애","description":"운영자 확인 후 검토"}}}
            """;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Long> sourceIds = new ArrayList<>();
    @Autowired private TriageEventService events;
    @Autowired private WebhookPayload payloads;
    @Autowired private TriageSourceRepository sources;
    @MockitoSpyBean private TriageAnalysisPersistence persistence;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private TriageApiSettings api;
    @Autowired private FingerprintV1 fingerprints;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private Clock clock;
    private JdbcTemplate admin;
    private TransactionTemplate transactions;
    private TriageAiSettings settings;
    private OpenAiResponses provider;
    private Instant initial;
    private Instant now;
    private long sourceId;
    private String key;
    private String sourceCode;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {

        String url = required("AEGIS_TEST_DB_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test_[a-f0-9]{10}\\?.*")) {
            throw new IllegalArgumentException("Only an explicitly isolated loopback test DB is allowed");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> required("AEGIS_TEST_DB_USERNAME"));
        registry.add("spring.datasource.password", () -> required("AEGIS_TEST_DB_PASSWORD"));
        registry.add("aegis.triage.operator-token-hash", () -> TriageApiSettings.sha256(OPERATOR));
        registry.add("aegis.triage.active-key-id", () -> "k1");
        registry.add("aegis.triage.payload-keys.k1", () -> "c".repeat(64));
    }

    @BeforeEach
    void prepare() {

        initial = Instant.parse("2035-01-01T00:00:00Z").plusSeconds(DAY.getAndIncrement() * 86400L);
        now = initial;
        when(clock.instant()).thenAnswer(invocation -> now);
        admin = new JdbcTemplate(new DriverManagerDataSource(required("AEGIS_TEST_DB_URL"),
                required("AEGIS_TEST_MIGRATION_USERNAME"), required("AEGIS_TEST_MIGRATION_PASSWORD")));
        transactions = new TransactionTemplate(manager);
        settings = settings(Map.of());
        provider = mock(OpenAiResponses.class);
        when(provider.count(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(100);
        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(generation(VALID));
        sourceId = source();
        sourceCode = sources.findById(sourceId).orElseThrow().getSourceCode();
    }

    @AfterEach
    void removeOnlyOwnedFixtures() {

        for (long id : sourceIds) {
            AnalysisFixtureCleanup.forSource(admin, id);
            admin.update("""
                    DELETE history FROM TH_TRIAGE_EVENT_STATE history
                    JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = history.TRIAGE_EVENT_SN
                    WHERE event.TRIAGE_SOURCE_SN = ?
                    """, id);
            admin.update("UPDATE CT_TRIAGE_EVENT SET TRIAGE_FINGERPRINT_SN = NULL WHERE TRIAGE_SOURCE_SN = ?", id);
            admin.update("DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?", id);
            admin.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ?", id);
            admin.update("DELETE FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN = ?", id);
        }
        // 이 클래스 전용 미래 기간만 제거. 업무 정리 또는 다른 테스트의 원장을 초기화하지 않음.
        admin.update("DELETE FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD <> 'GLOBAL' AND PERIOD_STARTED_DT >= ?",
                Timestamp.from(Instant.parse("2035-01-01T00:00:00Z")));
    }

    @Test
    void usesTheActualHttpAdapterAndPersistsOneSafeAnalysisWithHistoryAndReadProjection() throws Exception {

        long event = receive("first", "connection unavailable").eventId();
        AtomicInteger counts = new AtomicInteger();
        AtomicInteger generations = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            boolean count = exchange.getRequestURI().getPath().endsWith("/input_tokens");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT WHERE STATUS_CD='RESERVED'",
                    Long.class)).isEqualTo(1);
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(request).doesNotContain("private-password", KEY);
            String response;
            if (count) {
                counts.incrementAndGet();
                response = "{\"object\":\"response.input_tokens\",\"input_tokens\":100}";
            } else {
                generations.incrementAndGet();
                response = json.createObjectNode().put("id", "resp_synthetic").put("status", "completed")
                        .put("model", "gpt-6-luna")
                        .set("output", json.readTree("[{\"type\":\"message\",\"role\":\"assistant\","
                                + "\"status\":\"completed\","
                                + "\"content\":[{\"type\":\"output_text\",\"text\":"
                                + json.writeValueAsString(VALID) + "}]}]"))
                        .toString();
                ObjectNode envelope = (ObjectNode) json.readTree(response);
                envelope.set("usage", json.readTree("{\"input_tokens\":100,\"output_tokens\":50}"));
                response = envelope.toString();
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (OpenAiResponses http = new OpenAiResponses(settings, Clock.systemUTC(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()))) {
            now = now.plusSeconds(5);
            assertThat(worker(http).runOne()).isTrue();
        } finally {
            server.stop(0);
        }
        assertThat(counts.get()).isEqualTo(1);
        assertThat(generations.get()).isEqualTo(1);
        var view = events.find(event);
        assertThat(view.status()).isEqualTo(TriageStatus.ANALYZED);
        assertThat(view.analysis().kind()).isEqualTo("AI");
        assertThat(view.analysis().result().toString()).contains("***").doesNotContain("private-password");
        var request = java.net.http.HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/api/v1/triage/events/" + event)).header("Authorization", "Bearer " + OPERATOR).GET().build();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json.readTree(response.body()).at("/analysis/kind").stringValue()).isEqualTo("AI");
            assertThat(response.body()).doesNotContain("_triageEvidence", "private-password", KEY,
                    "synthetic-provider-secret", "contextJson", "reserved");
        }
        assertThat(view.action()).isNull();
        assertThat(view.notification()).isNull();
        assertThat(view.analysis().provenance().path("model").stringValue()).isEqualTo("gpt-6-luna");
        assertThat(view.analysis().provenance().path("promptVersion").stringValue())
                .isEqualTo(OpenAiResponses.promptVersion());
        JsonNode snapshot = json.readTree(jdbc.queryForObject(
                "SELECT CONFIG_SNAPSHOT_CN FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?", String.class, event));
        assertThat(snapshot.path("promptVersion").stringValue()).isEqualTo(OpenAiResponses.promptVersion());
        assertThat(snapshot.path("schemaVersion").stringValue()).isEqualTo("1");
        assertThat(snapshot.path("evaluationVersion").stringValue()).isEqualTo("contract-v1");
        assertThat(json.writeValueAsString(view)).doesNotContain("_triageEvidence", "CONFIG_SNAPSHOT_CN",
                "CONTEXT_CN", "synthetic-provider-secret");
        assertThat(events.list(null, 100, null).items()).anySatisfy(item -> {
            if (item.eventId() == event) {
                assertThat(item.analysis()).isNotNull();
            }
        });
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?",
                String.class, event)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION", Long.class)).isZero();
        assertThat(view.retainUntil()).isEqualTo(now.plus(Duration.ofDays(30)));
        assertThat(jdbc.queryForObject("SELECT RESERVED_AMT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='DAY'",
                java.math.BigDecimal.class)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT SPENT_AMT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='DAY'",
                java.math.BigDecimal.class)).isEqualByComparingTo("0.00003500");
    }

    @Test
    void onlyNewRepresentativesQueueAndReplaysConflictsAndFingerprintDuplicatesNeverCreateJobs() {

        var first = receive("same", "connection unavailable");
        assertThat(receive("same", "connection unavailable").replayed()).isTrue();
        assertThatThrownBy(() -> receive("same", "different error")).isInstanceOf(ApiFailure.class);
        assertThat(receive("other", "connection unavailable").status()).isEqualTo(TriageStatus.DUPLICATED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_JOB", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT TRIAGE_EVENT_SN FROM CT_TRIAGE_ANALYSIS_JOB", Long.class))
                .isEqualTo(first.eventId());
        assertThat(new TriageAnalysisWorker(persistence, settings(Map.of("enabled", "false")),
                fingerprints, api, provider, clock).runOne()).isFalse();
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
    }

    @Test
    void fallbackOnlyCompletesOnceWithoutProviderAttemptsOrPeriodBudgetsAndKeepsDuplicatesUnprocessed() {

        long event = receive("fallback-only", "connection unavailable").eventId();
        assertThat(receive("fallback-only", "connection unavailable").replayed()).isTrue();
        assertThatThrownBy(() -> receive("fallback-only", "different failure")).isInstanceOf(ApiFailure.class);
        long duplicate = receive("fallback-duplicate", "connection unavailable").eventId();
        settings = settings(Map.of("enabled", "false", "fallback-only", "true", "api-key", "", "targets", ""));
        assertThat(worker(provider).runOne()).isTrue();
        assertThat(worker(provider).runOne()).isFalse();
        var result = events.find(event);
        assertThat(result.status()).isEqualTo(TriageStatus.FALLBACK_COMPLETED);
        assertThat(result.version()).isEqualTo(1);
        assertThat(result.analysis().kind()).isEqualTo("FALLBACK");
        assertThat(result.analysis().fallbackReasonCode()).isEqualTo("AI_DISABLED");
        assertThat(result.analysis().result().toString()).contains("AI 분석 비활성", "manualReviewRequired")
                .doesNotContain("confidence", "suggestedAction", "synthetic-provider-secret");
        assertThat(result.action()).isNull();
        assertThat(result.notification().status()).isEqualTo("PENDING");
        assertThat(events.find(duplicate).status()).isEqualTo(TriageStatus.DUPLICATED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT ATTEMPT_CNT FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?",
                Integer.class, event)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD <> 'GLOBAL'",
                Long.class)).isZero();
        verify(persistence, never()).reserve(any(), any(), anyInt());
        verifyNoInteractions(provider);
    }

    @Test
    void fallbackOnlyHonorsSourceRevocationAndCreatesNoPaidReservation() {

        long event = receive("fallback-disabled", "connection unavailable").eventId();
        transactions.executeWithoutResult(tx -> sources.findById(sourceId).orElseThrow().disable(now));
        settings = settings(Map.of("enabled", "false", "fallback-only", "true"));
        assertThat(worker(provider).runOne()).isTrue();
        assertThat(events.find(event).analysis().fallbackReasonCode()).isEqualTo("SOURCE_DISABLED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT", Long.class)).isZero();
        verifyNoInteractions(provider);
    }

    @Test
    void fallbackOnlySkipsExpiredEventsWithoutAnalysisOrNotification() {

        long event = receive("fallback-expired", "connection unavailable").eventId();
        now = now.plus(Duration.ofDays(31));
        settings = settings(Map.of("enabled", "false", "fallback-only", "true"));
        assertThat(worker(provider).runOne()).isFalse();
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?",
                String.class, event)).isEqualTo("RECEIVED");
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?",
                String.class, event)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION", Long.class)).isZero();
        verifyNoInteractions(provider);
    }

    @Test
    void fallbackOnlyRecoveryPreservesLegacySnapshotAndUnknownReservationWithoutCallingAgain() {

        long event = receive("fallback-recovery", "connection unavailable").eventId();
        Work claimed = persistence.claim(settings.snapshot());
        persistence.reserve(claimed, settings.snapshot(), 1);
        ObjectNode legacySnapshot = (ObjectNode) json.readTree(jdbc.queryForObject(
                "SELECT CONFIG_SNAPSHOT_CN FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?", String.class, event));
        legacySnapshot.put("promptVersion", "triage-v1");
        admin.update("UPDATE CT_TRIAGE_ANALYSIS_JOB SET CONFIG_SNAPSHOT_CN=? WHERE TRIAGE_EVENT_SN=?",
                json.writeValueAsString(legacySnapshot), event);
        String originalSnapshot = jdbc.queryForObject(
                "SELECT CONFIG_SNAPSHOT_CN FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?", String.class, event);
        now = now.plus(settings.snapshot().claimLease()).plusSeconds(1);
        settings = settings(Map.of("enabled", "false", "fallback-only", "true"));
        assertThat(worker(provider).runOne()).isTrue();
        assertThat(events.find(event).analysis().fallbackReasonCode()).isEqualTo("LLM_RESULT_UNKNOWN");
        assertThat(events.find(event).analysis().provenance().path("promptVersion").stringValue())
                .isEqualTo("triage-v1");
        assertThat(jdbc.queryForObject(
                "SELECT CONFIG_SNAPSHOT_CN FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?", String.class, event))
                .isEqualTo(originalSnapshot);
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_ATTEMPT", String.class))
                .isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT RESERVED_AMT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='DAY'",
                java.math.BigDecimal.class)).isEqualByComparingTo(settings.snapshot().maxCost());
        verifyNoInteractions(provider);
    }

    @Test
    void fallbackOnlyLateHistoryFailureRollsBackAllFinalStateAndAllowsTheSameClaimToFinish() {

        long event = receive("fallback-rollback", "connection unavailable").eventId();
        settings = settings(Map.of("enabled", "false", "fallback-only", "true"));
        admin.update("""
                INSERT INTO TH_TRIAGE_EVENT_STATE
                    (TRIAGE_EVENT_SN,EVENT_VERSION_CNT,PREVIOUS_STATUS_CD,STATUS_CD,REASON_CD,ACTOR_TYPE_CD,
                     ACTOR_ID,FRST_REGIST_DT)
                VALUES (?,1,'RECEIVED','FALLBACK_COMPLETED','SYNTHETIC_FAILURE','SYSTEM','test-fixture',?)
                """, event, Timestamp.from(now));
        assertThatThrownBy(() -> worker(provider).runOne()).isInstanceOf(DataAccessException.class);
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.RECEIVED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_JOB", String.class))
                .isEqualTo("RUNNING");
        var claimed = org.mockito.ArgumentCaptor.forClass(Work.class);
        verify(persistence, times(2)).finish(claimed.capture(), any());
        admin.update("DELETE FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=? AND EVENT_VERSION_CNT=1", event);
        assertThat(persistence.finish(claimed.getValue(), Resolution.fallback("AI_DISABLED"))).isTrue();
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.FALLBACK_COMPLETED);
        assertThat(events.find(event).analysis().fallbackReasonCode()).isEqualTo("AI_DISABLED");
        verify(persistence, never()).reserve(any(), any(), anyInt());
        verifyNoInteractions(provider);
    }

    @Test
    void newUnsafeActionTextFallsBackOnceWithANotificationInsteadOfCreatingAnUnusableAnalysis() {

        for (String title : List.of("Inspect @oncall", "Inspect\u0001details")) {
            now = now.plusSeconds(600);
            long event = receive("unsafe-" + title.hashCode(), "connection unavailable").eventId();
            ObjectNode result = (ObjectNode) json.readTree(VALID);
            ((ObjectNode) result.at("/suggestedAction/parameters")).put("title", title);
            when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any()))
                    .thenReturn(generation(json.writeValueAsString(result)));
            assertThat(worker(provider).runOne()).isTrue();
            var view = events.find(event);
            assertThat(view.status()).isEqualTo(TriageStatus.FALLBACK_COMPLETED);
            assertThat(view.analysis().kind()).isEqualTo("FALLBACK");
            assertThat(view.analysis().fallbackReasonCode()).isEqualTo("ACTION_NOT_ALLOWED");
            assertThat(view.action()).isNull();
            assertThat(view.notification().kind()).isEqualTo("FALLBACK");
            assertThat(view.notification().status()).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("SELECT ATTEMPT_CNT FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?",
                    Integer.class, event)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION WHERE TRIAGE_EVENT_SN=?",
                    Long.class, event)).isEqualTo(1);
            assertThat(worker(provider).runOne()).isFalse();
        }
        verify(provider, times(2)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        verify(provider, never()).generate(anyString(), any(), org.mockito.ArgumentMatchers.eq(true), anyString(), any());
    }

    @Test
    void formatCorrectionGetsTwoDurableReservationsAndRepeatedFailureGetsOneFallbackIntent() {

        long event = receive("format", "connection unavailable").eventId();
        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any()))
                .thenReturn(generation("{}"), generation(VALID));
        worker(provider).runOne();
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.ANALYZED);
        verify(provider, times(2)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(jdbc.queryForObject("SELECT ATTEMPT_CNT FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?",
                Integer.class, event)).isEqualTo(2);
        now = now.plusSeconds(600);
        long failed = receive("repeated", "connection unavailable").eventId();
        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any())).thenReturn(generation("{}"));
        worker(provider).runOne();
        assertThat(events.find(failed).status()).isEqualTo(TriageStatus.FALLBACK_COMPLETED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION WHERE TRIAGE_EVENT_SN=?",
                Long.class, failed)).isEqualTo(1);
        assertThat(worker(provider).runOne()).isFalse();
        assertThat(events.find(failed).analysis().result().toString()).doesNotContain("suggestedAction", "confidence");
    }

    @Test
    void sourceRevocationBetweenCountAndGenerationBlocksTheGenerationPermitAndPersistsSafeFallback() {

        long event = receive("disabled", "connection unavailable").eventId();
        when(provider.count(anyString(), any(), anyBoolean(), anyString(), any())).thenAnswer(invocation -> {
            transactions.executeWithoutResult(tx -> sources.findById(sourceId).orElseThrow().disable(now));
            return 100;
        });
        worker(provider).runOne();
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(events.find(event).analysis().fallbackReasonCode()).isEqualTo("SOURCE_DISABLED");
        assertThat(jdbc.queryForObject("SELECT RESERVED_AMT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='DAY'",
                java.math.BigDecimal.class)).isEqualByComparingTo("0");
    }

    @Test
    void inFlightRevocationKeepsAccountingButRejectsTheNormalResult() {

        long event = receive("in-flight", "connection unavailable").eventId();
        when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any())).thenAnswer(invocation -> {
            transactions.executeWithoutResult(tx -> sources.findById(sourceId).orElseThrow().disable(now));
            return generation(VALID);
        });
        worker(provider).runOne();
        verify(provider, times(1)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(events.find(event).analysis().fallbackReasonCode()).isEqualTo("SOURCE_DISABLED");
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_ATTEMPT", String.class))
                .isEqualTo("CONFIRMED");
    }

    @Test
    void globallySerializesCompetingClaimsAndNeverReauthorizesAnExpiredReservedAttempt() throws Exception {

        long event = receive("claim", "connection unavailable").eventId();
        Work owned;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var claims = pool.invokeAll(List.<java.util.concurrent.Callable<Work>>of(
                    () -> persistence.claim(settings.snapshot()),
                    () -> persistence.claim(settings.snapshot())));
            List<Work> successful = new ArrayList<>();
            for (var claim : claims) {
                if (claim.get() != null) {
                    successful.add(claim.get());
                }
            }
            assertThat(successful).hasSize(1);
            owned = successful.getFirst();
        }
        var reserved = persistence.reserve(owned, settings.snapshot(), 1);
        var started = persistence.startGeneration(reserved.work(), reserved.ticket(), "{}");
        now = now.plusSeconds(91);
        Work recovered = persistence.claim(settings.snapshot());
        assertThat(recovered.failure()).isEqualTo("LLM_RESULT_UNKNOWN");
        assertThat(persistence.finish(started.work(), new Resolution(false, null, VALID))).isFalse();
        assertThat(persistence.finish(recovered, Resolution.fallback(recovered.failure()))).isTrue();
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.FALLBACK_COMPLETED);
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_ATTEMPT", String.class))
                .isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT RESERVED_AMT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='DAY'",
                java.math.BigDecimal.class)).isEqualByComparingTo("0.00092160");
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
    }

    @Test
    void reservesExactlyAtBudgetBoundaryAndCannotResetGlobalBudgetByChangingSourcesOrSettings() {

        settings = settings(Map.of("monthly-budget-usd", "0.00092160", "daily-budget-usd", "0.00092160"));
        receive("budget", "connection unavailable");
        var first = persistence.reserve(persistence.claim(settings.snapshot()), settings.snapshot(), 1);
        assertThat(first.failure()).isNull();
        var started = persistence.startGeneration(first.work(), first.ticket(), "{}");
        persistence.settle(first.ticket(), null);
        persistence.finish(started.work(), Resolution.fallback("LLM_RESULT_UNKNOWN"));
        sourceId = source();
        sourceCode = sources.findById(sourceId).orElseThrow().getSourceCode();
        long denied = receive("other-source", "new source error").eventId();
        worker(provider).runOne();
        assertThat(events.find(denied).analysis().fallbackReasonCode()).isEqualTo("BUDGET_UNAVAILABLE");
        verify(provider, never()).count(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='MONTH'",
                Long.class)).isEqualTo(1);
    }

    @Test
    void oldCompletedWorkAndConfirmedTicketCannotMutateBudgetsAfterContentCleanup() throws Exception {

        long event = receive("completed-before-cleanup", "connection unavailable").eventId();
        Work work = persistence.claim(settings.snapshot());
        var reservation = persistence.reserve(work, settings.snapshot(), 1);
        var started = persistence.startGeneration(reservation.work(), reservation.ticket(), "{}");
        var usage = new TriageAnalysisPersistence.Usage(100, 50,
                "synthetic-request", "synthetic-response", "gpt-6-luna");
        persistence.settle(reservation.ticket(), usage);
        persistence.settle(reservation.ticket(), usage);
        assertThat(persistence.finish(started.work(), Resolution.fallback("REFUSAL"))).isTrue();
        java.sql.Timestamp expired = java.sql.Timestamp.from(Instant.now().minusSeconds(1));
        long group = jdbc.queryForObject("SELECT TRIAGE_FINGERPRINT_SN FROM CT_TRIAGE_EVENT "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, event);
        for (String table : List.of("CT_TRIAGE_EVENT", "CT_TRIAGE_ANALYSIS_JOB", "CT_TRIAGE_ANALYSIS",
                "CT_TRIAGE_NOTIFICATION")) {
            admin.update("UPDATE " + table + " SET RETAIN_UNTIL_DT=? WHERE TRIAGE_EVENT_SN=?", expired, event);
        }
        admin.update("UPDATE CT_TRIAGE_NOTIFICATION SET STATUS_CD='FAILED' WHERE TRIAGE_EVENT_SN=?", event);
        admin.update("UPDATE CT_TRIAGE_ANALYSIS_ATTEMPT SET RETAIN_UNTIL_DT=? WHERE TRIAGE_ANALYSIS_JOB_SN=?",
                expired, work.jobId());
        admin.update("UPDATE TB_TRIAGE_FINGERPRINT SET RETAIN_UNTIL_DT=?, EXPIRES_DT=?, COOLDOWN_STARTED_DT=? "
                + "WHERE TRIAGE_FINGERPRINT_SN=?", expired, expired,
                java.sql.Timestamp.from(expired.toInstant().minusSeconds(600)), group);
        String budgetQuery = "SELECT * FROM TB_TRIAGE_AI_BUDGET ORDER BY TRIAGE_AI_BUDGET_SN";
        String guardQuery = "SELECT * FROM TB_TRIAGE_REPLAY_GUARD WHERE TRIAGE_SOURCE_SN=?";
        List<Map<String, Object>> budgets = admin.queryForList(budgetQuery);
        List<Map<String, Object>> guards = admin.queryForList(guardQuery, sourceId);
        try (var connection = java.sql.DriverManager.getConnection(required("AEGIS_TEST_DB_URL"),
                required("AEGIS_TEST_CLEANUP_DB_USERNAME"), required("AEGIS_TEST_CLEANUP_DB_PASSWORD"))) {
            assertThat(io.aegistriage.database.RetentionCleanup.execute(connection,
                    new io.aegistriage.database.RetentionCleanup.Command(true, "GROUP", group)).status())
                    .isEqualTo("DELETED");
        }
        assertThatThrownBy(() -> persistence.settle(reservation.ticket(), usage))
                .isInstanceOf(org.springframework.dao.InvalidDataAccessApiUsageException.class)
                .hasMessage("Unknown analysis reservation");
        assertThat(persistence.beforeNetwork(started.work())).isEqualTo("EXECUTION_STALE");
        assertThat(persistence.finish(started.work(), Resolution.fallback("REFUSAL"))).isFalse();
        persistence.enqueueMissing();
        assertThat(admin.queryForList(budgetQuery)).isEqualTo(budgets);
        assertThat(admin.queryForList(guardQuery, sourceId)).isEqualTo(guards);
        verifyNoInteractions(provider);
    }

    @Test
    void settlementRemainsInItsOriginalUtcMonthAndDayAfterClockRollover() {

        now = Instant.parse("2035-03-31T23:59:59.500000Z");
        receive("rollover", "connection unavailable");
        var reservation = persistence.reserve(persistence.claim(settings.snapshot()), settings.snapshot(), 1);
        var started = persistence.startGeneration(reservation.work(), reservation.ticket(), "{}");
        now = Instant.parse("2035-04-01T00:00:00Z");
        persistence.settle(reservation.ticket(), new TriageAnalysisPersistence.Usage(100, 50,
                "req_rollover", "resp_rollover", "gpt-6-luna"));
        persistence.finish(started.work(), Resolution.fallback("REFUSAL"));
        assertThat(jdbc.queryForObject("""
                SELECT PERIOD_STARTED_DT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='MONTH'
                """, Timestamp.class).toInstant()).isEqualTo(Instant.parse("2035-03-01T00:00:00Z"));
        assertThat(jdbc.queryForObject("SELECT SPENT_AMT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='MONTH'",
                java.math.BigDecimal.class)).isEqualByComparingTo("0.00003500");
    }

    @Test
    void historyFailureRollsBackAnalysisEventJobAndNotificationAndTheSameResultCanBeSavedAgain() {

        long event = receive("rollback", "connection unavailable").eventId();
        Work work = persistence.claim(settings.snapshot());
        admin.update("""
                INSERT INTO TH_TRIAGE_EVENT_STATE
                    (TRIAGE_EVENT_SN,EVENT_VERSION_CNT,PREVIOUS_STATUS_CD,STATUS_CD,REASON_CD,ACTOR_TYPE_CD,
                     ACTOR_ID,FRST_REGIST_DT)
                VALUES (?,1,'RECEIVED','FALLBACK_COMPLETED','SYNTHETIC_FAILURE','SYSTEM','test-fixture',?)
                """, event, Timestamp.from(now));
        assertThatThrownBy(() -> persistence.finish(work, Resolution.fallback("TIMEOUT")))
                .isInstanceOf(DataAccessException.class);
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.RECEIVED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_JOB", String.class))
                .isEqualTo("RUNNING");
        admin.update("DELETE FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=? AND EVENT_VERSION_CNT=1", event);
        assertThat(persistence.finish(work, Resolution.fallback("TIMEOUT"))).isTrue();
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.FALLBACK_COMPLETED);
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
    }

    @Test
    void timeoutAndRateLimitUseOneGenerationAndUnknownReservationsStayConservative() {

        for (var failure : List.of(TriageAnalysisDecision.ProviderFailure.TIMEOUT,
                TriageAnalysisDecision.ProviderFailure.RATE_LIMITED)) {
            long event = receive("failure-" + failure, "connection " + failure).eventId();
            when(provider.generate(anyString(), any(), anyBoolean(), anyString(), any()))
                    .thenReturn(new OpenAiResponses.Generation(null, failure, null, null, null, null));
            worker(provider).runOne();
            assertThat(events.find(event).analysis().fallbackReasonCode()).isEqualTo(failure.name());
        }
        verify(provider, times(2)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(jdbc.queryForObject("SELECT SUM(RESERVED_AMT) FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='DAY'",
                java.math.BigDecimal.class)).isEqualByComparingTo("0.00184320");
    }

    @Test
    void runtimeCannotMutateFinalAuditRecordsOrDeleteBudgetAndJobRows() {

        long event = receive("permissions", "connection unavailable").eventId();
        worker(provider).runOne();
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE CT_TRIAGE_ANALYSIS SET REASON_CD=NULL WHERE TRIAGE_EVENT_SN=?", event))
                .isInstanceOf(org.springframework.jdbc.BadSqlGrammarException.class)
                .satisfies(failure -> assertThat(((org.springframework.jdbc.BadSqlGrammarException) failure)
                        .getSQLException().getErrorCode()).isEqualTo(1142));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?", event))
                .isInstanceOf(org.springframework.jdbc.BadSqlGrammarException.class)
                .satisfies(failure -> assertThat(((org.springframework.jdbc.BadSqlGrammarException) failure)
                        .getSQLException().getErrorCode()).isEqualTo(1142));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='GLOBAL'"))
                .isInstanceOf(org.springframework.jdbc.BadSqlGrammarException.class)
                .satisfies(failure -> assertThat(((org.springframework.jdbc.BadSqlGrammarException) failure)
                        .getSQLException().getErrorCode()).isEqualTo(1142));
        for (String invalid : List.of(
                "UPDATE CT_TRIAGE_ANALYSIS_ATTEMPT SET OUTPUT_TOKEN_CNT=NULL",
                "UPDATE CT_TRIAGE_ANALYSIS_JOB SET ATTEMPT_CNT=3",
                "UPDATE TB_TRIAGE_AI_BUDGET SET RESERVED_AMT=-1 WHERE PERIOD_CD='DAY'")) {
            assertThatThrownBy(() -> jdbc.update(invalid)).isInstanceOf(DataAccessException.class)
                    .satisfies(failure -> {
                        Throwable cause = failure;
                        while (cause.getCause() != null) {
                            cause = cause.getCause();
                        }
                        assertThat(((java.sql.SQLException) cause).getErrorCode()).isEqualTo(3819);
                    });
        }
    }

    @Test
    void transientAccountingAndFinalStorageFailuresRetryOnlyTheSameHeldResult() {

        long event = receive("storage-retry", "connection unavailable").eventId();
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic"))
                .doCallRealMethod().when(persistence).settle(any(), any());
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic"))
                .doCallRealMethod().when(persistence).finish(any(), any());
        worker(provider).runOne();
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.ANALYZED);
        verify(provider, times(1)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_ATTEMPT", Long.class)).isEqualTo(1);
    }

    @Test
    void dailyReservationLimitAlsoBlocksASecondSourceWithoutResettingMonthlyUsage() {

        settings = settings(Map.of("daily-call-limit", "1"));
        receive("daily-first", "first connection failure");
        worker(provider).runOne();
        sourceId = source();
        sourceCode = sources.findById(sourceId).orElseThrow().getSourceCode();
        long denied = receive("daily-second", "second connection failure").eventId();
        worker(provider).runOne();
        assertThat(events.find(denied).analysis().fallbackReasonCode()).isEqualTo("BUDGET_UNAVAILABLE");
        verify(provider, times(1)).generate(anyString(), any(), anyBoolean(), anyString(), any());
        assertThat(jdbc.queryForObject("SELECT CALL_CNT FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD='DAY'", Long.class))
                .isEqualTo(1);
    }

    @Test
    void boundedRecoveryRegistersOnlyLegacyRepresentativesAndDoesNotCreateWorkForDuplicates() {

        long representative = receive("legacy", "connection unavailable").eventId();
        receive("legacy-duplicate", "connection unavailable");
        admin.update("DELETE FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?", representative);
        worker(provider).runOne();
        assertThat(events.find(representative).status()).isEqualTo(TriageStatus.ANALYZED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_JOB", Long.class)).isEqualTo(1);
        assertThat(worker(provider).runOne()).isFalse();
        verify(provider, times(1)).generate(anyString(), any(), anyBoolean(), anyString(), any());
    }

    @Test
    void aDeadlineFailureDoesNotPermitAnyNetworkAndCanStillFinalizeDuringTheLease() {

        long event = receive("deadline", "connection unavailable").eventId();
        Work work = persistence.claim(settings.snapshot());
        var reservation = persistence.reserve(work, settings.snapshot(), 1);
        now = now.plusSeconds(60);
        assertThat(persistence.beforeNetwork(reservation.work())).isEqualTo("TIMEOUT");
        persistence.settle(reservation.ticket(), null);
        assertThat(persistence.finish(reservation.work(), Resolution.fallback("TIMEOUT"))).isTrue();
        assertThat(events.find(event).analysis().fallbackReasonCode()).isEqualTo("TIMEOUT");
        verify(provider, never()).generate(anyString(), any(), anyBoolean(), anyString(), any());
    }

    @Test
    void aLateNotificationConflictRollsBackTheResultAndAllFinalStateChanges() {

        long event = receive("notification-rollback", "different failure").eventId();
        Work work = persistence.claim(settings.snapshot());
        // V4의 사건 FK를 위반하는 fixture 대신 실제 트랜잭션의 마지막 삽입만 실패.
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(persistence);
        var original = (jakarta.persistence.EntityManager) org.springframework.test.util.ReflectionTestUtils
                .getField(target, "entityManager");
        var failing = mock(jakarta.persistence.EntityManager.class,
                org.mockito.AdditionalAnswers.delegatesTo(original));
        org.mockito.Mockito.doAnswer(invocation -> {
            if (invocation.getArgument(0).getClass().getSimpleName().equals("TriageNotification")) {
                throw new org.springframework.dao.DataAccessResourceFailureException("synthetic late insert failure");
            }
            original.persist(invocation.getArgument(0));
            return null;
        }).when(failing).persist(any());
        org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", failing);
        try {
            assertThatThrownBy(() -> persistence.finish(work, Resolution.fallback("TIMEOUT")))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "entityManager", original);
        }
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.RECEIVED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(1);
        assertThat(persistence.finish(work, Resolution.fallback("TIMEOUT"))).isTrue();
    }

    @Test
    void aResultConflictCannotAdvanceTheEventOrClearTheDurableClaim() {

        long event = receive("result-rollback", "connection unavailable").eventId();
        Work work = persistence.claim(settings.snapshot());
        admin.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS
                    (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_JOB_SN,KIND_CD,RESULT_CN,REASON_CD,PROVENANCE_CN,
                     ANALYSIS_VERSION_CNT,RETAIN_UNTIL_DT,FRST_REGIST_DT)
                VALUES (?,?,'FALLBACK','{}','SYNTHETIC_CONFLICT','{}',1,?,?)
                """, event, work.jobId(), Timestamp.from(now.plus(Duration.ofDays(30))), Timestamp.from(now));
        assertThatThrownBy(() -> persistence.finish(work, Resolution.fallback("TIMEOUT")))
                .isInstanceOf(DataAccessException.class);
        assertThat(events.find(event).status()).isEqualTo(TriageStatus.RECEIVED);
        assertThat(jdbc.queryForObject("SELECT STATUS_CD FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?",
                String.class, event)).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?",
                Long.class, event)).isEqualTo(1);
        admin.update("DELETE FROM CT_TRIAGE_ANALYSIS WHERE TRIAGE_EVENT_SN=?", event);
        assertThat(persistence.finish(work, Resolution.fallback("TIMEOUT"))).isTrue();
    }

    private TriageEventService.Receipt receive(String occurrence, String message) {

        ObjectNode input = json.createObjectNode().put("source", sourceCode).put("sourceEventId", occurrence)
                .put("service", "sadari-api").put("environment", "prod")
                .put("eventType", "UNHANDLED_EXCEPTION").put("occurredAt", now.toString());
        input.set("exception", json.createObjectNode().put("type", "java.lang.RuntimeException")
                .put("message", message)
                .set("stackTrace", json.readTree("[\"at org.our.sadari.Data.run(Data.java:10)\"]")));
        var credentials = new TriageAccessFilter.Credentials(sourceId, TriageApiSettings.sha256(key), key,
                sourceCode, "sadari-api", "prod");
        return events.receive(payloads.parse(input.toString().getBytes(StandardCharsets.UTF_8), null, credentials),
                sourceId, credentials.keyHash);
    }

    private long source() {

        key = KEY + UUID.randomUUID().toString().replace("-", "");
        long id = transactions.execute(tx -> sources.save(TriageSource.register(
                "T3C_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20),
                "sadari-api", TriageApiSettings.sha256(key), now)).getId());
        sourceIds.add(id);
        return id;
    }

    private TriageAnalysisWorker worker(OpenAiResponses adapter) {

        return new TriageAnalysisWorker(persistence, settings, fingerprints, api, adapter, clock);
    }

    private TriageAiSettings settings(Map<String, String> overrides) {

        Map<String, Object> properties = new HashMap<>();
        properties.put("aegis.ai.enabled", "true");
        properties.put("aegis.ai.api-key", "synthetic-provider-secret");
        properties.put("aegis.ai.targets", "sample-tracker");
        overrides.forEach((key, value) -> properties.put("aegis.ai." + key, value));
        return new Binder(new MapConfigurationPropertySource(properties))
                .bind("aegis.ai", Bindable.of(TriageAiSettings.class)).get();
    }

    private OpenAiResponses.Generation generation(String output) {

        return new OpenAiResponses.Generation(output.getBytes(StandardCharsets.UTF_8), null,
                new OpenAiResponses.Usage(100, 50), "req_synthetic", "resp_synthetic", "gpt-6-luna");
    }

    private static String required(String key) {

        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing isolated integration-test setting: " + key);
        }
        return value;
    }
}

package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.aegistriage.triage.TriageEventState;
import io.aegistriage.triage.TriageEventStateRepository;
import io.aegistriage.triage.TriageSource;
import io.aegistriage.triage.TriageSourceRepository;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest(properties = {"aegis.ai.enabled=false", "aegis.decision.enabled=false", "aegis.notification.enabled=false", "aegis.approval.enabled=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("db")
class TriageIntakeIntegrationTests {

    private static final String ROOT = "/api/v1/triage/events";
    private static final String OPERATOR = "synthetic_operator_token_for_task2b_tests_only";
    private static final FingerprintV1 FINGERPRINTS = new FingerprintV1(
            new TriageFingerprintSettings(java.util.List.of("org.our.sadari", "io.aegistriage"),
                    java.time.Duration.ofSeconds(600)));
    private static final jakarta.validation.Validator VALIDATOR =
            jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator();
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<Long> sourceIds = new ArrayList<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @LocalServerPort
    private int port;

    @Autowired
    private TriageSourceRepository sources;

    @MockitoSpyBean
    private TriageEventStateRepository states;

    @MockitoBean
    private Clock clock;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    private JdbcTemplate cleanup;
    private TransactionTemplate transactions;
    private String key;
    private String sourceCode;
    private Long sourceId;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {

        String url = required("AEGIS_TEST_DB_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test(?:_[a-z0-9]+)?\\?.*")) {
            throw new IllegalArgumentException("Only an isolated loopback aegis_triage_test database is allowed");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> required("AEGIS_TEST_DB_USERNAME"));
        registry.add("spring.datasource.password", () -> required("AEGIS_TEST_DB_PASSWORD"));
        registry.add("aegis.triage.operator-token-hash", () -> TriageApiSettings.sha256(OPERATOR));
        registry.add("aegis.triage.active-key-id", () -> "k1");
        registry.add("aegis.triage.payload-keys.k1", () -> "c".repeat(64));
        registry.add("aegis.triage.payload-keys.k0", () -> "d".repeat(64));
        registry.add("aegis.triage.allowed-routes[0]", () -> "/api/items/{id}");
    }

    @BeforeEach
    void fixture() {

        when(clock.instant()).thenAnswer(invocation -> Instant.now());
        cleanup = new JdbcTemplate(new DriverManagerDataSource(required("AEGIS_TEST_DB_URL"),
                required("AEGIS_TEST_MIGRATION_USERNAME"), required("AEGIS_TEST_MIGRATION_PASSWORD")));
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).startsWith("aegis_triage_test");
        assertThat(jdbc.queryForObject("SELECT CURRENT_USER()", String.class)).startsWith("aegis_test@");
        transactions = new TransactionTemplate(transactionManager);
        key = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        sourceCode = "T2B_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        sourceId = transactions.execute(status -> sources.save(
                TriageSource.register(sourceCode, "sadari-api", TriageApiSettings.sha256(key), Instant.now())).getId());
        sourceIds.add(sourceId);
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
    }

    @AfterEach
    void cleanupOwnedRowsAndVerifyCredentialWasNotLogged() {

        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
        try {
            for (long id : sourceIds) {
                io.aegistriage.triage.AnalysisFixtureCleanup.forSource(cleanup, id);
                cleanup.update("""
                        DELETE state FROM TH_TRIAGE_EVENT_STATE state
                        JOIN CT_TRIAGE_EVENT event ON state.TRIAGE_EVENT_SN = event.TRIAGE_EVENT_SN
                        WHERE event.TRIAGE_SOURCE_SN = ?
                        """, id);
                cleanup.update("UPDATE CT_TRIAGE_EVENT SET TRIAGE_FINGERPRINT_SN = NULL WHERE TRIAGE_SOURCE_SN = ?",
                        id);
                cleanup.update("DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?", id);
                cleanup.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ?", id);
                cleanup.update("DELETE FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN = ?", id);
            }
        } finally {
            assertThat(logs.list.stream().map(event -> event.getFormattedMessage()
                            + (event.getThrowableProxy() == null ? ""
                                : ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(event.getThrowableProxy())))
                    .toList())
                    .allSatisfy(message -> assertThat(message).doesNotContain(key, OPERATOR,
                            "private-password", "private-token", "private@example.com"));
            logs.stop();
        }
    }

    @Test
    void rejectsAllWebhookCredentialFailuresWithoutAnyWrite() throws Exception {

        List<Long> before = counts();
        for (String invalid : List.of("", " ", "bad-format", "f".repeat(64), key.toUpperCase())) {
            var response = post(body(), invalid, false);
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(json(response).get("code").stringValue()).isEqualTo("TRIAGE_UNAUTHORIZED");
            assertThat(response.body()).doesNotContain(key);
        }
        HttpRequest duplicate = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json")
                .header(TriageAccessFilter.KEY, key).header(TriageAccessFilter.KEY, key)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body()))).build();
        assertThat(send(duplicate).statusCode()).isEqualTo(401);
        assertThat(counts()).isEqualTo(before);
        transactions.executeWithoutResult(status -> sources.findById(sourceId).orElseThrow().disable(Instant.now()));
        before = counts();
        assertThat(post(body(), key, false).statusCode()).isEqualTo(401);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void rejectsEveryScopeMismatchWithoutWritingOrDisclosingTheSubmittedValue() throws Exception {

        for (String field : List.of("source", "service", "environment")) {
            ObjectNode body = body();
            body.put(field, "OTHER");
            List<Long> before = counts();
            var response = post(body, key, false);
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).doesNotContain("OTHER", key);
            assertThat(counts()).isEqualTo(before);
        }
    }

    @Test
    void receivesMaskedDataAndExposesOnlySafeOperatorDtos() throws Exception {

        ObjectNode body = body();
        ((ObjectNode) body.get("exception")).put("message",
                "password=private-password; email=private@example.com; Bearer private-token " + key);
        body.set("metadata", mapper.readTree("""
                {"nested":[{"Api_Key":"private-token","authorization":"Basic private-password",
                "contact":{"emailAddress":"private@example.com"}}],"url":"/sample?token=private-token"}
                """));
        var response = post(body, key, false);
        assertThat(response.statusCode()).isEqualTo(202);
        JsonNode receipt = json(response);
        long id = receipt.get("eventId").longValue();
        assertThat(response.headers().firstValue("Location")).contains(ROOT + "/" + id);
        assertThat(receipt.get("status").stringValue()).isEqualTo("RECEIVED");
        assertThat(receipt.get("version").longValue()).isZero();
        assertThat(receipt.get("replayed").booleanValue()).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN = ?",
                Integer.class, id)).isEqualTo(1);
        String stored = jdbc.queryForObject(
                "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", String.class, id);
        assertSafe(stored);
        var detail = get(ROOT + "/" + id, OPERATOR);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertSafe(detail.body());
        assertThat(json(detail).get("payload").isObject()).isTrue();
        assertThat(json(detail).get("occurrenceCount").longValue()).isEqualTo(1);
        assertThat(json(detail).get("analysis").isNull()).isTrue();
        assertThat(detail.body()).doesNotContain("payloadHash", "apiKey", "keyHash", "hibernateLazyInitializer");
        assertThat(detail.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(detail.headers().allValues("Set-Cookie")).isEmpty();
        var list = get(ROOT + "?status=RECEIVED&size=1", OPERATOR);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(json(list).get("items")).hasSize(1);
        assertSafe(list.body());
    }

    @Test
    void masksFoldedCredentialsBeforeDatabaseHttpViewsLogsAndAnalysisContext() throws Exception {

        ObjectNode input = body();
        ((ObjectNode) input.get("exception")).put("message",
                "Authorization: Bearer\n private-fold-bearer\n\tprivate-fold-tail\nnormal diagnostic");
        input.putArray("precedingLogs").addObject().put("timestamp", "2026-12-05T23:59:59Z")
                .put("level", "ERROR").put("message",
                    "pRoXy-AuThOrIzAtIoN: Basic\r\n private-fold-basic\r\n\tprivate-fold-basic-tail");
        input.putObject("metadata").putArray("details").addObject().put("diagnostic",
                "Set-Cookie:\r\n private-fold-cookie\r\n\tprivate-fold-cookie-tail");
        var accepted = post(input, key, false);
        assertThat(accepted.statusCode()).isEqualTo(202);
        long id = json(accepted).get("eventId").longValue();
        String stored = jdbc.queryForObject("SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT "
                + "WHERE TRIAGE_EVENT_SN=?", String.class, id);
        var detail = get(ROOT + "/" + id, OPERATOR);
        var list = get(ROOT + "?status=RECEIVED&size=1", OPERATOR);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(list.statusCode()).isEqualTo(200);
        var selected = new TriageAnalysisContext(new TriageEvidence(FINGERPRINTS), java.util.Map.of(),
                java.util.Set.of(), new TriageAnalysisContext.Limits()).select(stored, false,
                    List.of(), text -> 100, 0);
        assertThat(selected.ready()).isTrue();
        for (String safe : List.of(stored, detail.body(), list.body(), selected.contextJson())) {
            assertThat(safe).doesNotContain("private-fold-bearer", "private-fold-tail", "private-fold-basic",
                    "private-fold-basic-tail", "private-fold-cookie", "private-fold-cookie-tail");
        }
        assertThat(detail.body()).contains("normal diagnostic");
        assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                .doesNotContain("private-fold-bearer", "private-fold-tail", "private-fold-basic",
                        "private-fold-basic-tail", "private-fold-cookie", "private-fold-cookie-tail"));
    }

    @Test
    void isolatesOperatorAccessAndSanitizesFrameworkInputErrors() throws Exception {

        long id = json(post(body(), key, false)).get("eventId").longValue();
        assertThat(get(ROOT + "/" + id, "").statusCode()).isEqualTo(401);
        assertThat(get(ROOT, "wrong_operator_token_that_has_valid_length").statusCode()).isEqualTo(401);
        HttpRequest webhookOnGet = HttpRequest.newBuilder(uri(ROOT))
                .header(TriageAccessFilter.KEY, key).GET().build();
        assertThat(send(webhookOnGet).statusCode()).isEqualTo(401);
        for (String path : List.of("/private-token", "?status=private-token", "?size=0", "?size=101",
                "?beforeEventId=-1", "?size=1&size=2", "?unknown=private-token")) {
            var response = get(ROOT + path, OPERATOR);
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).doesNotContain("private-token", "NumberFormatException", "ConversionFailed");
            assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        }
        assertThat(get(ROOT + "/9223372036854775807", OPERATOR).statusCode()).isEqualTo(404);
    }

    @Test
    void replaysCanonicalTransmissionWithoutNewHistoryOrStatusResetAndRejectsDifferentSecrets() throws Exception {

        ObjectNode body = body();
        ((ObjectNode) body.get("exception")).put("message", "password=private-password");
        JsonNode first = json(post(body, key, false));
        List<Long> before = counts();
        ObjectNode reordered = mapper.createObjectNode();
        body.properties().stream().sorted(java.util.Map.Entry
                        .<String, JsonNode>comparingByKey().reversed())
                .forEach(entry -> reordered.set(entry.getKey(), entry.getValue()));
        var replay = post(reordered, key, false);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(json(replay).get("eventId")).isEqualTo(first.get("eventId"));
        assertThat(json(replay).get("replayed").booleanValue()).isTrue();
        assertThat(counts()).isEqualTo(before);
        ((ObjectNode) body.get("exception")).put("message", "password=another-secret");
        assertThat(post(body, key, false).statusCode()).isEqualTo(409);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void serverGeneratedIdCanBeReusedAndNewOccurrenceIsCountedAsDuplicate() throws Exception {

        ObjectNode body = body();
        body.remove("sourceEventId");
        var receipt = json(post(body, key, false));
        assertThat(receipt.get("eventIdOrigin").stringValue()).isEqualTo("SERVER");
        body.put("sourceEventId", receipt.get("sourceEventId").stringValue());
        assertThat(post(body, key, false).statusCode()).isEqualTo(200);
        body.put("sourceEventId", "another-occurrence");
        var response = post(body, key, false);
        assertThat(response.statusCode()).isEqualTo(200);
        var next = json(response);
        assertThat(next.get("status").stringValue()).isEqualTo("DUPLICATED");
        assertThat(next.get("duplicateOfEventId")).isEqualTo(receipt.get("eventId"));
        assertThat(next.get("occurrenceCount").longValue()).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ? AND TRIAGE_FINGERPRINT_SN IS NOT NULL",
                Integer.class, sourceId)).isEqualTo(2);
    }

    @Test
    void concurrentRetransmissionsCreateOneEventAndOneHistory() throws Exception {

        String body = mapper.writeValueAsString(body());
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<java.util.concurrent.Callable<Integer>> calls = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                calls.add(() -> send(HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json")
                        .header(TriageAccessFilter.KEY, key).POST(HttpRequest.BodyPublishers.ofString(body)).build())
                        .statusCode());
            }
            List<Integer> statuses = new ArrayList<>();
            for (var result : pool.invokeAll(calls)) {
                statuses.add(result.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(202, 200, 200, 200);
        }
        assertThat(ownedEvents()).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE state
                JOIN CT_TRIAGE_EVENT event ON state.TRIAGE_EVENT_SN = event.TRIAGE_EVENT_SN
                WHERE event.TRIAGE_SOURCE_SN = ?
                """, Integer.class, sourceId)).isEqualTo(1);
    }

    @Test
    void historyFailureRollsBackTheEventAndReturnsAStatic503() throws Exception {

        doThrow(new DataAccessResourceFailureException("private-token"))
                .when(states).save(any(TriageEventState.class));
        var response = post(body(), key, false);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).doesNotContain("private-token", "DataAccessResourceFailureException");
        assertThat(ownedEvents()).isZero();
        assertThat(ownedGroups()).isZero();
    }

    @Test
    void rejectsOversizedFixedAndChunkedBodiesBeforePersistenceAndAcceptsTheExactLimit() throws Exception {

        byte[] bytes = mapper.writeValueAsBytes(body());
        byte[] exact = new byte[WebhookPayload.MAX_BODY_BYTES];
        java.util.Arrays.fill(exact, (byte) ' ');
        System.arraycopy(bytes, 0, exact, 0, bytes.length);
        HttpRequest request = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json")
                .header(TriageAccessFilter.KEY, key).POST(HttpRequest.BodyPublishers.ofByteArray(exact)).build();
        assertThat(send(request).statusCode()).isEqualTo(202);
        long before = ownedEvents();
        byte[] oversized = java.util.Arrays.copyOf(exact, exact.length + 1);
        for (boolean chunked : List.of(false, true)) {
            var publisher = chunked
                    ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(oversized))
                    : HttpRequest.BodyPublishers.ofByteArray(oversized);
            request = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json")
                    .header(TriageAccessFilter.KEY, key).POST(publisher).build();
            assertThat(send(request).statusCode()).isEqualTo(413);
        }
        assertThat(ownedEvents()).isEqualTo(before);
        request = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(oversized)).build();
        assertThat(send(request).statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsInvalidJsonAndUnsupportedMediaWithoutWriting() throws Exception {

        for (String raw : List.of("{\"source\":\"private-token\"", mapper.writeValueAsString(body()) + "{}",
                mapper.writeValueAsString(body()).replace("\"environment\":\"prod\"", "\"environment\":null"))) {
            var request = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json")
                    .header(TriageAccessFilter.KEY, key).POST(HttpRequest.BodyPublishers.ofString(raw)).build();
            var response = send(request);
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).doesNotContain("private-token", "JsonParse", "line:", "column:");
        }
        for (String type : List.of("text/plain", "application/json;charset=ISO-8859-1")) {
            var request = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", type)
                    .header(TriageAccessFilter.KEY, key)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body()))).build();
            assertThat(send(request).statusCode()).isEqualTo(415);
        }
        var compressed = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json")
                .header("Content-Encoding", "gzip").header(TriageAccessFilter.KEY, key)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body()))).build();
        assertThat(send(compressed).statusCode()).isEqualTo(415);
        assertThat(ownedEvents()).isZero();
    }

    @Test
    void preservesUnicodeAndEnforcesTheStoredByteLimitOnActualMysql() throws Exception {

        ObjectNode body = body();
        ObjectNode exception = (ObjectNode) body.get("exception");
        exception.put("message", "한😀".repeat(3000));
        var stack = mapper.createArrayNode();
        for (int index = 0; index < 60; index++) {
            stack.add("가😀".repeat(300));
        }
        exception.set("stackTrace", stack);
        var response = post(body, key, false);
        assertThat(response.statusCode()).isEqualTo(202);
        long id = json(response).get("eventId").longValue();
        assertThat(jdbc.queryForObject("""
                SELECT OCTET_LENGTH(SANITIZED_PAYLOAD_CN) FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?
                """, Long.class, id)).isLessThanOrEqualTo(65536);
        assertThat(jdbc.queryForObject("SELECT TRUNCATED_YN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?",
                String.class, id)).isEqualTo("Y");
        String safe = get(ROOT + "/" + id, OPERATOR).body();
        assertThat(safe).contains("😀", "한").doesNotContain("\uFFFD");
    }

    @Test
    void physicallyDeletedEventCannotBeRevivedByReusingOccurrenceWithFreshBody() throws Exception {

        ObjectNode input = body();
        long event = json(post(input, key, false)).get("eventId").longValue();
        long group = groupId(event);
        // 접수의 원자 guard는 실제 API로 생성했고, 여기서는 자기 합성 내용만 FK 순서대로 제거합니다.
        cleanup.update("DELETE FROM CT_TRIAGE_ANALYSIS_JOB WHERE TRIAGE_EVENT_SN=?", event);
        cleanup.update("DELETE FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN=?", event);
        cleanup.update("UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=NULL WHERE TRIAGE_FINGERPRINT_SN=?", group);
        cleanup.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?", event);
        cleanup.update("DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_FINGERPRINT_SN=?", group);
        assertThat(post(input, key, false).statusCode()).isEqualTo(404);
        input.put("occurredAt", Instant.now().toString());
        ((ObjectNode) input.get("exception")).put("message", "changed diagnostic");
        assertThat(post(input, key, false).statusCode()).isEqualTo(404);
        assertThat(ownedEvents()).isZero();
        assertThat(cleanup.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_REPLAY_GUARD WHERE TRIAGE_SOURCE_SN=?",
                Long.class, sourceId)).isEqualTo(1);
        input.put("sourceEventId", "new-after-retirement");
        assertThat(post(input, key, false).statusCode()).isEqualTo(202);
    }

    @Test
    void unlinkingStopsNewReceiptButKeepsUnexpiredReadsAndExpiredRecordsCannotBeReplayed() throws Exception {

        ObjectNode body = body();
        long id = json(post(body, key, false)).get("eventId").longValue();
        transactions.executeWithoutResult(status -> sources.findById(sourceId).orElseThrow().disable(Instant.now()));
        assertThat(post(body, key, false).statusCode()).isEqualTo(401);
        assertThat(get(ROOT + "/" + id, OPERATOR).statusCode()).isEqualTo(200);
        cleanup.update("UPDATE TM_TRIAGE_SOURCE SET USE_YN = 'Y', DISABLED_DT = NULL WHERE TRIAGE_SOURCE_SN = ?",
                sourceId);
        when(clock.instant()).thenReturn(Instant.now().plus(31, ChronoUnit.DAYS));
        assertThat(get(ROOT + "/" + id, OPERATOR).statusCode()).isEqualTo(404);
        assertThat(post(body, key, false).statusCode()).isEqualTo(404);
        assertThat(ownedEvents()).isEqualTo(1);
    }

    @Test
    void rejectsStaleAuthorizationInsideTheTransactionAndSupportsRetainedHashVersions() throws Exception {

        ObjectNode body = body();
        var credentials = new TriageAccessFilter.Credentials(sourceId, TriageApiSettings.sha256(key),
                key, sourceCode, "sadari-api", "prod");
        var settings = new TriageApiSettings(TriageApiSettings.sha256(OPERATOR), "k1",
                java.util.Map.of("k1", "c".repeat(64)), java.util.Set.of());
        var prepared = new WebhookPayload(settings, new TriageInputLimits(), VALIDATOR, FINGERPRINTS)
                .parse(mapper.writeValueAsBytes(body), null, credentials);
        transactions.executeWithoutResult(status -> sources.findById(sourceId).orElseThrow().disable(Instant.now()));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> eventService.receive(prepared, sourceId, credentials.keyHash))
                .hasMessage("TRIAGE_UNAUTHORIZED");
        assertThat(ownedEvents()).isZero();
        cleanup.update("UPDATE TM_TRIAGE_SOURCE SET USE_YN = 'Y', DISABLED_DT = NULL WHERE TRIAGE_SOURCE_SN = ?",
                sourceId);
        long id = json(post(body, key, false)).get("eventId").longValue();
        var oldParser = new WebhookPayload(new TriageApiSettings(TriageApiSettings.sha256(OPERATOR), "k0",
                java.util.Map.of("k0", "d".repeat(64)), java.util.Set.of()),
                new TriageInputLimits(), VALIDATOR, FINGERPRINTS);
        var old = oldParser.parse(mapper.writeValueAsBytes(body), null, credentials);
        cleanup.update("UPDATE CT_TRIAGE_EVENT SET PAYLOAD_HASH_CN = ?, PAYLOAD_HASH_VERSION_CD = ?"
                + " WHERE TRIAGE_EVENT_SN = ?", old.digests().get("json1_k0"), "json1_k0", id);
        assertThat(post(body, key, false).statusCode()).isEqualTo(200);
        cleanup.update("UPDATE CT_TRIAGE_EVENT SET PAYLOAD_HASH_VERSION_CD = 'json1_missing' WHERE TRIAGE_EVENT_SN = ?",
                id);
        assertThat(post(body, key, false).statusCode()).isEqualTo(503);
    }


    @Test
    void paginatesWithoutRepeatingRowsAndRejectsNewEventsOutsideTheTimeWindow() throws Exception {

        ObjectNode first = body();
        long firstId = json(post(first, key, false)).get("eventId").longValue();
        first.put("sourceEventId", "event-two");
        ((ObjectNode) first.get("exception")).put("message", "a distinct diagnostic");
        long secondId = json(post(first, key, false)).get("eventId").longValue();
        JsonNode page = json(get(ROOT + "?status=RECEIVED&size=1", OPERATOR));
        assertThat(page.get("items").get(0).get("eventId").longValue()).isEqualTo(secondId);
        assertThat(page.get("hasNext").booleanValue()).isTrue();
        long cursor = page.get("nextCursor").longValue();
        JsonNode next = json(get(ROOT + "?status=RECEIVED&size=1&beforeEventId=" + cursor, OPERATOR));
        assertThat(next.get("items").get(0).get("eventId").longValue()).isEqualTo(firstId);
        assertThat(next.get("hasNext").booleanValue()).isFalse();
        assertThat(next.get("nextCursor").isNull()).isTrue();
        List<Long> before = counts();
        first.put("sourceEventId", "stale-event")
                .put("occurredAt", Instant.now().minus(31, ChronoUnit.DAYS).toString());
        assertThat(post(first, key, false).statusCode()).isEqualTo(400);
        first.put("sourceEventId", "future-event").put("occurredAt", Instant.now().plusSeconds(360).toString());
        assertThat(post(first, key, false).statusCode()).isEqualTo(400);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void retransmissionPreservesTerminalDecisionsAndDoesNotAppendHistory() throws Exception {

        for (String terminal : List.of("APPROVED", "REJECTED")) {
            ObjectNode body = body().put("sourceEventId", "terminal-" + terminal);
            long id = json(post(body, key, false)).get("eventId").longValue();
            // Seed later-stage snapshots only; Task 2b has no decision or transition service.
            cleanup.update("UPDATE CT_TRIAGE_EVENT SET STATUS_CD = ?, VERSION_CNT = 3 WHERE TRIAGE_EVENT_SN = ?",
                    terminal, id);
            List<Long> before = counts();
            var response = post(body, key, false);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json(response).get("status").stringValue()).isEqualTo(terminal);
            assertThat(json(response).get("version").longValue()).isEqualTo(3);
            assertThat(counts()).isEqualTo(before);
        }
    }


    @Test
    void fixedCooldownIncludesLastMicrosecondAndStartsANewGroupAt600Seconds() throws Exception {

        Instant start = Instant.now().truncatedTo(ChronoUnit.MICROS);
        when(clock.instant()).thenReturn(start);
        ObjectNode body = body();
        JsonNode first = json(post(body, key, false));
        long representative = first.get("eventId").longValue();
        long groupId = groupId(representative);
        assertThat(first.get("version").longValue()).isZero();
        assertThat(first.get("occurrenceCount").longValue()).isEqualTo(1);
        Object originalExpiry = snapshot(groupId).get("EXPIRES_DT");
        for (long nanos : new long[] {599_999_000_000L, 599_999_999_000L}) {
            when(clock.instant()).thenReturn(start.plusNanos(nanos));
            ObjectNode another = body.deepCopy().put("sourceEventId", "near-boundary-" + nanos);
            var response = post(another, key, false);
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode duplicate = json(response);
            assertThat(duplicate.get("status").stringValue()).isEqualTo("DUPLICATED");
            assertThat(duplicate.get("replayed").booleanValue()).isFalse();
            assertThat(duplicate.get("version").longValue()).isEqualTo(1);
            assertThat(duplicate.get("duplicateOfEventId").longValue()).isEqualTo(representative);
            long id = duplicate.get("eventId").longValue();
            assertThat(jdbc.queryForList("""
                    SELECT EVENT_VERSION_CNT FROM TH_TRIAGE_EVENT_STATE
                    WHERE TRIAGE_EVENT_SN = ? ORDER BY EVENT_VERSION_CNT
                    """, Long.class, id)).containsExactly(0L, 1L);
            assertThat(snapshot(groupId).get("EXPIRES_DT")).isEqualTo(originalExpiry);
        }
        assertThat(snapshot(groupId).get("OCCURRENCE_CNT")).isEqualTo(3L);
        assertThat(snapshot(groupId).get("VERSION_CNT")).isEqualTo(3L);
        when(clock.instant()).thenReturn(start.plusSeconds(600));
        var response = post(body.deepCopy().put("sourceEventId", "at-expiry"), key, false);
        assertThat(response.statusCode()).isEqualTo(202);
        JsonNode fresh = json(response);
        assertThat(fresh.get("status").stringValue()).isEqualTo("RECEIVED");
        assertThat(fresh.get("occurrenceCount").longValue()).isEqualTo(1);
        assertThat(fresh.get("version").longValue()).isZero();
        assertThat(groupId(fresh.get("eventId").longValue())).isNotEqualTo(groupId);
        assertThat(ownedGroups()).isEqualTo(2);
        JsonNode old = json(get(ROOT + "/" + representative, OPERATOR));
        assertThat(old.get("occurrenceCount").longValue()).isEqualTo(3);
        assertThat(old.get("status").stringValue()).isEqualTo("RECEIVED");
        assertThat(old.get("version").longValue()).isZero();
    }

    @Test
    void replayAndHmacConflictNeverRecountOrRestartAnExpiredWindow() throws Exception {

        Instant start = Instant.now().truncatedTo(ChronoUnit.MICROS);
        when(clock.instant()).thenReturn(start);
        ObjectNode first = body();
        long representative = json(post(first, key, false)).get("eventId").longValue();
        ObjectNode duplicate = first.deepCopy().put("sourceEventId", "duplicate");
        long duplicateId = json(post(duplicate, key, false)).get("eventId").longValue();
        long groupId = groupId(representative);
        var before = snapshot(groupId);
        when(clock.instant()).thenReturn(start.plusSeconds(601));
        for (ObjectNode input : List.of(first, duplicate)) {
            var response = post(input, key, false);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json(response).get("replayed").booleanValue()).isTrue();
        }
        assertThat(json(get(ROOT + "/" + duplicateId, OPERATOR)).get("status").stringValue())
                .isEqualTo("DUPLICATED");
        ObjectNode conflict = duplicate.deepCopy();
        ((ObjectNode) conflict.get("exception")).put("message", "a changed meaningful payload");
        assertThat(post(conflict, key, false).statusCode()).isEqualTo(409);
        assertThat(snapshot(groupId)).isEqualTo(before);
        assertThat(ownedEvents()).isEqualTo(2);
        assertThat(ownedGroups()).isEqualTo(1);
    }

    @Test
    void terminalRepresentativesStayUnchangedWhenNewOccurrencesArrive() throws Exception {

        for (String terminal : List.of("APPROVED", "REJECTED", "FALLBACK_COMPLETED")) {
            ObjectNode first = body().put("sourceEventId", "representative-" + terminal);
            ((ObjectNode) first.get("exception")).put("message", "fixture for " + terminal);
            long representative = json(post(first, key, false)).get("eventId").longValue();
            seedTerminal(representative, terminal);
            long expectedVersion = terminal.equals("FALLBACK_COMPLETED") ? 1 : 3;
            var response = post(first.deepCopy().put("sourceEventId", "new-" + terminal), key, false);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(json(response).get("duplicateOfEventId").longValue()).isEqualTo(representative);
            assertThat(json(response).get("status").stringValue()).isEqualTo("DUPLICATED");
            JsonNode original = json(get(ROOT + "/" + representative, OPERATOR));
            assertThat(original.get("status").stringValue()).isEqualTo(terminal);
            assertThat(original.get("version").longValue()).isEqualTo(expectedVersion);
            assertThat(original.get("occurrenceCount").longValue()).isEqualTo(2);
        }
    }

    @Test
    void simultaneousNewOccurrenceIdsChooseOneRepresentativeAndCountEveryOccurrenceOnce() throws Exception {

        ObjectNode template = body();
        java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(8);
        List<java.util.concurrent.Callable<Integer>> calls = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            ObjectNode input = template.deepCopy().put("sourceEventId", "concurrent-" + index);
            calls.add(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return post(input, key, false).statusCode();
            });
        }
        List<Integer> statuses = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (var response : pool.invokeAll(calls)) {
                statuses.add(response.get(30, java.util.concurrent.TimeUnit.SECONDS));
            }
        }
        assertThat(statuses).containsOnly(200, 202);
        assertThat(statuses.stream().filter(status -> status == 202).count()).isEqualTo(1);
        assertThat(ownedGroups()).isEqualTo(1);
        assertThat(ownedEvents()).isEqualTo(8);
        assertThat(jdbc.queryForObject("""
                SELECT OCCURRENCE_CNT FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?
                """, Long.class, sourceId)).isEqualTo(8);
        assertThat(jdbc.queryForObject("""
                SELECT VERSION_CNT FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?
                """, Long.class, sourceId)).isEqualTo(8);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ? AND STATUS_CD = 'DUPLICATED'
                """, Long.class, sourceId)).isEqualTo(7);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE state
                JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = state.TRIAGE_EVENT_SN
                WHERE event.TRIAGE_SOURCE_SN = ?
                """, Long.class, sourceId)).isEqualTo(15);
    }

    @Test
    void duplicateHistoryFailureRollsBackTheCountVersionRetentionAndNewEvent() throws Exception {

        ObjectNode input = body();
        long representative = json(post(input, key, false)).get("eventId").longValue();
        long groupId = groupId(representative);
        var before = snapshot(groupId);
        doThrow(new DataAccessResourceFailureException("synthetic duplicate history failure"))
                .when(states).save(argThat(state -> state != null
                    && state.getStatus() == io.aegistriage.triage.TriageStatus.DUPLICATED));
        ObjectNode next = input.deepCopy().put("sourceEventId", "rollback-occurrence");
        var response = post(next, key, false);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(ownedEvents()).isEqualTo(1);
        assertThat(snapshot(groupId)).isEqualTo(before);
        org.mockito.Mockito.reset(states);
        assertThat(post(next, key, false).statusCode()).isEqualTo(200);
        assertThat(snapshot(groupId).get("OCCURRENCE_CNT")).isEqualTo(2L);
    }

    @Test
    void groupRetentionKeepsTheRepresentativeAndHistoryAvailableWithoutSlidingTheCooldown() throws Exception {

        Instant start = Instant.now().truncatedTo(ChronoUnit.MICROS);
        when(clock.instant()).thenReturn(start);
        ObjectNode input = body();
        long representative = json(post(input, key, false)).get("eventId").longValue();
        when(clock.instant()).thenReturn(start.plusSeconds(599));
        ObjectNode next = input.deepCopy().put("sourceEventId", "last-occurrence");
        long duplicate = json(post(next, key, false)).get("eventId").longValue();
        long groupId = groupId(representative);
        var before = snapshot(groupId);
        Instant horizon = start.plusSeconds(599).plus(30, ChronoUnit.DAYS);
        when(clock.instant()).thenReturn(start.plus(30, ChronoUnit.DAYS).plusSeconds(100));
        var detail = get(ROOT + "/" + representative, OPERATOR);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(Instant.parse(json(detail).get("retainUntil").stringValue())).isEqualTo(horizon);
        assertThat(get(ROOT + "/" + duplicate, OPERATOR).statusCode()).isEqualTo(200);
        assertThat(json(get(ROOT, OPERATOR)).get("items")).hasSize(2);
        assertThat(post(input, key, false).statusCode()).isEqualTo(200);
        assertThat(snapshot(groupId)).isEqualTo(before);
        when(clock.instant()).thenReturn(horizon);
        assertThat(get(ROOT + "/" + representative, OPERATOR).statusCode()).isEqualTo(404);
        assertThat(get(ROOT + "/" + duplicate, OPERATOR).statusCode()).isEqualTo(404);
        assertThat(post(input, key, false).statusCode()).isEqualTo(404);
        assertThat(json(get(ROOT, OPERATOR)).get("items")).isEmpty();
        assertThat(ownedGroups()).isEqualTo(1);
        assertThat(ownedEvents()).isEqualTo(2);
    }

    @Test
    void legacyUngroupedEventsStillReplayAndReadWithoutBeingBackfilled() throws Exception {

        ObjectNode input = body().put("sourceEventId", "legacy-event");
        var credentials = new TriageAccessFilter.Credentials(sourceId, TriageApiSettings.sha256(key),
                key, sourceCode, "sadari-api", "prod");
        var prepared = payloads.parse(mapper.writeValueAsBytes(input), null, credentials);
        ObjectNode legacyPayload = (ObjectNode) mapper.readTree(prepared.sanitizedJson());
        legacyPayload.remove(TriageEvidence.FIELD);
        long legacyId = transactions.execute(status -> {
            var event = io.aegistriage.triage.TriageEvent.receive(sources.findById(sourceId).orElseThrow(),
                    prepared.sourceEventId(), prepared.origin(), prepared.eventType(), prepared.httpStatus(),
                    prepared.digests().get(prepared.hashVersion()), prepared.hashVersion(), prepared.occurredAt(),
                    mapper.writeValueAsString(legacyPayload), false, Instant.now());
            events.save(event);
            states.save(TriageEventState.received(event));
            return event.getId();
        });
        assertThat(post(input, key, false).statusCode()).isEqualTo(200);
        JsonNode legacy = json(get(ROOT + "/" + legacyId, OPERATOR));
        assertThat(legacy.get("occurrenceCount").isNull()).isTrue();
        assertThat(json(get(ROOT, OPERATOR)).get("items")).hasSize(1);
        assertThat(ownedGroups()).isZero();
        var fresh = post(input.deepCopy().put("sourceEventId", "after-upgrade"), key, false);
        assertThat(fresh.statusCode()).isEqualTo(202);
        assertThat(ownedGroups()).isEqualTo(1);
        assertThat(json(get(ROOT, OPERATOR)).get("items")).hasSize(2);
        assertThat(jdbc.queryForObject(
                "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", String.class, legacyId))
                .doesNotContain(TriageEvidence.FIELD);
    }

    @Test
    void persistsMaskedDeepEvidenceButHidesItFromQueriesAndNeverCopiesItToDuplicates() throws Exception {

        ObjectNode input = body();
        var stack = ((ObjectNode) input.get("exception")).putArray("stackTrace");
        for (int index = 0; index < 50; index++) {
            stack.add("at org.springframework.Framework.run(Framework.java:" + index + ")");
        }
        stack.add("Caused by: java.sql.SQLException: password=private-password");
        stack.add("at org.our.sadari.Database.connect(Database.java:123) " + key);
        var accepted = post(input, key, false);
        assertThat(accepted.statusCode()).isEqualTo(202);
        long representative = json(accepted).get("eventId").longValue();
        String stored = jdbc.queryForObject(
                "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?",
                String.class, representative);
        assertSafe(stored);
        JsonNode payload = mapper.readTree(stored);
        assertThat(payload.at("/exception/stackTrace").size()).isEqualTo(50);
        assertThat(payload.at("/_triageEvidence/frames/0/sourceIndex").intValue()).isEqualTo(51);
        assertThat(payload.at("/_triageEvidence/frames/0/method").stringValue())
                .isEqualTo("org.our.sadari.Database.connect");
        assertThat(payload.at("/_triageEvidence/causes/1/type").stringValue()).isEqualTo("java.sql.SQLException");
        var evidence = new TriageEvidence(FINGERPRINTS);
        var selector = new TriageAnalysisContext(evidence, java.util.Map.of(), java.util.Set.of(),
                new TriageAnalysisContext.Limits());
        assertThat(selector.select(stored, true, java.util.List.of(), json -> 100, 100).ready()).isTrue();
        assertThat(get(ROOT + "/" + representative, OPERATOR).body()).doesNotContain(TriageEvidence.FIELD);
        assertThat(get(ROOT, OPERATOR).body()).doesNotContain(TriageEvidence.FIELD);
        assertThat(post(input, key, false).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject(
                "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?",
                String.class, representative)).isEqualTo(stored);
        var duplicate = post(input.deepCopy().put("sourceEventId", "deep-duplicate"), key, false);
        assertThat(duplicate.statusCode()).isEqualTo(200);
        assertThat(json(duplicate).get("status").stringValue()).isEqualTo("DUPLICATED");
        assertThat(json(duplicate).get("version").longValue()).isEqualTo(1);
        assertThat(json(duplicate).get("occurrenceCount").longValue()).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?",
                String.class, json(duplicate).get("eventId").longValue())).doesNotContain(TriageEvidence.FIELD);
    }

    @Test
    void keepsReceivedStateAndAnUnavailableMarkerWhenTheCauseChainCannotBePreserved() throws Exception {

        ObjectNode input = body();
        ((ObjectNode) input.get("exception")).put("message",
                "Caused by: java.lang.RuntimeException: dependency unavailable\n".repeat(9));
        var accepted = post(input, key, false);
        assertThat(accepted.statusCode()).isEqualTo(202);
        long id = json(accepted).get("eventId").longValue();
        var view = json(get(ROOT + "/" + id, OPERATOR));
        assertThat(view.get("status").stringValue()).isEqualTo("RECEIVED");
        assertThat(view.get("version").longValue()).isZero();
        assertThat(view.get("analysis").isNull()).isTrue();
        assertThat(view.get("truncated").booleanValue()).isTrue();
        String stored = jdbc.queryForObject(
                "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", String.class, id);
        assertThat(mapper.readTree(stored).at("/_triageEvidence/reasonCode").stringValue())
                .isEqualTo("CONTEXT_UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE WHERE TRIAGE_EVENT_SN = ?",
                Integer.class, id)).isEqualTo(1);
        assertThat(view.get("payload").has(TriageEvidence.FIELD)).isFalse();
    }

    @Test
    void rejectsClientSuppliedInternalEvidenceWithoutAnyWrite() throws Exception {

        ObjectNode input = body();
        input.set(TriageEvidence.FIELD, mapper.createObjectNode().put("version", "ctx1"));
        List<Long> before = counts();
        assertThat(post(input, key, false).statusCode()).isEqualTo(400);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void storesUnicodeDiagnosticsAndEvidenceTogetherInsideThe64KiBMySqlBoundary() throws Exception {

        ObjectNode input = body();
        ObjectNode exception = (ObjectNode) input.get("exception");
        exception.put("message", "한😀".repeat(600));
        var stack = exception.putArray("stackTrace");
        for (int index = 0; index < 55; index++) {
            stack.add("at org.springframework.Framework.run(Framework.java:" + index + ") " + "한😀".repeat(200));
        }
        stack.add("at org.our.sadari.UnicodeService.load(UnicodeService.java:999)");
        var preceding = input.putArray("precedingLogs");
        for (int index = 0; index < 20; index++) {
            preceding.add(mapper.createObjectNode().put("timestamp", input.get("occurredAt").stringValue())
                    .put("level", "ERROR").put("message", "나😀".repeat(400)));
        }
        assertThat(mapper.writeValueAsBytes(input).length).isLessThanOrEqualTo(262144);
        var accepted = post(input, key, false);
        assertThat(accepted.statusCode()).isEqualTo(202);
        long id = json(accepted).get("eventId").longValue();
        String stored = jdbc.queryForObject(
                "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", String.class, id);
        assertThat(stored.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(65536);
        assertThat(stored).doesNotContain("\ufffd");
        JsonNode safe = mapper.readTree(stored);
        assertThat(new TriageEvidence(FINGERPRINTS).valid(safe.get(TriageEvidence.FIELD))).isTrue();
        assertThat(safe.at("/_triageEvidence/frames/0/sourceIndex").intValue()).isEqualTo(55);
        assertThat(json(get(ROOT + "/" + id, OPERATOR)).get("truncated").booleanValue()).isTrue();
        assertThat(get(ROOT + "/" + id, OPERATOR).body()).doesNotContain(TriageEvidence.FIELD);
    }

    @Test
    void differentErrorsAndDifferentSourcesNeverShareACooldownGroup() throws Exception {

        ObjectNode first = body();
        assertThat(post(first, key, false).statusCode()).isEqualTo(202);
        ObjectNode otherError = first.deepCopy().put("sourceEventId", "other-error");
        ((ObjectNode) otherError.get("exception")).put("message", "a different root cause");
        assertThat(post(otherError, key, false).statusCode()).isEqualTo(202);
        String anotherKey = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        String anotherCode = "T2C_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        long anotherId = transactions.execute(status -> sources.save(TriageSource.register(
                anotherCode, "sadari-api", TriageApiSettings.sha256(anotherKey), Instant.now())).getId());
        sourceIds.add(anotherId);
        var response = post(first.deepCopy().put("source", anotherCode), anotherKey, false);
        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(json(response).get("occurrenceCount").longValue()).isEqualTo(1);
        assertThat(ownedGroups()).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?
                """, Long.class, anotherId)).isEqualTo(1);
    }


    @Test
    void clockRegressionCannotCreateAnOverlappingCooldownGroup() throws Exception {

        Instant start = Instant.now().truncatedTo(ChronoUnit.MICROS);
        when(clock.instant()).thenReturn(start);
        ObjectNode input = body();
        long id = json(post(input, key, false)).get("eventId").longValue();
        var before = snapshot(groupId(id));
        when(clock.instant()).thenReturn(start.minusSeconds(1));
        var response = post(input.deepCopy().put("sourceEventId", "clock-regressed"), key, false);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(snapshot(groupId(id))).isEqualTo(before);
        assertThat(ownedGroups()).isEqualTo(1);
        assertThat(ownedEvents()).isEqualTo(1);
    }

    private long groupId(long eventId) {

        return jdbc.queryForObject("SELECT TRIAGE_FINGERPRINT_SN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?",
                Long.class, eventId);
    }

    private java.util.Map<String, Object> snapshot(long groupId) {

        return jdbc.queryForMap("""
                SELECT OCCURRENCE_CNT, VERSION_CNT, EXPIRES_DT, RETAIN_UNTIL_DT, TRIAGE_EVENT_SN
                FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_FINGERPRINT_SN = ?
                """, groupId);
    }

    private void seedTerminal(long eventId, String terminal) {

        List<String> path = terminal.equals("FALLBACK_COMPLETED") ? List.of(terminal)
                : List.of("ANALYZED", "PENDING_APPROVAL", terminal);
        String previous = "RECEIVED";
        for (int index = 0; index < path.size(); index++) {
            String next = path.get(index);
            cleanup.update("""
                    INSERT INTO TH_TRIAGE_EVENT_STATE
                        (TRIAGE_EVENT_SN, EVENT_VERSION_CNT, PREVIOUS_STATUS_CD, STATUS_CD,
                         REASON_CD, ACTOR_TYPE_CD, ACTOR_ID, FRST_REGIST_DT)
                    VALUES (?, ?, ?, ?, 'SYNTHETIC_TERMINAL_FIXTURE', 'SYSTEM', 'test-fixture', UTC_TIMESTAMP(6))
                    """, eventId, index + 1, previous, next);
            previous = next;
        }
        cleanup.update("UPDATE CT_TRIAGE_EVENT SET STATUS_CD = ?, VERSION_CNT = ? WHERE TRIAGE_EVENT_SN = ?",
                terminal, path.size(), eventId);
    }

    @Autowired
    private WebhookPayload payloads;

    @Autowired
    private io.aegistriage.triage.TriageEventRepository events;

    @Autowired
    private TriageEventService eventService;

    private ObjectNode body() {

        ObjectNode body = mapper.createObjectNode().put("source", sourceCode).put("service", "sadari-api")
                .put("environment", "prod").put("sourceEventId", "event-one")
                .put("occurredAt", Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.SECONDS).toString())
                .put("eventType", "UNHANDLED_EXCEPTION");
        body.set("exception", mapper.readTree("""
                {"type":"java.lang.IllegalStateException","message":"safe message",
                "stackTrace":["at example.Service.run(Service.java:42)"]}
                """));
        return body;
    }

    private HttpResponse<String> post(ObjectNode body, String credential, boolean chunked) throws Exception {

        byte[] bytes = mapper.writeValueAsBytes(body);
        var publisher = chunked ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
                : HttpRequest.BodyPublishers.ofByteArray(bytes);
        var builder = HttpRequest.newBuilder(uri(ROOT)).header("Content-Type", "application/json").POST(publisher);
        if (!credential.isEmpty()) {
            builder.header(TriageAccessFilter.KEY, credential);
        }
        return send(builder.build());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {

        var builder = HttpRequest.newBuilder(uri(path)).GET();
        if (!token.isEmpty()) {
            builder.header("Authorization", "Bearer " + token);
        }
        return send(builder.build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {

        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode json(HttpResponse<String> response) {

        return mapper.readTree(response.body());
    }

    private URI uri(String path) {

        return URI.create("http://127.0.0.1:" + port + path);
    }

    private long ownedGroups() {

        return jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?",
                Long.class, sourceId);
    }

    private long ownedEvents() {

        return jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ?",
                Long.class, sourceId);
    }

    private List<Long> counts() {

        return List.of(jdbc.queryForObject("SELECT COUNT(*) FROM TM_TRIAGE_SOURCE", Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_EVENT", Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE", Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_FINGERPRINT", Long.class));
    }

    private void assertSafe(String text) {

        assertThat(text).contains("***").doesNotContain(key, OPERATOR, "private-password", "private-token",
                "private@example.com", "Basic private", "Bearer private");
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing integration-test setting: " + name);
        }
        return value;
    }
}

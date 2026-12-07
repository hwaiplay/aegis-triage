package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.aegistriage.AegisTriageApplication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class TriageRestartIntegrationTests {

    @Test
    void restartingTheRealServerRetainsTheActiveGroupAndTransmissionIdempotency() throws Exception {

        String url = required("AEGIS_TEST_DB_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test_[a-f0-9]{10}\\?.*")) {
            throw new IllegalArgumentException("Only an isolated loopback test database is allowed");
        }
        JdbcTemplate cleanup = new JdbcTemplate(new DriverManagerDataSource(url,
                required("AEGIS_TEST_MIGRATION_USERNAME"), required("AEGIS_TEST_MIGRATION_PASSWORD")));
        String source = "RESTART_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String key = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        cleanup.update("""
                INSERT INTO TM_TRIAGE_SOURCE
                    (PROJECT_CD, SOURCE_CD, SERVICE_NM, ENVIRONMENT_CD, API_KEY_HASH_CN, API_KEY_VERSION_CNT,
                     USE_YN, VERSION_CNT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES ('SADARI', ?, 'restart-service', 'prod', ?, 1, 'Y', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, source, TriageApiSettings.sha256(key));
        long sourceId = cleanup.queryForObject("""
                SELECT TRIAGE_SOURCE_SN FROM TM_TRIAGE_SOURCE WHERE SOURCE_CD = ?
                """, Long.class, source);
        JsonMapper mapper = JsonMapper.builder().build();
        ObjectNode body = mapper.createObjectNode().put("source", source).put("service", "restart-service")
                .put("environment", "prod").put("sourceEventId", "restart-first")
                .put("eventType", "UNHANDLED_EXCEPTION").put("occurredAt", Instant.now().minusSeconds(1).toString());
        body.set("exception", mapper.readTree("""
                {"type":"java.lang.IllegalStateException","message":"restart synthetic failure",
                 "stackTrace":["at org.our.sadari.RestartService.run(RestartService.java:42)"]}
                """));
        var stack = ((ObjectNode) body.get("exception")).putArray("stackTrace");
        for (int index = 0; index < 50; index++) {
            stack.add("at org.springframework.Framework.run(Framework.java:" + index + ")");
        }
        stack.add("Caused by: java.sql.SQLException: dependency unavailable");
        stack.add("at org.our.sadari.RestartService.run(RestartService.java:42)");
        long representative;
        String preservedBeforeRestart;
        String pendingHash;
        String decisionBody;
        String decisionReply;
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            try (ConfigurableApplicationContext server = start(url)) {
                HttpResponse<String> response = send(client, server, mapper.writeValueAsString(body), key);
                assertThat(response.statusCode()).isEqualTo(202);
                representative = mapper.readTree(response.body()).get("eventId").longValue();
                preservedBeforeRestart = cleanup.queryForObject(
                        "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?",
                        String.class, representative);
                assertThat(mapper.readTree(preservedBeforeRestart).at("/_triageEvidence/frames/0/sourceIndex")
                        .intValue()).isEqualTo(51);
            }
            try (ConfigurableApplicationContext server = start(url)) {
                HttpResponse<String> replay = send(client, server, mapper.writeValueAsString(body), key);
                assertThat(replay.statusCode()).isEqualTo(200);
                assertThat(mapper.readTree(replay.body()).get("replayed").booleanValue()).isTrue();
                body.put("sourceEventId", "restart-second");
                HttpResponse<String> response = send(client, server, mapper.writeValueAsString(body), key);
                assertThat(response.statusCode()).isEqualTo(200);
                JsonNode receipt = mapper.readTree(response.body());
                assertThat(receipt.get("status").stringValue()).isEqualTo("DUPLICATED");
                assertThat(receipt.get("duplicateOfEventId").longValue()).isEqualTo(representative);
                assertThat(receipt.get("occurrenceCount").longValue()).isEqualTo(2);
                String restored = cleanup.queryForObject(
                        "SELECT SANITIZED_PAYLOAD_CN FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?",
                        String.class, representative);
                assertThat(restored).isEqualTo(preservedBeforeRestart);
                var selector = new TriageAnalysisContext(new TriageEvidence(server.getBean(FingerprintV1.class)),
                        Map.of(), java.util.Set.of(), new TriageAnalysisContext.Limits());
                assertThat(selector.select(restored, true, java.util.List.of(), json -> 100, 100).ready()).isTrue();
                int port = server.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
                HttpRequest lookup = HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:" + port + "/api/v1/triage/events/" + representative))
                        .timeout(Duration.ofSeconds(20))
                        .header("Authorization", "Bearer synthetic_restart_operator_token").GET().build();
                var detail = client.send(lookup, HttpResponse.BodyHandlers.ofString());
                assertThat(detail.statusCode()).isEqualTo(200);
                assertThat(detail.body()).doesNotContain(TriageEvidence.FIELD);
                var analysisStore = server.getBean(io.aegistriage.triage.TriageAnalysisPersistence.class);
                var aiSettings = server.getBean(TriageAiSettings.class);
                var work = analysisStore.claim(aiSettings.snapshot());
                var context = selector.select(restored, true, java.util.List.of(), json -> 100, 0);
                cleanup.update("UPDATE CT_TRIAGE_ANALYSIS_JOB SET CONTEXT_CN=? WHERE TRIAGE_EVENT_SN=?",
                        context.contextJson(), representative);
                String result = """
                        {"schemaVersion":"1","summary":"재시작 검토","severity":"HIGH","rootCause":"연결 확인",
                         "evidence":[{"stackFrameIndexes":[0]}],"confidence":0.75,
                         "suggestedAction":{"type":"CREATE_ISSUE","targetRef":"sample-tracker",
                         "parameters":{"title":"장애 검토","description":"수동 확인"}}}
                        """;
                assertThat(analysisStore.finish(work,
                        new io.aegistriage.triage.TriageAnalysisPersistence.Resolution(false, null, result))).isTrue();
                var approvalStore = server.getBean(io.aegistriage.triage.TriageApprovalPersistence.class);
                assertThat(new TriageApprovalWorker(approvalStore, server.getBean(TriageApprovalSnapshot.class),
                        aiSettings, server.getBean(java.time.Clock.class)).runBatch()).isEqualTo(1);
                var pending = server.getBean(TriageEventService.class).find(representative);
                pendingHash = pending.action().actionHash();
                assertThat(pending.action().blockReason()).isNull();
                assertThat(pending.status()).isEqualTo(io.aegistriage.triage.TriageStatus.PENDING_APPROVAL);
            }
            try (ConfigurableApplicationContext server = start(url, "", source)) {
                var pending = server.getBean(TriageEventService.class).find(representative);
                assertThat(pending.status()).isEqualTo(io.aegistriage.triage.TriageStatus.PENDING_APPROVAL);
                assertThat(pending.action().actionHash()).isEqualTo(pendingHash);
                assertThat(pending.action().blockReason()).isEqualTo("TARGET_NOT_ALLOWED");
                assertThat(new TriageApprovalWorker(
                        server.getBean(io.aegistriage.triage.TriageApprovalPersistence.class),
                        server.getBean(TriageApprovalSnapshot.class), server.getBean(TriageAiSettings.class),
                        server.getBean(java.time.Clock.class)).runBatch()).isZero();
                assertThat(cleanup.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?",
                        Long.class, representative)).isEqualTo(1);
                assertThat(cleanup.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_NOTIFICATION WHERE TRIAGE_EVENT_SN=?",
                        Long.class, representative)).isEqualTo(1);
                decisionBody = mapper.writeValueAsString(mapper.createObjectNode().put("expectedVersion", 2)
                        .put("analysisVersion", 1).put("actionId", pending.action().actionId()).put("reason", "반려"));
                var response = reject(client, server, representative, decisionBody);
                assertThat(response.statusCode()).isEqualTo(200);
                decisionReply = response.body();
            }
            try (ConfigurableApplicationContext server = start(url, "", source)) {
                var replay = reject(client, server, representative, decisionBody);
                assertThat(replay.statusCode()).isEqualTo(200);
                assertThat(mapper.readTree(replay.body())).isEqualTo(mapper.readTree(decisionReply));
                var restored = server.getBean(TriageEventService.class).find(representative);
                assertThat(restored.status()).isEqualTo(io.aegistriage.triage.TriageStatus.REJECTED);
                assertThat(restored.action().actionVersion()).isEqualTo(1);
                assertThat(cleanup.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION "
                        + "WHERE TRIAGE_EVENT_SN=?", Long.class, representative)).isEqualTo(1);
            }
            assertThat(cleanup.queryForObject("""
                    SELECT COUNT(*) FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?
                    """, Long.class, sourceId)).isEqualTo(1);
        } finally {
            io.aegistriage.triage.AnalysisFixtureCleanup.forSource(cleanup, sourceId);
            cleanup.update("""
                    DELETE state FROM TH_TRIAGE_EVENT_STATE state
                    JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = state.TRIAGE_EVENT_SN
                    WHERE event.TRIAGE_SOURCE_SN = ?
                    """, sourceId);
            cleanup.update("UPDATE CT_TRIAGE_EVENT SET TRIAGE_FINGERPRINT_SN = NULL WHERE TRIAGE_SOURCE_SN = ?",
                    sourceId);
            cleanup.update("DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN = ?", sourceId);
            cleanup.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ?", sourceId);
            cleanup.update("DELETE FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN = ?", sourceId);
        }
    }

    private ConfigurableApplicationContext start(String url) {

        return start(url, "sample-tracker");
    }

    private ConfigurableApplicationContext start(String url, String targets) {

        return start(url, targets, "");
    }

    private ConfigurableApplicationContext start(String url, String targets, String decisionSource) {

        Map<String, Object> settings = new java.util.HashMap<>();
        settings.put("aegis.decision.enabled", !decisionSource.isEmpty());
        settings.put("aegis.decision.sources", decisionSource);
        settings.put("aegis.notification.enabled", false);
        settings.put("aegis.approval.enabled", false);
        settings.put("aegis.ai.enabled", false);
        settings.put("server.port", 0);
        settings.put("spring.datasource.url", url);
        settings.put("spring.datasource.username", required("AEGIS_TEST_DB_USERNAME"));
        settings.put("spring.datasource.password", required("AEGIS_TEST_DB_PASSWORD"));
        settings.put("aegis.triage.operator-token-hash", TriageApiSettings.sha256("synthetic_restart_operator_token"));
        settings.put("aegis.triage.active-key-id", "k1");
        settings.put("aegis.triage.payload-keys.k1", "c".repeat(64));
        settings.put("aegis.ai.targets", targets);
        return new SpringApplicationBuilder(AegisTriageApplication.class).profiles("db")
                .initializers(context -> context.getEnvironment().getPropertySources()
                        .addFirst(new MapPropertySource("isolated-restart-settings", settings))).run();
    }

    private HttpResponse<String> reject(HttpClient client, ConfigurableApplicationContext server,
            long eventId, String body) throws Exception {

        int port = server.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/api/v1/triage/events/" + eventId + "/rejections"))
                .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer synthetic_restart_operator_token")
                .header("Idempotency-Key", "restart-decision-key")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(HttpClient client, ConfigurableApplicationContext server,
            String body, String key) throws Exception {

        int port = server.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/triage/events"))
                .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                .header(TriageAccessFilter.KEY, key).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing integration-test setting: " + name);
        }
        return value;
    }
}

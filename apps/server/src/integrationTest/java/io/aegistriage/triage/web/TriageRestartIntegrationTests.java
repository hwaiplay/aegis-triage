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

        Map<String, Object> settings = Map.of(
                "aegis.ai.enabled", false, "server.port", 0, "spring.datasource.url", url,
                "spring.datasource.username", required("AEGIS_TEST_DB_USERNAME"),
                "spring.datasource.password", required("AEGIS_TEST_DB_PASSWORD"),
                "aegis.triage.operator-token-hash", TriageApiSettings.sha256("synthetic_restart_operator_token"),
                "aegis.triage.active-key-id", "k1", "aegis.triage.payload-keys.k1", "c".repeat(64));
        return new SpringApplicationBuilder(AegisTriageApplication.class).profiles("db")
                .initializers(context -> context.getEnvironment().getPropertySources()
                        .addFirst(new MapPropertySource("isolated-restart-settings", settings))).run();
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

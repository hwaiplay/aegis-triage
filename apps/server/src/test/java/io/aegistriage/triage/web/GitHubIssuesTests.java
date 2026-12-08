package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.aegistriage.triage.TriageExecutionPersistence.Permit;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GitHubIssuesTests {

    private static final Instant NOW = Instant.parse("2037-01-01T00:00:00Z");
    private static final String TOKEN = "synthetic-github-only-token";
    private static final String RUN_ID = "00000000-0000-0000-0000-000000000001";
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void verifiesImmutableRepositoryAndPostsExactlyApprovedTitleBodyAndCorrelationMarker() throws Exception {

        AtomicInteger posts = new AtomicInteger();
        AtomicReference<String> body = new AtomicReference<>();
        Permit permit = permit(settings(true));
        try (Server server = new Server(exchange -> {
            if (exchange.getRequestMethod().equals("GET")) {
                assertThat(exchange.getRequestURI().getPath()).isEqualTo("/repos/sample/issues-test");
                reply(exchange, 200, metadata(123));
            } else {
                posts.incrementAndGet();
                assertThat(exchange.getRequestURI().getPath()).isEqualTo("/graphql");
                assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer " + TOKEN);
                assertThat(exchange.getRequestHeaders().getFirst("X-GitHub-Api-Version")).isEqualTo("2026-03-10");
                body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                reply(exchange, 200, receipt());
            }
        }); GitHubIssues client = new GitHubIssues(settings(true), clock(), server.uri())) {
            assertThat(client.create(permit).status()).isEqualTo("SUCCEEDED");
            assertThat(posts).hasValue(1);
            assertThat(json.readTree(body.get()).at("/variables/input/repositoryId").asText()).isEqualTo("R_TEST_123");
            assertThat(json.readTree(body.get()).at("/variables/input/title").asText()).isEqualTo("정제 오류 확인");
            assertThat(json.readTree(body.get()).at("/variables/input/body").asText())
                    .isEqualTo("정제 근거만 검토\n\n<!-- aegis-triage-execution:" + permit.runId() + " -->");
            assertThat(body.get()).doesNotContain(TOKEN);
        }
    }

    @Test
    void rejectsRepositoryRecreationRedirectOrUnavailableRepositoryBeforeAnyPost() throws Exception {

        for (String response : new String[] {metadata(999), metadata(123).replace("true", "false"),
                metadata(123).replace("123", "18446744073709551739"),
                metadata(123).replace("R_TEST_123", "bad node\u0000"), "{}"}) {
            AtomicInteger posts = new AtomicInteger();
            try (Server server = new Server(exchange -> {
                if (exchange.getRequestMethod().equals("POST")) { posts.incrementAndGet(); }
                reply(exchange, 200, response);
            }); GitHubIssues client = new GitHubIssues(settings(true), clock(), server.uri())) {
                assertThat(client.create(permit(settings(true))).status()).isEqualTo("FAILED");
                assertThat(posts).hasValue(0);
            }
        }
        AtomicInteger calls = new AtomicInteger();
        try (Server server = new Server(exchange -> {
            calls.incrementAndGet();
            exchange.getResponseHeaders().add("Location", "/stolen-token");
            reply(exchange, 302, "");
        }); GitHubIssues client = new GitHubIssues(settings(true), clock(), server.uri())) {
            assertThat(client.create(permit(settings(true))).status()).isEqualTo("FAILED");
            assertThat(calls).hasValue(1);
        }
    }

    @Test
    void classifiesPostFailureAndAmbiguityWithoutRetryOrRawResponseExposure() throws Exception {

        for (int status : new int[] {400, 401, 403, 404, 422, 429, 201, 302, 500, 503}) {
            AtomicInteger posts = new AtomicInteger();
            try (Server server = new Server(exchange -> {
                if (exchange.getRequestMethod().equals("GET")) { reply(exchange, 200, metadata(123)); }
                else {
                    posts.incrementAndGet();
                    exchange.getResponseHeaders().add("Retry-After", "1");
                    exchange.getResponseHeaders().add("Location", "/unsafe-redirect");
                    reply(exchange, status, "provider-secret " + TOKEN);
                }
            }); GitHubIssues client = new GitHubIssues(settings(true), clock(), server.uri())) {
                var result = client.create(permit(settings(true)));
                assertThat(result.status()).isEqualTo(status >= 400 && status < 500 ? "FAILED" : "UNKNOWN");
                assertThat(result.toString()).doesNotContain(TOKEN, "provider-secret", "unsafe-redirect");
                assertThat(posts).hasValue(1);
            }
        }
    }

    @Test
    void rejectsMalformedOversizeOrWrongDestinationReceiptsAsUnknown() throws Exception {

        for (String body : new String[] {"{}", receipt() + "{}", receipt().replace("sample/", "other/"),
                receipt().replace("\"number\":7", "\"number\":null"), "x".repeat(16385),
                receipt().replace("R_TEST_123", "R_OTHER"),
                receipt().replace(RUN_ID, "wrong-mutation-id"),
                receipt().replace("{\"data\":", "{\"errors\":[{\"message\":\"provider-secret\"}],\"data\":"),
                receipt().replace("\"number\":7", "\"number\":7,\"number\":8")}) {
            AtomicInteger posts = new AtomicInteger();
            try (Server server = new Server(exchange -> {
                if (exchange.getRequestMethod().equals("GET")) { reply(exchange, 200, metadata(123)); }
                else { posts.incrementAndGet(); reply(exchange, 200, body); }
            }); GitHubIssues client = new GitHubIssues(settings(true), clock(), server.uri())) {
                assertThat(client.create(permit(settings(true))).status()).isEqualTo("UNKNOWN");
                assertThat(posts).hasValue(1);
            }
        }
    }

    @Test
    void receivingBodyThenLosingResponseNeverRetransmitsTheBody() throws Exception {

        AtomicInteger receivedBodies = new AtomicInteger();
        try (Server server = new Server(exchange -> {
            if (exchange.getRequestMethod().equals("GET")) { reply(exchange, 200, metadata(123)); }
            else {
                if (exchange.getRequestBody().readAllBytes().length > 0) { receivedBodies.incrementAndGet(); }
                exchange.close();
            }
        }); GitHubIssues client = new GitHubIssues(settings(true), clock(), server.uri())) {
            assertThat(client.create(permit(settings(true))).status()).isEqualTo("UNKNOWN");
            assertThat(receivedBodies).hasValue(1);
        }
    }

    @Test
    void timeoutDisabledAndUnsafeInputNeverCauseUnboundedCalls() throws Exception {

        AtomicInteger calls = new AtomicInteger();
        try (Server server = new Server(exchange -> {
            calls.incrementAndGet();
            if (exchange.getRequestMethod().equals("GET")) { reply(exchange, 200, metadata(123)); }
            else {
                try { Thread.sleep(1300); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                exchange.close();
            }
        }); GitHubIssues client = new GitHubIssues(settings(true), clock(), server.uri());
                GitHubIssues disabled = new GitHubIssues(settings(false), clock(), server.uri())) {
            assertThat(disabled.create(permit(settings(false))).status()).isEqualTo("FAILED");
            assertThat(calls).hasValue(0);
            assertThat(client.create(permit(settings(true))).status()).isEqualTo("UNKNOWN");
            assertThat(calls).hasValue(2);
            assertThat(GitHubIssues.safeText("hello @everyone", 256, TOKEN)).isFalse();
            assertThat(GitHubIssues.safeText(TOKEN, 256, TOKEN)).isFalse();
            assertThat(GitHubIssues.safeText("hello\u0000", 256, TOKEN)).isFalse();
        }
    }

    @Test
    void validatesConfigurationAndDoesNotPrintCredentials() {

        var configured = settings(true);
        assertThat(configured.toString()).doesNotContain(TOKEN);
        for (String repository : new String[] {"https://unsafe.test/x", "../bad", "sample/a/b", "sample/a?token=x"}) {
            assertThatThrownBy(() -> new TriageExecutionSettings(true, "target", repository, 123, TOKEN,
                    Set.of("T5BC_TEST"), 10, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(10)))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Invalid execution configuration");
        }
        assertThatThrownBy(() -> new GitHubIssues(configured, clock(), URI.create("http://example.test/")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static TriageExecutionSettings settings(boolean enabled) {

        return new TriageExecutionSettings(enabled, "sample-tracker", "sample/issues-test", 123, TOKEN,
                Set.of("T5BC_TEST"), 10, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(10));
    }

    private Permit permit(TriageExecutionSettings settings) {

        var binding = settings.binding();
        var node = json.createObjectNode().put("type", "CREATE_ISSUE").put("targetRef", "sample-tracker");
        node.putObject("parameters").put("title", "정제 오류 확인").put("description", "정제 근거만 검토");
        node.put("snapshotVersion", "2");
        node.set("binding", json.valueToTree(binding));
        String snapshot = node.toString();
        return new Permit(1, 2, RUN_ID, 1, NOW.plusSeconds(10), snapshot,
                TriageApiSettings.sha256(snapshot));
    }

    private Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    private static String metadata(long id) {
        return "{\"id\":" + id + ",\"node_id\":\"R_TEST_123\",\"full_name\":\"sample/issues-test\",\"has_issues\":true,"
                + "\"archived\":false,\"disabled\":false}";
    }
    private static String receipt() {
        return "{\"data\":{\"createIssue\":{\"clientMutationId\":\"" + RUN_ID + "\",\"issue\":{\"number\":7,"
                + "\"url\":\"https://github.com/sample/issues-test/issues/7\",\"repository\":{\"id\":\"R_TEST_123\"}}}}}";
    }
    private static void reply(HttpExchange exchange, int status, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static final class Server implements AutoCloseable {
        private final HttpServer server;
        private final java.util.concurrent.ExecutorService executor = Executors.newCachedThreadPool();

        private Server(HttpHandler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", handler);
            server.setExecutor(executor);
            server.start();
        }

        private URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }
        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}

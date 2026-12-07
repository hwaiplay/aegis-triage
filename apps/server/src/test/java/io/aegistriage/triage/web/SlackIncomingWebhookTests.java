package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SlackIncomingWebhookTests {

    private static final String WEBHOOK = "https://hooks.slack.com/services/T_SAMPLE/B_SAMPLE/synthetic-secret";
    private static final String PAYLOAD = "{\"text\":\"정제 알림\"}";

    @Test
    void sendsOneJsonPostAndRequiresExactly200WithTrimmedOk() throws Exception {

        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        try (Server server = new Server(exchange -> {
            calls.incrementAndGet();
            method.set(exchange.getRequestMethod());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, 200, " \tok\r\n".getBytes(StandardCharsets.UTF_8));
        }); SlackIncomingWebhook client = client(server, true)) {
            assertThat(client.send(PAYLOAD, deadline()).kind()).isEqualTo(SlackIncomingWebhook.Kind.SENT);
            assertThat(method).hasValue("POST");
            assertThat(contentType).hasValue("application/json");
            assertThat(body).hasValue(PAYLOAD);
            assertThat(calls).hasValue(1);
        }
        for (int status : new int[] {201, 204}) {
            try (Server server = new Server(exchange -> reply(exchange, status, new byte[0]));
                    SlackIncomingWebhook client = client(server, true)) {
                assertThat(client.send(PAYLOAD, deadline()).kind()).isEqualTo(SlackIncomingWebhook.Kind.UNKNOWN);
            }
        }
    }

    @Test
    void rejectsClientErrorsAndAllowsOnlyAnExplicitBounded429RetryHintWithoutRetrying() throws Exception {

        for (int status : new int[] {400, 401, 403, 404, 410, 500, 503}) {
            AtomicInteger calls = new AtomicInteger();
            try (Server server = new Server(exchange -> {
                calls.incrementAndGet();
                reply(exchange, status, "synthetic-response-secret".getBytes(StandardCharsets.UTF_8));
            }); SlackIncomingWebhook client = client(server, true)) {
                var result = client.send(PAYLOAD, deadline());
                assertThat(result.kind()).isEqualTo(status < 500
                        ? SlackIncomingWebhook.Kind.FAILED : SlackIncomingWebhook.Kind.UNKNOWN);
                assertThat(result.toString()).doesNotContain("synthetic-response-secret", "synthetic-secret", WEBHOOK);
                assertThat(calls).hasValue(1);
            }
        }
        for (String retry : List.of("1", "300", "", "0", "301", "-1", "1.5", "9999999999999",
                "Wed, 21 Oct 2015 07:28:00 GMT", "synthetic-response-secret", "duplicate")) {
            AtomicInteger calls = new AtomicInteger();
            try (Server server = new Server(exchange -> {
                calls.incrementAndGet();
                if (!retry.isEmpty()) {
                    exchange.getResponseHeaders().add("Retry-After", retry);
                    if (retry.equals("duplicate")) {
                        exchange.getResponseHeaders().add("Retry-After", "1");
                    }
                }
                reply(exchange, 429, "synthetic-response-secret".getBytes(StandardCharsets.UTF_8));
            }); SlackIncomingWebhook client = client(server, true)) {
                var result = client.send(PAYLOAD, deadline());
                boolean allowed = retry.equals("1") || retry.equals("300");
                assertThat(result.kind()).isEqualTo(allowed
                        ? SlackIncomingWebhook.Kind.RETRY : SlackIncomingWebhook.Kind.FAILED);
                assertThat(result.retryAfter()).isEqualTo(allowed ? Duration.ofSeconds(Long.parseLong(retry)) : null);
                assertThat(result.toString()).doesNotContain("synthetic-response-secret");
                assertThat(calls).hasValue(1);
            }
        }
    }

    @Test
    void unexpectedMalformedOversizedRedirectAndLostResponsesStayUnknownWithoutAnotherPost() throws Exception {

        for (String mode : List.of("unexpected", "malformed", "oversized", "redirect", "disconnect")) {
            AtomicInteger calls = new AtomicInteger();
            try (Server server = new Server(exchange -> {
                calls.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                if (mode.equals("disconnect")) {
                    exchange.close();
                } else if (mode.equals("redirect")) {
                    exchange.getResponseHeaders().set("Location", WEBHOOK);
                    reply(exchange, 302, new byte[0]);
                } else {
                    byte[] bytes = mode.equals("oversized") ? " ".repeat(16385).getBytes(StandardCharsets.UTF_8)
                            : mode.equals("malformed") ? new byte[] {(byte) 0xc3, (byte) 0x28}
                            : "synthetic-response-secret".getBytes(StandardCharsets.UTF_8);
                    reply(exchange, 200, bytes);
                }
            }); SlackIncomingWebhook client = client(server, true)) {
                var result = client.send(PAYLOAD, deadline());
                assertThat(result.kind()).isEqualTo(SlackIncomingWebhook.Kind.UNKNOWN);
                assertThat(result.toString()).doesNotContain("synthetic-response-secret", WEBHOOK);
                assertThat(calls).hasValue(1);
            }
        }
    }

    @Test
    void absoluteDeadlineIncludesStalledBodyAndDoesNotDependOnClockAdvancing() throws Exception {

        CountDownLatch headersSent = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        Instant now = Instant.parse("2026-12-07T00:00:00Z");
        try (Server server = new Server(exchange -> {
            int attempt = calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (attempt == 1) {
                reply(exchange, 200, new byte[] {'o', 'k'});
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('o');
            exchange.getResponseBody().flush();
            headersSent.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        }); SlackIncomingWebhook client = new SlackIncomingWebhook(settings(true),
                Clock.fixed(now, java.time.ZoneOffset.UTC), server.uri())) {
            assertThat(client.send(PAYLOAD, now.plusSeconds(10)).kind()).isEqualTo(SlackIncomingWebhook.Kind.SENT);
            long started = System.nanoTime();
            assertThat(client.send(PAYLOAD, now.plusSeconds(2)).kind())
                    .isEqualTo(SlackIncomingWebhook.Kind.UNKNOWN);
            assertThat(headersSent.getCount()).isZero();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
            assertThat(calls).hasValue(2);
        } finally {
            release.countDown();
        }
    }

    @Test
    void disabledExpiredOversizedInvalidUnicodeAndCredentialPayloadsNeverReachTheNetwork() throws Exception {

        AtomicInteger calls = new AtomicInteger();
        try (Server server = new Server(exchange -> {
            calls.incrementAndGet();
            reply(exchange, 200, new byte[] {'o', 'k'});
        }); SlackIncomingWebhook enabled = client(server, true);
                SlackIncomingWebhook disabled = client(server, false)) {
            assertThat(disabled.send(PAYLOAD, deadline()).kind()).isEqualTo(SlackIncomingWebhook.Kind.FAILED);
            assertThat(enabled.send(PAYLOAD, Instant.now().minusSeconds(1)).kind())
                    .isEqualTo(SlackIncomingWebhook.Kind.UNKNOWN);
            for (String payload : List.of("", "a".repeat(16385), "한".repeat(5462), "\ud800", WEBHOOK)) {
                assertThat(enabled.send(payload, deadline()).kind()).isEqualTo(SlackIncomingWebhook.Kind.FAILED);
            }
            assertThat(enabled.send(null, deadline()).kind()).isEqualTo(SlackIncomingWebhook.Kind.FAILED);
            assertThat(calls).hasValue(0);
        }
        for (String endpoint : List.of("https://example.invalid/", "http://localhost:1234/",
                "http://127.0.0.1:1234/?secret=sample", "http://127.0.0.1:1234/other")) {
            assertThatThrownBy(() -> new SlackIncomingWebhook(settings(true),
                    Clock.systemUTC(), URI.create(endpoint))).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Only an isolated loopback endpoint is allowed").hasNoCause();
        }
    }

    @Test
    void interruptedWaitRestoresTheFlagAndReturnsOnlyASafeReason() throws Exception {

        try (Server server = new Server(exchange -> reply(exchange, 200, new byte[] {'o', 'k'}));
                SlackIncomingWebhook client = client(server, true)) {
            Thread.currentThread().interrupt();
            try {
                var result = client.send(PAYLOAD, deadline());
                assertThat(result.kind()).isEqualTo(SlackIncomingWebhook.Kind.UNKNOWN);
                assertThat(result.reasonCode()).isEqualTo("INTERRUPTED");
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {
                Thread.interrupted();
            }
        }
    }

    private SlackIncomingWebhook client(Server server, boolean enabled) {

        return new SlackIncomingWebhook(settings(enabled), Clock.systemUTC(), server.uri());
    }

    private TriageNotificationSettings settings(boolean enabled) {

        return new TriageNotificationSettings(enabled, WEBHOOK, Duration.ofSeconds(3), Duration.ofSeconds(10),
                Duration.ofSeconds(30), Duration.ofSeconds(1));
    }

    private static Instant deadline() {

        return Instant.now().plusSeconds(30);
    }

    private static void reply(HttpExchange exchange, int status, byte[] body) throws IOException {

        exchange.getRequestBody().readAllBytes();
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static final class Server implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService executor = Executors.newFixedThreadPool(2);

        private Server(HttpHandler handler) throws IOException {

            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", handler);
            server.start();
        }

        private URI uri() {

            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        }

        @Override
        public void close() {

            server.stop(0);
            executor.shutdownNow();
        }
    }
}

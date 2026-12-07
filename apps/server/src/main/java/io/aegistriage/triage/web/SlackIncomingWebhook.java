package io.aegistriage.triage.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

final class SlackIncomingWebhook implements AutoCloseable {

    private static final int MAX_BYTES = 16384;
    private final TriageNotificationSettings settings;
    private final Clock clock;
    private final URI endpoint;
    private final HttpClient client;

    SlackIncomingWebhook(TriageNotificationSettings settings, Clock clock) {

        this(settings, clock, settings.webhookUri(), false);
    }

    // 운영 주소 검증을 우회하지 않는 격리 HTTP 테스트 전용 생성자.
    SlackIncomingWebhook(TriageNotificationSettings settings, Clock clock, URI endpoint) {

        this(settings, clock, endpoint, true);
    }

    private SlackIncomingWebhook(TriageNotificationSettings settings, Clock clock, URI endpoint, boolean test) {

        this.settings = Objects.requireNonNull(settings);
        this.clock = Objects.requireNonNull(clock);
        if (test && (endpoint == null || !"http".equals(endpoint.getScheme())
                || !"127.0.0.1".equals(endpoint.getHost()) || endpoint.getPort() < 1
                || endpoint.getUserInfo() != null || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null || !"/".equals(endpoint.getRawPath()))) {
            throw new IllegalArgumentException("Only an isolated loopback endpoint is allowed");
        }
        this.endpoint = endpoint;
        client = HttpClient.newBuilder().connectTimeout(settings.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    }

    Delivery send(String payloadJson, Instant deadline) {

        if (!settings.enabled()) {
            return new Delivery(Kind.FAILED, "DISABLED", null);
        }
        if (Thread.currentThread().isInterrupted()) {
            return new Delivery(Kind.UNKNOWN, "INTERRUPTED", null);
        }
        if (payloadJson == null || payloadJson.isBlank() || payloadJson.length() > MAX_BYTES
                || !StandardCharsets.UTF_8.newEncoder().canEncode(payloadJson)
                || payloadJson.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES
                || payloadJson.contains(settings.webhookUrl())) {
            return new Delivery(Kind.FAILED, "INVALID_PAYLOAD", null);
        }
        long started = System.nanoTime();
        Duration remaining = deadline == null ? Duration.ZERO : Duration.between(clock.instant(), deadline);
        Duration timeout = remaining.compareTo(settings.requestTimeout()) < 0 ? remaining : settings.requestTimeout();
        if (timeout.isZero() || timeout.isNegative()) {
            return new Delivery(Kind.UNKNOWN, "DEADLINE_EXCEEDED", null);
        }
        CompletableFuture<HttpResponse<byte[]>> future = null;
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(new OncePublisher(payloadJson.getBytes(StandardCharsets.UTF_8))).build();
            future = client.sendAsync(request, response -> new BoundedBody());
            long wait = timeout.toNanos() - (System.nanoTime() - started);
            if (wait <= 0) {
                throw new TimeoutException();
            }
            return classify(future.get(wait, TimeUnit.NANOSECONDS));
        } catch (TimeoutException exception) {
            return new Delivery(Kind.UNKNOWN, "TIMEOUT", null);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new Delivery(Kind.UNKNOWN, "INTERRUPTED", null);
        } catch (ExecutionException | IllegalArgumentException | IllegalStateException
                | java.util.concurrent.RejectedExecutionException exception) {
            return new Delivery(Kind.UNKNOWN, "RESULT_UNKNOWN", null);
        } finally {
            if (future != null && !future.isDone()) {
                future.cancel(true);
            }
        }
    }

    @Override
    public void close() {

        client.shutdownNow();
    }

    private Delivery classify(HttpResponse<byte[]> response) {

        if (response.statusCode() == 429) {
            List<String> values = response.headers().allValues("Retry-After");
            if (values.size() == 1 && values.getFirst().matches("[1-9][0-9]{0,2}")) {
                int seconds = Integer.parseInt(values.getFirst());
                if (seconds <= 300) {
                    return new Delivery(Kind.RETRY, "RATE_LIMITED", Duration.ofSeconds(seconds));
                }
            }
            return new Delivery(Kind.FAILED, "INVALID_RETRY_AFTER", null);
        }
        if (response.statusCode() >= 400 && response.statusCode() < 500) {
            return new Delivery(Kind.FAILED, "WEBHOOK_REJECTED", null);
        }
        if (response.statusCode() == 200) {
            try {
                String body = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(response.body())).toString();
                if (body.trim().equals("ok")) {
                    return new Delivery(Kind.SENT, "DELIVERED", null);
                }
            } catch (CharacterCodingException exception) {
                return new Delivery(Kind.UNKNOWN, "INVALID_RESPONSE", null);
            }
        }
        return new Delivery(Kind.UNKNOWN, "UNEXPECTED_RESPONSE", null);
    }

    enum Kind {
        SENT, FAILED, UNKNOWN, RETRY
    }

    record Delivery(Kind kind, String reasonCode, Duration retryAfter) {
    }

    private static final class OncePublisher implements HttpRequest.BodyPublisher {

        private final HttpRequest.BodyPublisher delegate;
        private final AtomicBoolean subscribed = new AtomicBoolean();

        private OncePublisher(byte[] content) {

            delegate = HttpRequest.BodyPublishers.ofByteArray(content);
        }

        @Override
        public long contentLength() {

            return delegate.contentLength();
        }

        @Override
        public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {

            if (subscribed.compareAndSet(false, true)) {
                delegate.subscribe(subscriber);
            } else {
                subscriber.onSubscribe(new Flow.Subscription() {

                    @Override
                    public void request(long count) {
                    }

                    @Override
                    public void cancel() {
                    }
                });
                subscriber.onError(new IllegalStateException("Repeated webhook transmission blocked"));
            }
        }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {

        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {

            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription value) {

            subscription = value;
            value.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {

            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_BYTES - bytes.size()) {
                    subscription.cancel();
                    body.completeExceptionally(new IOException("Webhook response exceeded its byte limit"));
                    return;
                }
                byte[] part = new byte[buffer.remaining()];
                buffer.get(part);
                bytes.writeBytes(part);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {

            body.completeExceptionally(new IOException("Webhook response failed"));
        }

        @Override
        public void onComplete() {

            body.complete(bytes.toByteArray());
        }
    }
}

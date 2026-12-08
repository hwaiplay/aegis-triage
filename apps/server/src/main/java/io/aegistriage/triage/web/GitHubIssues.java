package io.aegistriage.triage.web;

import io.aegistriage.triage.TriageExecutionPersistence.Permit;
import io.aegistriage.triage.TriageExecutionPersistence.Result;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 고정 GitHub 호스트에 한 번의 본문만 전송. 원시 응답·토큰을 보관하지 않음. */
final class GitHubIssues implements AutoCloseable {

    private static final int MAX_BYTES = 16384;
    private static final String CREATE_ISSUE = """
            mutation CreateTriageIssue($input: CreateIssueInput!) {
              createIssue(input: $input) {
                clientMutationId issue { number url repository { id } }
              }
            }
            """;
    private final TriageExecutionSettings settings;
    private final Clock clock;
    private final URI base;
    private final HttpClient client;
    private final JsonMapper json = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(12)
                        .maxStringLength(MAX_BYTES).maxNumberLength(32).build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    GitHubIssues(TriageExecutionSettings settings, Clock clock) {

        this(settings, clock, URI.create("https://api.github.com/"), false);
    }

    GitHubIssues(TriageExecutionSettings settings, Clock clock, URI loopback) {

        this(settings, clock, loopback, true);
    }

    private GitHubIssues(TriageExecutionSettings settings, Clock clock, URI base, boolean test) {

        if (test && (!"http".equals(base.getScheme()) || !"127.0.0.1".equals(base.getHost())
                || base.getPort() < 1 || !"/".equals(base.getRawPath()) || base.getUserInfo() != null
                || base.getRawQuery() != null || base.getRawFragment() != null)) {
            throw new IllegalArgumentException("Only isolated loopback is allowed");
        }
        this.settings = settings;
        this.clock = clock;
        this.base = base;
        client = HttpClient.newBuilder().connectTimeout(settings.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    }

    Result create(Permit permit) {

        if (!settings.enabled()) {
            return failed("EXECUTION_DISABLED");
        }
        boolean posting = false;
        try {
            JsonNode snapshot = json.readTree(permit.snapshotJson());
            var binding = settings.binding();
            if (snapshot == null || !"2".equals(snapshot.path("snapshotVersion").asText())
                    || !settings.targetRef().equals(snapshot.path("targetRef").asText())
                    || !"CREATE_ISSUE".equals(snapshot.path("type").asText())
                    || !binding.provider().equals(snapshot.path("binding").path("provider").asText())
                    || !binding.destinationId().equals(snapshot.path("binding").path("destinationId").asText())
                    || !binding.registryRevision().equals(snapshot.path("binding").path("registryRevision").asText())
                    || !UUID.fromString(permit.runId()).toString().equals(permit.runId())) {
                return failed("INVALID_ACTION");
            }
            JsonNode parameters = snapshot.path("parameters");
            String title = parameters.path("title").asText();
            String description = parameters.path("description").asText();
            if (!safeText(title, 256, settings.token()) || !safeText(description, 2048, settings.token())) {
                return failed("INVALID_ACTION");
            }
            URI repository = base.resolve("repos/" + settings.repository());
            HttpResponse<byte[]> preflight = exchange(request(repository, permit).GET().build(), permit);
            if (preflight.statusCode() != 200) {
                return failed("REPOSITORY_UNAVAILABLE");
            }
            JsonNode target = read(preflight.body());
            if (!target.path("id").isIntegralNumber() || !target.path("id").canConvertToLong()
                    || target.path("id").longValue() != settings.repositoryId()
                    || !settings.repository().equals(target.path("full_name").asText())
                    || !target.path("has_issues").isBoolean() || !target.path("has_issues").booleanValue()
                    || !target.path("archived").isBoolean() || target.path("archived").booleanValue()
                    || !target.path("disabled").isBoolean() || target.path("disabled").booleanValue()) {
                return failed("REPOSITORY_MISMATCH");
            }
            String nodeId = target.path("node_id").asText();
            if (!target.path("node_id").isTextual() || !nodeId.matches("[A-Za-z0-9_+/=-]{1,128}")) {
                return failed("REPOSITORY_MISMATCH");
            }
            var payload = json.createObjectNode().put("query", CREATE_ISSUE);
            payload.putObject("variables").putObject("input").put("repositoryId", nodeId).put("title", title)
                    .put("body", description + "\n\n<!-- aegis-triage-execution:" + permit.runId() + " -->")
                    .put("clientMutationId", permit.runId());
            HttpRequest request = request(base.resolve("graphql"), permit)
                    .header("Content-Type", "application/json")
                    .POST(new OncePublisher(json.writeValueAsString(payload))).build();
            posting = true;
            HttpResponse<byte[]> response = exchange(request, permit);
            if (response.statusCode() >= 400 && response.statusCode() < 500) {
                return failed(response.statusCode() == 429 ? "RATE_LIMITED" : "PROVIDER_REJECTED");
            }
            if (response.statusCode() != 200) {
                return unknown("RESULT_UNKNOWN");
            }
            JsonNode envelope = read(response.body());
            JsonNode mutation = envelope.path("data").path("createIssue");
            JsonNode created = mutation.path("issue");
            if (envelope.has("errors") || !permit.runId().equals(mutation.path("clientMutationId").asText())
                    || !nodeId.equals(created.path("repository").path("id").asText())) {
                return unknown("INVALID_RECEIPT");
            }
            if (!created.path("number").isIntegralNumber() || !created.path("number").canConvertToLong()
                    || created.path("number").longValue() < 1 || created.has("pull_request")) {
                return unknown("INVALID_RECEIPT");
            }
            long number = created.path("number").longValue();
            String expected = "https://github.com/" + settings.repository() + "/issues/" + number;
            if (!expected.equals(created.path("url").asText())) {
                return unknown("INVALID_RECEIPT");
            }
            return new Result("SUCCEEDED", "ISSUE_CREATED", number);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return posting ? unknown("INTERRUPTED") : failed("PREFLIGHT_INTERRUPTED");
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException
                | IllegalArgumentException | IllegalStateException | tools.jackson.core.JacksonException
                | java.util.concurrent.RejectedExecutionException exception) {
            // 외부 예외의 URI·응답·인증 값을 진단이나 제품 결과로 전달하지 않음.
            return posting ? unknown("RESULT_UNKNOWN") : failed("PREFLIGHT_FAILED");
        }
    }

    static boolean safeText(String value, int limit, String token) {

        return value != null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value)
                && value.codePointCount(0, value.length()) <= limit
                && value.codePoints().noneMatch(point -> Character.isISOControl(point) && point != '\n' && point != '\t')
                && value.indexOf('@') < 0
                && new SensitiveDataMasker().mask(value, token).equals(value);
    }

    private HttpRequest.Builder request(URI uri, Permit permit) {

        Duration remaining = Duration.between(clock.instant(), permit.deadline());
        Duration timeout = remaining.compareTo(settings.requestTimeout()) < 0 ? remaining : settings.requestTimeout();
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalStateException("EXECUTION_DEADLINE_EXCEEDED");
        }
        return HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer " + settings.token())
                .header("User-Agent", "aegis-triage").header("X-GitHub-Api-Version", "2026-03-10");
    }

    private HttpResponse<byte[]> exchange(HttpRequest request, Permit permit)
            throws InterruptedException, java.util.concurrent.ExecutionException, java.util.concurrent.TimeoutException {

        CompletableFuture<HttpResponse<byte[]>> future = client.sendAsync(request, response -> new BoundedBody());
        try {
            long wait = Math.min(request.timeout().orElseThrow().toNanos(),
                    Duration.between(clock.instant(), permit.deadline()).toNanos());
            if (wait <= 0) {
                throw new IllegalStateException("EXECUTION_DEADLINE_EXCEEDED");
            }
            return future.get(wait, TimeUnit.NANOSECONDS);
        } finally {
            if (!future.isDone()) {
                future.cancel(true);
            }
        }
    }

    private JsonNode read(byte[] bytes) throws IOException {

        String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        JsonNode parsed = json.readTree(value);
        if (parsed == null || !parsed.isObject()) {
            throw new IOException("INVALID_PROVIDER_RESPONSE");
        }
        return parsed;
    }

    private Result failed(String reason) {


        return new Result("FAILED", reason, null);

    }
    private Result unknown(String reason) {

        return new Result("UNKNOWN", reason, null);
    }

    @Override
    public void close() {

        client.shutdownNow();
    }

    private static final class OncePublisher implements HttpRequest.BodyPublisher {

        private final HttpRequest.BodyPublisher delegate;
        private final AtomicBoolean subscribed = new AtomicBoolean();

        private OncePublisher(String body) {

            delegate = HttpRequest.BodyPublishers.ofByteArray(body.getBytes(StandardCharsets.UTF_8));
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
                subscriber.onError(new IllegalStateException("Repeated issue body blocked"));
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
                    body.completeExceptionally(new IOException("Provider response too large"));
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

            body.completeExceptionally(new IOException("Provider response failed"));
        }

        @Override
        public void onComplete() {

            body.complete(bytes.toByteArray());
        }
    }
}

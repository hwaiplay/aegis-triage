package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

class HttpBodiesTests {

    @Test
    void requestBodyTransmitsOnceAndRejectsASecondSubscription() {

        byte[] bytes = "한글 body".getBytes(StandardCharsets.UTF_8);
        var publisher = HttpBodies.once(bytes);
        var first = new BodyReader();
        var second = new BodyReader();
        publisher.subscribe(first);
        publisher.subscribe(second);
        assertThat(publisher.contentLength()).isEqualTo(bytes.length);
        assertThat(first.bytes.toByteArray()).isEqualTo(bytes);
        assertThat(first.completed).isTrue();
        assertThat(first.failure).isNull();
        assertThat(second.bytes.size()).isZero();
        assertThat(second.completed).isFalse();
        assertThat(second.failure).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void responseAcceptsTheExactByteLimitAcrossBuffers() {

        var body = HttpBodies.bounded(4);
        var subscription = new Demand();
        body.onSubscribe(subscription);
        body.onNext(List.of(ByteBuffer.wrap(new byte[] {1}), ByteBuffer.wrap(new byte[] {2, 3})));
        body.onNext(List.of(ByteBuffer.wrap(new byte[] {4})));
        body.onComplete();
        assertThat(body.getBody().toCompletableFuture().join()).containsExactly(1, 2, 3, 4);
        assertThat(subscription.requested).isEqualTo(3);
        assertThat(subscription.cancelled).isFalse();
    }

    @Test
    void responseOverflowCancelsAndCannotBecomeSuccessfulAfterCompletion() {

        var body = HttpBodies.bounded(3);
        var subscription = new Demand();
        body.onSubscribe(subscription);
        body.onNext(List.of(ByteBuffer.wrap(new byte[] {1, 2})));
        body.onNext(List.of(ByteBuffer.wrap(new byte[] {3, 4})));
        body.onComplete();
        assertThat(subscription.cancelled).isTrue();
        assertThatThrownBy(() -> body.getBody().toCompletableFuture().join())
                .isInstanceOf(CompletionException.class).hasCauseInstanceOf(IOException.class);
    }

    @Test
    void responseFailureDoesNotExposeOriginalErrorsAndRejectsInvalidLimits() {

        var body = HttpBodies.bounded(3);
        body.onError(new IllegalStateException("SYNTHETIC_SECRET"));
        assertThatThrownBy(() -> body.getBody().toCompletableFuture().join())
                .isInstanceOf(CompletionException.class).hasCauseInstanceOf(IOException.class)
                .satisfies(failure -> {
                    assertThat(failure.getCause().getMessage()).doesNotContain("SYNTHETIC_SECRET");
                    assertThat(failure.getCause().getCause()).isNull();
                });
        assertThatThrownBy(() -> HttpBodies.bounded(0)).isInstanceOf(IllegalArgumentException.class);
    }

    private static final class BodyReader implements Flow.Subscriber<ByteBuffer> {

        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Throwable failure;
        private boolean completed;

        @Override
        public void onSubscribe(Flow.Subscription subscription) {

            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(ByteBuffer buffer) {

            byte[] part = new byte[buffer.remaining()];
            buffer.get(part);
            bytes.writeBytes(part);
        }

        @Override
        public void onError(Throwable throwable) {

            failure = throwable;
        }

        @Override
        public void onComplete() {

            completed = true;
        }
    }

    private static final class Demand implements Flow.Subscription {

        private long requested;
        private boolean cancelled;

        @Override
        public void request(long count) {

            requested += count;
        }

        @Override
        public void cancel() {

            cancelled = true;
        }
    }
}

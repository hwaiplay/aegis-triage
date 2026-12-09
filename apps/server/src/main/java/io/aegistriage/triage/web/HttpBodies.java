package io.aegistriage.triage.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;

final class HttpBodies {

    private HttpBodies() {
    }

    static HttpRequest.BodyPublisher once(byte[] content) {

        return new OncePublisher(content);
    }

    static HttpResponse.BodySubscriber<byte[]> bounded(int maximumBytes) {

        if (maximumBytes < 1) {
            throw new IllegalArgumentException("A positive response byte limit is required");
        }
        return new BoundedBody(maximumBytes);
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
                subscriber.onError(new IllegalStateException("Repeated request body transmission blocked"));
            }
        }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {

        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int maximumBytes;
        private Flow.Subscription subscription;

        private BoundedBody(int maximumBytes) {

            this.maximumBytes = maximumBytes;
        }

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
                if (buffer.remaining() > maximumBytes - bytes.size()) {
                    subscription.cancel();
                    body.completeExceptionally(new IOException("Response exceeded its byte limit"));
                    return;
                }
                byte[] part = new byte[buffer.remaining()];
                buffer.get(part);
                bytes.writeBytes(part);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable failure) {

            body.completeExceptionally(new IOException("Response body was not completed"));
        }

        @Override
        public void onComplete() {

            body.complete(bytes.toByteArray());
        }
    }
}

package io.github.u2yyy.numenshared.core;

import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class VoiceHttp {
    static final int STT_LIMIT = 256 * 1024;
    static final int TTS_LIMIT = 8 * 1024 * 1024;
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private VoiceHttp() {}

    static final class HttpFailure extends IOException {
        private static final long serialVersionUID = 1L;
        final int status;

        HttpFailure(int status) {
            super("Voice HTTP " + status);
            this.status = status;
        }
    }

    static String failure(String operation, Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return operation + " " + error.getClass().getSimpleName()
                + (error instanceof HttpFailure http ? " HTTP " + http.status : "");
    }

    static HttpRequest.Builder request(String base, String path, String key, int timeoutMs, boolean insecure) {
        ConfigLoader.validateUrl(base, insecure, "voice");
        String url = base.replaceFirst("/+$", "");
        if (!url.endsWith(path)) url += (url.endsWith("/v1") ? "" : "/v1") + path;
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(timeoutMs));
        if (!key.isEmpty()) request.header("Authorization", "Bearer " + key);
        return request;
    }

    static <T> CompletableFuture<T> send(HttpRequest request, int limit, Function<byte[], T> decode) {
        var body = new LimitedBody(limit);
        var exchange = CLIENT.sendAsync(request, info -> {
            int status = info.statusCode();
            if (status < 200 || status >= 300) {
                body.onError(new HttpFailure(status));
            } else if (info.headers().firstValueAsLong("Content-Length").orElse(0) > limit) {
                body.tooLarge();
            }
            return body;
        });
        return body.decode(exchange, request.timeout().orElseThrow(), decode);
    }

    static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();

        LimitedBody(int limit) { this.limit = limit; }

        @Override public CompletableFuture<byte[]> getBody() { return result; }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            result.whenComplete((data, error) -> {
                if (error != null) subscription.cancel();
            });
            if (!result.isDone()) subscription.request(Long.MAX_VALUE);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (result.isDone()) return;
                if (buffer.remaining() > limit - bytes.size()) {
                    tooLarge();
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
        }

        private void tooLarge() {
            onError(new IOException("Voice HTTP response exceeds " + limit + " bytes"));
        }

        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }

        <T> CompletableFuture<T> decode(CompletableFuture<?> exchange, Duration timeout,
                                        Function<byte[], T> decode) {
            // A transport failure may precede onSubscribe. Keep the subscriber's own failure
            // when rejecting an oversized response also causes the transport to close.
            exchange.whenComplete((response, failure) -> {
                if (failure != null) result.completeExceptionally(failure);
            });
            // The JDK request timeout alone does not bound a stalled body after headers.
            var decoded = result.thenApplyAsync(decode).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
            decoded.whenComplete((value, failure) -> {
                if (failure != null) {
                    result.cancel(true);
                    exchange.cancel(true);
                }
            });
            return decoded;
        }
    }

    static CompletableFuture<byte[]> speech(HttpRequest.Builder request, JsonObject payload, double volume) {
        return send(request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build(),
                TTS_LIMIT, wav -> PcmAudioOps.decode24k(wav, volume));
    }
}

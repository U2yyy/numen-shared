package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class VoiceHttpTest {
    private static final class Subscription implements Flow.Subscription {
        final CompletableFuture<Void> cancelled = new CompletableFuture<>();
        long requested;

        @Override public void request(long count) { requested += count; }
        @Override public void cancel() { cancelled.complete(null); }
    }

    @Test void exactLimitPreservesChunkOrderAndCompletesOnlyAtEnd() {
        var body = new VoiceHttp.LimitedBody(4);
        var subscription = new Subscription();
        body.onSubscribe(subscription);
        assertTrue(subscription.requested > 0);
        body.onNext(List.of(ByteBuffer.wrap(new byte[]{1}), ByteBuffer.wrap(new byte[]{2, 3})));
        body.onNext(List.of(ByteBuffer.wrap(new byte[]{4})));
        assertFalse(body.getBody().isDone());
        body.onComplete();
        assertArrayEquals(new byte[]{1, 2, 3, 4}, body.getBody().join());
        assertFalse(subscription.cancelled.isDone());
    }

    @Test void rejectsFirstExcessByteEvenWithoutContentLength() {
        assertEquals(256 * 1024, VoiceHttp.STT_LIMIT);
        assertEquals(8 * 1024 * 1024, VoiceHttp.TTS_LIMIT);
        for (int limit : List.of(VoiceHttp.STT_LIMIT, VoiceHttp.TTS_LIMIT)) {
            var body = new VoiceHttp.LimitedBody(limit);
            var subscription = new Subscription();
            body.onSubscribe(subscription);
            body.onNext(List.of(ByteBuffer.allocate(limit - 1)));
            var excess = ByteBuffer.allocate(1);
            body.onNext(List.of(ByteBuffer.allocate(1), excess));
            assertEquals(0, excess.position());
            assertTrue(subscription.cancelled.isDone());
            var failure = assertThrows(CompletionException.class, body.getBody()::join);
            assertInstanceOf(IOException.class, failure.getCause());
            assertTrue(failure.getCause().getMessage().contains(limit + " bytes"));
        }
    }

    @Test void stalledBodyTimesOutAndCancelsTheExchange() throws Exception {
        var body = new VoiceHttp.LimitedBody(4);
        var subscription = new Subscription();
        body.onSubscribe(subscription);
        body.onNext(List.of(ByteBuffer.allocate(1)));
        var exchange = new CompletableFuture<HttpResponse<byte[]>>();
        var decoded = body.decode(exchange, Duration.ofMillis(50), bytes -> fail("partial response decoded"));
        var failure = assertThrows(ExecutionException.class, () -> decoded.get(3, TimeUnit.SECONDS));
        assertInstanceOf(TimeoutException.class, failure.getCause());
        subscription.cancelled.get(3, TimeUnit.SECONDS);
        assertThrows(java.util.concurrent.CancellationException.class, () -> exchange.get(3, TimeUnit.SECONDS));
    }

    @Test void cancellationBeforeHeadersAlsoCancelsLateSubscription() {
        var body = new VoiceHttp.LimitedBody(4);
        var exchange = new CompletableFuture<HttpResponse<byte[]>>();
        var decoded = body.decode(exchange, Duration.ofSeconds(10), bytes -> bytes.length);
        assertTrue(decoded.cancel(true));
        assertTrue(exchange.isCancelled());
        var subscription = new Subscription();
        body.onSubscribe(subscription);
        assertTrue(subscription.cancelled.isDone());
        assertEquals(0, subscription.requested);
    }

    @Test void networkFailureBeforeHeadersIsReportedImmediately() {
        var body = new VoiceHttp.LimitedBody(4);
        var failure = new IOException("connection failed");
        var result = body.decode(CompletableFuture.failedFuture(failure), Duration.ofSeconds(1), bytes -> bytes.length);
        assertSame(failure, assertThrows(CompletionException.class, result::join).getCause());
    }

    @Test void deadlineIncludesDecodingAfterTheLastByte() throws Exception {
        var body = new VoiceHttp.LimitedBody(4);
        body.onSubscribe(new Subscription());
        var release = new CompletableFuture<Integer>();
        var started = new CountDownLatch(1);
        var decoded = body.decode(body.getBody(), Duration.ofMillis(500), bytes -> {
            started.countDown();
            return release.join();
        });
        body.onNext(List.of(ByteBuffer.allocate(4)));
        body.onComplete();
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS));
            var failure = assertThrows(ExecutionException.class, () -> decoded.get(3, TimeUnit.SECONDS));
            assertInstanceOf(TimeoutException.class, failure.getCause());
        } finally {
            release.complete(4);
        }
    }
}

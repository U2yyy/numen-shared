package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import static io.github.u2yyy.numenshared.core.SharedProtocol.MAX_AUDIO_CHUNK_BYTES;
import static io.github.u2yyy.numenshared.core.SharedProtocol.MAX_GLOBAL_BUFFER_BYTES;
import static io.github.u2yyy.numenshared.core.SharedProtocol.MAX_RECORDING_BYTES;
import static io.github.u2yyy.numenshared.core.VoiceUplinkManager.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class VoiceUplinkManagerTest {
    private long now;
    private final VoiceUplinkManager uplink = new VoiceUplinkManager(() -> now);
    private final UUID alice = UUID.randomUUID();
    private final int session = uplink.connect(alice);
    private final byte[] sample = {1, 2};
    private final CompletableFuture<String> stt = new CompletableFuture<>();

    private void begin(UUID player, int sid, int id) {
        assertEquals(OK, uplink.start(player, sid, id));
        assertEquals(OK, uplink.chunk(player, sid, id, 0, sample));
    }

    private void submit(UUID player, int sid, int id, CompletableFuture<String> future) {
        begin(player, sid, id);
        assertEquals(OK, uplink.end(player, sid, id, false, pcm -> future));
    }

    @Test void orderedRawPcmSurvivesPageBoundariesAndExactFifteenSeconds() {
        byte[] data = new byte[MAX_RECORDING_BYTES];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 31);
        assertEquals(OK, uplink.start(alice, session, 1));
        for (int seq = 0; seq < 150; seq++) {
            now += 100;
            assertEquals(OK, uplink.chunk(alice, session, 1, seq, Arrays.copyOfRange(data, seq * 3200, (seq + 1) * 3200)));
        }
        assertEquals(MAX_RECORDING_BYTES, uplink.bufferedBytes());
        assertEquals(OK, uplink.end(alice, session, 1, false, pcm -> {
            assertArrayEquals(data, pcm);
            return stt;
        }));
        assertEquals(0, uplink.bufferedBytes());
        assertTrue(uplink.poll(alice, session).isEmpty());
        stt.complete("  你好  ");
        assertEquals(new VoiceUplinkManager.Completion(session, 1, OK, "你好"), uplink.poll(alice, session).orElseThrow());
        assertTrue(uplink.poll(alice, session).isEmpty());
        assertEquals(0, uplink.running());
    }

    @Test void invalidChunksRetireOnlyTheOffendingRecording() {
        assertEquals(NO_START, uplink.chunk(alice, session, 1, 0, sample));
        begin(alice, session, 1);
        assertEquals(NO_START, uplink.chunk(alice, session, 2, 0, sample));
        assertEquals(CHUNK_LIMIT, uplink.chunk(alice, session, 1, 1, new byte[MAX_AUDIO_CHUNK_BYTES + 2]));
        assertEquals(0, uplink.bufferedBytes());
        begin(alice, session, 2);
        assertEquals(BAD_PCM, uplink.chunk(alice, session, 2, 1, new byte[3]));
        assertEquals(0, uplink.bufferedBytes());
        begin(alice, session, 3);
        assertEquals(BAD_PCM, uplink.chunk(alice, session, 3, 1, new byte[0]));
        assertEquals(0, uplink.bufferedBytes());
        assertEquals(NO_START, uplink.end(alice, session, 3, false, pcm -> fail()));
        assertEquals(OK, uplink.start(alice, session, 4));
        assertEquals(BAD_PCM, uplink.end(alice, session, 4, false, pcm -> fail()));
    }

    @Test void gapsDuplicatesAndNonzeroFirstSequence() {
        assertEquals(OK, uplink.start(alice, session, 1));
        assertEquals(BAD_SEQUENCE, uplink.chunk(alice, session, 1, 1, sample));
        begin(alice, session, 2);
        assertEquals(BAD_SEQUENCE, uplink.chunk(alice, session, 2, 0, sample));
        assertEquals(0, uplink.bufferedBytes());
        begin(alice, session, 3);
        assertEquals(BAD_SEQUENCE, uplink.chunk(alice, session, 3, 2, sample));
        assertEquals(0, uplink.bufferedBytes());
        assertEquals(NO_START, uplink.chunk(alice, session, 3, 1, sample));
    }

    @Test void singleRecordingAndMonotonicIdsSurviveCancellation() {
        begin(alice, session, 4);
        assertEquals(REPLAY, uplink.start(alice, session, 4));
        assertEquals(RECORDING, uplink.start(alice, session, 5));
        assertEquals(CANCELLED, uplink.end(alice, session, 4, true, pcm -> fail()));
        assertEquals(0, uplink.bufferedBytes());
        assertEquals(REPLAY, uplink.start(alice, session, 3));
        assertEquals(REPLAY, uplink.start(alice, session, 5));
        begin(alice, session, 6);
    }

    private int fill(UUID player, int sid, int bytes) {
        assertEquals(OK, uplink.start(player, sid, 1));
        int seq = 0;
        while (bytes > 0) {
            int n = Math.min(MAX_AUDIO_CHUNK_BYTES, bytes);
            assertEquals(OK, uplink.chunk(player, sid, 1, seq++, new byte[n]));
            bytes -= n;
        }
        return seq;
    }

    @Test void totalRecordingLimit() {
        int seq = fill(alice, session, MAX_RECORDING_BYTES);
        assertEquals(RECORDING_LIMIT, uplink.chunk(alice, session, 1, seq, sample));
        assertEquals(0, uplink.bufferedBytes());
    }

    @Test void globalBudgetIsHardAndImmediatelyReusable() {
        for (int i = 0; i < 32; i++) {
            UUID id = UUID.randomUUID();
            fill(id, uplink.connect(id), 256 * 1024);
        }
        assertEquals(MAX_GLOBAL_BUFFER_BYTES, uplink.bufferedBytes());
        assertEquals(OK, uplink.start(alice, session, 1));
        assertEquals(BUFFER_LIMIT, uplink.chunk(alice, session, 1, 0, sample));
        assertEquals(NO_START, uplink.chunk(alice, session, 1, 0, sample));
        uplink.close();
        assertEquals(0, uplink.bufferedBytes());
        begin(alice, uplink.connect(alice), 1);
    }

    @Test void idleDeadlineIsMeasuredFromLastChunkEvenBetweenTicks() {
        begin(alice, session, 1);
        now = 2999;
        assertTrue(uplink.poll(alice, session).isEmpty());
        assertEquals(OK, uplink.chunk(alice, session, 1, 1, sample));
        now += 3000;
        assertEquals(IDLE, uplink.poll(alice, session).orElseThrow().result());
        assertEquals(0, uplink.bufferedBytes());
        begin(alice, session, 2);
        now += 3000;
        assertEquals(IDLE, uplink.end(alice, session, 2, false, pcm -> fail()));
        begin(alice, session, 3);
        now += 3000;
        assertEquals(IDLE, uplink.chunk(alice, session, 3, 1, sample));
        assertEquals(0, uplink.bufferedBytes());
    }

    @Test void onePendingPerSpeakerAndTwoGlobally() {
        submit(alice, session, 1, stt);
        begin(alice, session, 2);
        assertEquals(BUSY, uplink.end(alice, session, 2, false, pcm -> fail()));
        UUID bob = UUID.randomUUID(), carol = UUID.randomUUID();
        var second = new CompletableFuture<String>();
        submit(bob, uplink.connect(bob), 1, second);
        int sid = uplink.connect(carol);
        begin(carol, sid, 1);
        assertEquals(STT_LIMIT, uplink.end(carol, sid, 1, false, pcm -> fail()));
        assertEquals(0, uplink.bufferedBytes());
        assertEquals(2, uplink.running());
        uplink.disconnect(bob);
        assertTrue(second.isCancelled());
        var third = new CompletableFuture<String>();
        submit(carol, sid, 2, third);
        uplink.close();
        assertTrue(stt.isCancelled());
        assertTrue(third.isCancelled());
        assertEquals(0, uplink.running());
    }

    @Test void rateLimitAppliesAtSubmissionEvenOnFailure() {
        submit(alice, session, 1, stt);
        stt.completeExceptionally(new TimeoutException("private payload"));
        assertEquals(new VoiceUplinkManager.Completion(session, 1, TIMEOUT, ""), uplink.poll(alice, session).orElseThrow());
        now = 999;
        begin(alice, session, 2);
        assertEquals(TOO_SOON, uplink.end(alice, session, 2, false, pcm -> fail()));
        assertEquals(0, uplink.bufferedBytes());
        now++;
        begin(alice, session, 3);
        assertEquals(OK, uplink.end(alice, session, 3, false, pcm -> { throw new IllegalStateException("secret"); }));
        assertEquals(new VoiceUplinkManager.Completion(session, 3, FAILED, ""), uplink.poll(alice, session).orElseThrow());
        now += 1000;
        submit(alice, session, 4, CompletableFuture.completedFuture("  "));
        assertEquals(NO_SPEECH, uplink.poll(alice, session).orElseThrow().result());
    }

    @Test void disconnectAndReconnectInvalidateReplaysAndCompletedButUnpolledResults() {
        submit(alice, session, 1, stt);
        begin(alice, session, 2);
        uplink.disconnect(alice);
        assertEquals(0, uplink.bufferedBytes());
        assertTrue(stt.isCancelled());
        int next = uplink.connect(alice);
        assertTrue(next > session);
        begin(alice, next, 1);
        assertEquals(STALE_SESSION, uplink.start(alice, session, 3));
        assertEquals(STALE_SESSION, uplink.chunk(alice, session, 1, 1, sample));
        assertEquals(STALE_SESSION, uplink.end(alice, session, 1, false, pcm -> fail()));
        assertEquals(OK, uplink.end(alice, next, 1, false, pcm -> CompletableFuture.completedFuture("old")));
        int last = uplink.connect(alice);
        assertTrue(uplink.poll(alice, next).isEmpty());
        assertTrue(uplink.poll(alice, last).isEmpty());
        assertEquals(0, uplink.running());
    }

    @Test void revocationCancelsBothWithoutResettingWatermarks() {
        submit(alice, session, 1, stt);
        begin(alice, session, 2);
        assertEquals(java.util.List.of(2, 1), uplink.cancel(alice));
        assertTrue(stt.isCancelled());
        assertEquals(0, uplink.bufferedBytes());
        assertEquals(REPLAY, uplink.start(alice, session, 2));
        begin(alice, session, 3);
        assertEquals(TOO_SOON, uplink.end(alice, session, 3, false, pcm -> fail()));
    }
}

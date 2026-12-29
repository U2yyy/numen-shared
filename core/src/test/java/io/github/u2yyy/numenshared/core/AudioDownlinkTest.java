package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

class AudioDownlinkTest {
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    private final List<UUID> stopped = new ArrayList<>();
    private final List<Integer> sent = new ArrayList<>();
    private final AudioDownlink queue = new AudioDownlink((id, generation) -> stopped.add(id));

    private AudioDownlink.Clip clip(UUID id, int seq, int blocks) {
        return new AudioDownlink.Clip(id, 1, seq, new byte[blocks * BLOCK_SAMPLES * 2]);
    }

    private void tick() { queue.tick(id -> true, (clip, index) -> sent.add(clip.seq() * 10 + index)); }

    @Test void oneBudgetAcrossCompanionsAndIndependentConnections() {
        var first = clip(a, 1, 3);
        var other = new AudioDownlink((id, generation) -> fail());
        other.offer(first);
        queue.offer(first);
        queue.offer(clip(b, 2, 2));
        tick();
        assertEquals(List.of(10,11), sent);
        assertEquals(3, other.pending());
        other.tick(id -> true, (clip, index) -> assertSame(first.block(index), clip.block(index)));
        tick();
        assertEquals(List.of(10,11,12,20), sent);
        tick();
        assertEquals(List.of(10,11,12,20,21), sent);
        assertEquals(0, queue.pending());
    }

    @Test void backpressureClearsAffectedAudioIncludingPartialClipAndSendsStop() {
        queue.offer(clip(b, 1, 1));
        queue.offer(clip(a, 2, AudioDownlink.MAX_PENDING_CHUNKS - 1));
        assertEquals(AudioDownlink.MAX_PENDING_CHUNKS, queue.pending());
        tick();
        assertFalse(queue.offer(clip(a, 3, 3)));
        assertEquals(List.of(a), stopped);
        assertEquals(0, queue.pending());
        assertTrue(queue.offer(clip(a, 4, 1)));
        tick();
        assertEquals(List.of(10,20,40), sent);
    }

    @Test void sentenceLimitStopsOnlyOverflowingCompanion() {
        queue.offer(clip(b, 1, 1));
        for (int i = 0; i < 8; i++) assertTrue(queue.offer(clip(a, i, 1)));
        assertFalse(queue.offer(clip(a, 9, 1)));
        assertEquals(List.of(a), stopped);
        tick();
        assertEquals(List.of(10), sent);
    }

    @Test void rangeChangeStopAndDisconnectDropAllStaleBlocks() {
        queue.offer(clip(a, 1, 3));
        queue.offer(clip(b, 2, 4));
        queue.tick(b::equals, (clip, index) -> assertEquals(b, clip.id()));
        assertEquals(List.of(a), stopped);
        assertEquals(2, queue.pending());
        queue.stop(b, 2);
        assertEquals(List.of(a,b), stopped);
        queue.offer(clip(a, 3, 1));
        queue.disconnect();
        tick();
        assertEquals(0, queue.pending());
        assertTrue(sent.isEmpty());
        assertEquals(List.of(a,b), stopped);
    }

    @Test void slowListenerReusesCachedBlocksAfterFastListenerFinishes() {
        var shared = clip(a, 2, 3);
        var slow = new AudioDownlink((id, generation) -> fail());
        queue.offer(shared);
        slow.offer(shared);
        var fastBlocks = new ArrayList<byte[]>();
        for (int i = 0; i < 2; i++) queue.tick(id -> true, (clip, index) -> fastBlocks.add(clip.block(index)));
        assertEquals(3, fastBlocks.size());
        for (int i = 0; i < 2; i++) slow.tick(id -> true,
                (clip, index) -> assertSame(fastBlocks.get(index), clip.block(index)));
        assertEquals(0, slow.pending());
    }

    @Test void malformedClipsNeverEnterQueue() {
        for (int bytes : new int[]{0,1,MAX_CLIP_SAMPLES * 2 + 2}) {
            assertThrows(IllegalArgumentException.class, () -> new AudioDownlink.Clip(a, 1, 1, new byte[bytes]));
        }
    }
}

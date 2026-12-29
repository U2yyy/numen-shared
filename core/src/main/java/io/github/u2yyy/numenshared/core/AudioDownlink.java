package io.github.u2yyy.numenshared.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;

/** One connection, shared across all companions. Only the cursor is connection-specific. */
public final class AudioDownlink {
    public static final int MAX_PENDING_CHUNKS = MAX_CLIP_SAMPLES / BLOCK_SAMPLES;
    private static final int CHUNKS_PER_TICK = 2;

    /** The first listener reaching a block encodes it. Later connections reuse the same bytes. */
    public static final class Clip {
        private final UUID id;
        private final int generation, seq, samples;
        private final byte[][] blocks;
        private byte[] pcm;
        private int encoded;

        public Clip(UUID id, int generation, int seq, byte[] pcm) {
            samples = pcm.length / 2;
            if (samples == 0 || samples > MAX_CLIP_SAMPLES || (pcm.length & 1) != 0) {
                throw new IllegalArgumentException("Invalid PCM length");
            }
            this.id = id;
            this.generation = generation;
            this.seq = seq;
            this.pcm = pcm;
            blocks = new byte[(samples + BLOCK_SAMPLES - 1) / BLOCK_SAMPLES][];
        }

        public UUID id() { return id; }
        public int generation() { return generation; }
        public int seq() { return seq; }
        public int samples() { return samples; }
        public int blockCount() { return blocks.length; }

        public byte[] block(int index) {
            if (blocks[index] == null) {
                int start = index * BLOCK_SAMPLES;
                blocks[index] = ImaAdpcm.encode(pcm, start * 2, Math.min(BLOCK_SAMPLES, samples - start));
                if (++encoded == blocks.length) pcm = null;
            }
            return blocks[index];
        }
    }

    private static final class Cursor {
        final Clip clip;
        int next;

        Cursor(Clip clip) { this.clip = clip; }
    }

    private final Deque<Cursor> queue = new ArrayDeque<>();
    private final BiConsumer<UUID, Integer> sendStop;
    private int pending;

    public AudioDownlink(BiConsumer<UUID, Integer> sendStop) { this.sendStop = sendStop; }

    public int pending() { return pending; }

    public boolean offer(Clip clip) {
        if (clip.blockCount() > MAX_PENDING_CHUNKS - pending
                || queue.stream().filter(c -> c.clip.id.equals(clip.id)).count() >= MAX_SENTENCES) {
            stop(clip.id, clip.generation);
            return false;
        }
        queue.addLast(new Cursor(clip));
        pending += clip.blockCount();
        return true;
    }

    public void tick(Predicate<UUID> audible, ObjIntConsumer<Clip> send) {
        int budget = CHUNKS_PER_TICK;
        while (budget > 0 && !queue.isEmpty()) {
            var cursor = queue.getFirst();
            var clip = cursor.clip;
            if (!audible.test(clip.id)) {
                stop(clip.id, clip.generation);
                continue;
            }
            send.accept(clip, cursor.next++);
            pending--;
            budget--;
            if (cursor.next == clip.blockCount()) queue.removeFirst();
        }
    }

    public void stop(UUID id, int generation) {
        queue.removeIf(cursor -> {
            if (!cursor.clip.id.equals(id)) return false;
            pending -= cursor.clip.blockCount() - cursor.next;
            return true;
        });
        sendStop.accept(id, generation);
    }

    public void disconnect() {
        queue.clear();
        pending = 0;
    }
}

package io.github.u2yyy.numenshared;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Integrated-world services supplied by the client entrypoint. */
public interface HostServices extends AutoCloseable {
    void ensureAttached(UUID id, Runnable started, Runnable ended, Consumer<String> delta, Consumer<String> reply,
                        Runnable seatReset, Consumer<String> ownerQuery);
    void detach(UUID id);
    boolean attached(UUID id);
    boolean acceptsInput(UUID id);
    boolean isCompletelyIdle(UUID id);
    boolean hasBackgroundWork(UUID id);
    boolean voiceBound(UUID id);
    boolean isSttConfigured();
    void manageVoice(UUID id, boolean managed);
    void play(UUID id, int generation, int clipSeq, byte[] pcm);
    void stopPlayback(UUID id, int generation);
    void abort(UUID id);
    CompletableFuture<String> transcribe(byte[] pcm16k);
    CompletableFuture<byte[]> synthesize(UUID id, String sentence);
    @Override void close();
}

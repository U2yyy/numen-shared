package io.github.u2yyy.numenshared.core;

import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;

/** Server-thread scheduler. Provider threads only complete futures, never deliver clips. */
public final class SerialTtsEngine {
    public enum State { SILENT, SYNTHESIZING }
    public enum Priority { NORMAL, URGENT }
    private enum Turn { IDLE, COLLECTING, DISCARDED }
    public static final int PREFETCH = 2;
    static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final class Segment {
        final String text;
        CompletableFuture<byte[]> source;
        CompletableFuture<byte[]> result;

        Segment(String text) { this.text = text; }
    }

    private final Deque<Segment> queue = new ArrayDeque<>();
    private final String name;
    private final int limit;
    private final StreamingSentenceBuffer stream;
    private final Function<String, CompletableFuture<byte[]>> synth;
    private final Runnable stopped;
    private final Duration timeout;
    private int generation;
    private String problem = "";
    private Turn turn = Turn.IDLE;
    private boolean submitted;

    public SerialTtsEngine(String name, Config.Tts tts, Function<String, CompletableFuture<byte[]>> synth,
                           Runnable stopped) {
        this(name, tts, synth, stopped, TIMEOUT);
    }

    SerialTtsEngine(String name, Config.Tts tts, Function<String, CompletableFuture<byte[]>> synth,
                    Runnable stopped, Duration timeout) {
        this.name = name;
        this.limit = tts.maxCharsPerSegment();
        this.stream = new StreamingSentenceBuffer(limit);
        stream.beginTurn(name);
        this.synth = synth;
        this.stopped = stopped;
        this.timeout = timeout;
    }

    public State state() { return queue.isEmpty() ? State.SILENT : State.SYNTHESIZING; }
    public String problem() { return problem; }
    public int generation() { return generation; }
    public int pending() { return queue.size(); }

    public void say(String raw, Priority priority) {
        enqueue(SentenceSplitter.split(raw, name, limit), priority);
    }

    public void beginTurn() {
        stream.reset();
        submitted = false;
        turn = Turn.COLLECTING;
    }

    public boolean appendDelta(String content, Priority priority) {
        if (turn != Turn.COLLECTING) return false;
        var parts = stream.append(content);
        if (!enqueue(parts, submitted ? Priority.NORMAL : priority)) return false;
        submitted = true;
        return true;
    }

    public boolean finishTurn(String raw, Priority priority) {
        boolean accepted = turn != Turn.DISCARDED
                && enqueue(stream.finish(raw), submitted ? Priority.NORMAL : priority);
        endTurn();
        return accepted;
    }

    public void endTurn() {
        stream.reset();
        submitted = false;
        turn = Turn.IDLE;
    }

    public void discardTurn() {
        if (turn != Turn.COLLECTING) return;
        stream.reset();
        submitted = false;
        turn = Turn.DISCARDED;
    }

    private boolean enqueue(List<String> parts, Priority priority) {
        if (parts.isEmpty()) return false;
        if (priority == Priority.URGENT) clearQueue();
        boolean accepted = false;
        for (String text : parts) {
            if (queue.size() == MAX_SENTENCES) {
                problem = "合成队列已满，已丢弃超出 8 句的语音";
                break;
            }
            queue.addLast(new Segment(text));
            accepted = true;
        }
        prefetch();
        return accepted;
    }

    private void prefetch() {
        int remaining = PREFETCH;
        for (Segment next : queue) {
            if (remaining-- == 0) break;
            if (next.source != null) continue;
            try {
                next.source = synth.apply(next.text);
            } catch (RuntimeException failure) {
                // A provider may fail synchronously while opening an HTTP request.
                next.source = CompletableFuture.failedFuture(failure);
            }
            // Time out an independent stage so cancellation still reaches the provider.
            next.result = next.source.thenApply(pcm -> {
                if (pcm.length == 0 || (pcm.length & 1) != 0 || pcm.length > 2 * MAX_CLIP_SAMPLES) {
                    throw new IllegalArgumentException("Invalid synthesized PCM");
                }
                return pcm;
            }).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
            next.result.whenComplete((pcm, failure) -> {
                if (failure != null) next.source.cancel(true);
            });
        }
    }

    public void tick(Consumer<byte[]> deliver) {
        while (!queue.isEmpty() && queue.getFirst().result.isDone()) {
            Segment head = queue.removeFirst();
            prefetch();
            byte[] pcm;
            try {
                pcm = head.result.join();
            } catch (CompletionException | CancellationException failure) {
                problem = VoiceHttp.failure("TTS", failure);
                LoggerFactory.getLogger(SerialTtsEngine.class).warn("{}", problem);
                continue;
            }
            deliver.accept(pcm);
        }
    }

    public void stop() {
        discardTurn();
        clearQueue();
    }

    private void clearQueue() {
        generation++;
        for (Segment segment : queue) {
            if (segment.source != null) segment.source.cancel(true);
        }
        queue.clear();
        stopped.run();
    }
}

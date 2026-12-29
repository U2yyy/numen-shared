package io.github.u2yyy.numenshared.core;

import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.LongSupplier;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;

/** Confined to the server thread. Only the STT provider completes futures off-thread. */
public final class VoiceUplinkManager implements AutoCloseable {
    public enum Result {
        OK(""), CANCELLED("录音已取消"), STALE_SESSION("语音连接已失效"),
        REPLAY("录音编号重复或倒退"), RECORDING("已有录音进行中"), NO_START("录音未开始或已结束"),
        BAD_SEQUENCE("录音分片序号错误"), BAD_PCM("录音分片为空或不是完整的 PCM 样本"),
        CHUNK_LIMIT("录音分片超过 24 KiB"), RECORDING_LIMIT("录音超过 15 秒"),
        BUFFER_LIMIT("服务器录音缓冲已满"), IDLE("录音分片超时"), TOO_SOON("语音提交过于频繁"),
        BUSY("上一条语音仍在识别"), STT_LIMIT("服务器语音识别繁忙，请稍后重试"),
        NO_SPEECH("未识别到语音"), TIMEOUT("语音识别超时"), FAILED("语音识别失败");

        public final String note;
        Result(String note) { this.note = note; }
    }

    public record Completion(int sessionId, int utteranceId, Result result, String text) {}
    private record Pending(int id, CompletableFuture<String> future) {}

    // Charge allocated capacity, including the last partial page. Tiny fragments cannot
    // retain a separate array per sample, and a Start alone reserves no PCM storage.
    private static final int PAGE = 4096;
    private static final class Recording {
        final int id;
        final List<byte[]> pages = new ArrayList<>();
        long lastChunk;
        int seq, size, capacity;

        Recording(int id, long now) {
            this.id = id;
            lastChunk = now;
        }

        byte[] assemble() {
            byte[] pcm = new byte[size];
            int offset = 0;
            for (byte[] page : pages) {
                int count = Math.min(page.length, size - offset);
                System.arraycopy(page, 0, pcm, offset, count);
                offset += count;
            }
            return pcm;
        }
    }

    private static final class Session {
        final int id;
        int lastId;
        long nextSubmit = Long.MIN_VALUE;
        Recording recording;
        Pending pending;

        Session(int id) { this.id = id; }
    }

    private final Map<UUID, Session> sessions = new HashMap<>();
    private final LongSupplier clock;
    private int sequence, buffered, running;

    public VoiceUplinkManager(LongSupplier clock) { this.clock = clock; }

    public int connect(UUID player) {
        disconnect(player);
        sequence = Math.incrementExact(sequence);
        sessions.put(player, new Session(sequence));
        return sequence;
    }

    public Result start(UUID player, int session, int id) {
        Session s = sessions.get(player);
        if (s == null || s.id != session) return Result.STALE_SESSION;
        if (id <= s.lastId) return Result.REPLAY;
        s.lastId = id;
        if (s.recording != null) return Result.RECORDING;
        s.recording = new Recording(id, clock.getAsLong());
        return Result.OK;
    }

    public Result chunk(UUID player, int session, int id, int seq, byte[] pcm) {
        Session s = sessions.get(player);
        if (s == null || s.id != session) return Result.STALE_SESSION;
        Recording r = s.recording;
        if (r == null || r.id != id) return Result.NO_START;
        long now = clock.getAsLong();
        if (now - r.lastChunk >= IDLE_CHUNK_TIMEOUT_MS) return release(s, Result.IDLE);
        if (seq != r.seq) return release(s, Result.BAD_SEQUENCE);
        if (pcm.length > MAX_AUDIO_CHUNK_BYTES) return release(s, Result.CHUNK_LIMIT);
        if (pcm.length == 0 || pcm.length % 2 != 0) return release(s, Result.BAD_PCM);
        if (r.size + pcm.length > MAX_RECORDING_BYTES) return release(s, Result.RECORDING_LIMIT);
        int capacity = Math.min(MAX_RECORDING_BYTES, (r.size + pcm.length + PAGE - 1) / PAGE * PAGE);
        if (capacity - r.capacity > MAX_GLOBAL_BUFFER_BYTES - buffered) return release(s, Result.BUFFER_LIMIT);
        for (int offset = 0; offset < pcm.length;) {
            if (r.size == r.capacity) {
                int length = Math.min(PAGE, MAX_RECORDING_BYTES - r.capacity);
                r.pages.add(new byte[length]);
                r.capacity += length;
                buffered += length;
            }
            int count = Math.min(pcm.length - offset, r.capacity - r.size);
            System.arraycopy(pcm, offset, r.pages.get(r.pages.size() - 1), r.size % PAGE, count);
            r.size += count;
            offset += count;
        }
        r.seq++;
        r.lastChunk = now;
        return Result.OK;
    }

    public Result end(UUID player, int session, int id, boolean cancelled,
                      Function<byte[], CompletableFuture<String>> transcribe) {
        Session s = sessions.get(player);
        if (s == null || s.id != session) return Result.STALE_SESSION;
        Recording r = s.recording;
        if (r == null || r.id != id) return Result.NO_START;
        if (cancelled) return release(s, Result.CANCELLED);
        long now = clock.getAsLong();
        if (now - r.lastChunk >= IDLE_CHUNK_TIMEOUT_MS) return release(s, Result.IDLE);
        if (r.size == 0) return release(s, Result.BAD_PCM);
        if (s.pending != null) return release(s, Result.BUSY);
        if (now < s.nextSubmit) return release(s, Result.TOO_SOON);
        if (running >= MAX_CONCURRENT_STT) return release(s, Result.STT_LIMIT);
        release(s, Result.OK);
        s.nextSubmit = now + MIN_UTTERANCE_INTERVAL_MS;
        byte[] pcm = r.assemble();
        try {
            s.pending = new Pending(id, transcribe.apply(pcm));
        } catch (RuntimeException failure) {
            // A provider can fail synchronously while opening a session or starting HTTP.
            s.pending = new Pending(id, CompletableFuture.failedFuture(failure));
        }
        running++;
        return Result.OK;
    }

    /** Called each tick. A disconnected session has no callback queued against the new player. */
    public Optional<Completion> poll(UUID player, int session) {
        Session s = sessions.get(player);
        if (s == null || s.id != session) return Optional.empty();
        Recording r = s.recording;
        if (r != null && clock.getAsLong() - r.lastChunk >= IDLE_CHUNK_TIMEOUT_MS) {
            return Optional.of(new Completion(session, r.id, release(s, Result.IDLE), ""));
        }
        Pending p = s.pending;
        if (p == null || !p.future.isDone()) return Optional.empty();
        s.pending = null;
        running--;
        String text;
        try {
            text = p.future.join().strip();
        } catch (CompletionException | CancellationException error) {
            org.slf4j.LoggerFactory.getLogger(VoiceUplinkManager.class).warn("{}", VoiceHttp.failure("STT", error));
            Throwable cause = error.getCause();
            Result result = cause instanceof TimeoutException || cause instanceof HttpTimeoutException
                    ? Result.TIMEOUT : Result.FAILED;
            return Optional.of(new Completion(session, p.id, result, ""));
        }
        return Optional.of(new Completion(session, p.id, text.isEmpty() ? Result.NO_SPEECH : Result.OK, text));
    }

    private Result release(Session s, Result result) {
        buffered -= s.recording.capacity;
        s.recording = null;
        return result;
    }

    /** Revoking permission keeps the connection's replay watermark and rate limit. */
    public List<Integer> cancel(UUID player) {
        Session s = sessions.get(player);
        var cancelled = new ArrayList<Integer>(2);
        if (s.recording != null) {
            cancelled.add(s.recording.id);
            release(s, Result.CANCELLED);
        }
        if (s.pending != null) {
            Pending pending = s.pending;
            s.pending = null;
            running--;
            pending.future.cancel(true);
            cancelled.add(pending.id);
        }
        return cancelled;
    }

    public void disconnect(UUID player) {
        if (!sessions.containsKey(player)) return;
        cancel(player);
        sessions.remove(player);
    }

    @Override public void close() {
        for (UUID player : List.copyOf(sessions.keySet())) disconnect(player);
    }

    int bufferedBytes() { return buffered; }
    int running() { return running; }
}

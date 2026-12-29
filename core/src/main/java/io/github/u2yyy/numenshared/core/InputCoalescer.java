package io.github.u2yyy.numenshared.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/** Server thread only. A foreground turn owns the busy slot, background work does not. */
public final class InputCoalescer {
    public enum State { IDLE, COLLECTING, DISPATCHED_BUSY }
    public enum Source { CHAT, VOICE }
    public record CoalescedBatch(String speakerLabel, String text) {}
    private record Pending(String speakerLabel, String text, long timestamp, long readyAt) {}
    private record NativeQuery(String speakerLabel, String words, long timestamp) {}
    private record DeliveredQuery(String query, long timestamp) {}
    private static final long CROSS_INPUT_MS = 3000L;
    private static final long DELIVERED_ECHO_MS = 5000L;
    static final int MAX_PER_SPEAKER = 16;
    static final int MAX_PENDING = 64;
    static final int MAX_MESSAGE_CHARS = 2048;
    static final int MAX_PENDING_CHARS = 16384;
    private final List<Pending> pending = new ArrayList<>();
    private final List<NativeQuery> nativeQueries = new ArrayList<>();
    private final List<DeliveredQuery> deliveredQueries = new ArrayList<>();
    private final Config.Dialogue config;
    private final LongSupplier clockMs;
    private final Consumer<String> warning;
    private State state = State.IDLE;
    private long postTurnUntil, dispatchedAt;
    private long nextWarning = Long.MIN_VALUE;
    private boolean started, postTurn;

    public InputCoalescer(Config.Dialogue config, LongSupplier clockMs, Consumer<String> warning) {
        this.config = config;
        this.clockMs = clockMs;
        this.warning = warning;
    }

    public State state() { return state; }
    public int pendingCount() { return pending.size(); }

    private static String normalize(String input) {
        return input.toLowerCase(Locale.ROOT).replaceAll("^[\\p{P}\\p{Z}\\s]+|[\\p{P}\\p{Z}\\s]+$", "");
    }

    public boolean interrupt(String text, Consumer<Boolean> stop) {
        if (text.length() > MAX_MESSAGE_CHARS) return false;
        String words = normalize(text);
        for (String keyword : config.interruptKeywords()) {
            String key = normalize(keyword);
            if (key.isEmpty() || !words.startsWith(key)) continue;
            String tail = words.substring(key.length());
            if (!tail.isEmpty() && (tail.codePointCount(0, tail.length()) > 8
                    || !tail.matches("[\\p{P}\\s\\p{Z}].*|吧|啊|啦|一下|了"))) continue;
            clearPending();
            if (config.interruptHaltsBrain()) state = State.IDLE;
            stop.accept(config.interruptHaltsBrain());
            return true;
        }
        return false;
    }

    private void warnLimit(long now, String limit) {
        if (now >= nextWarning) {
            warning.accept("Shared input rejected: " + limit);
            nextWarning = now + 5000;
        }
    }

    /** False means rejected for capacity. A paired native echo is already handled. */
    public boolean add(String speaker, String text, Source source) {
        return add(speaker, text, source, () -> { });
    }

    /** On the server thread, acknowledge admission before publishing the pending input. */
    public boolean add(String speaker, String text, Source source, Runnable accepted) {
        long now = clockMs.getAsLong();
        if (text.length() > MAX_MESSAGE_CHARS) {
            warnLimit(now, "message exceeds " + MAX_MESSAGE_CHARS + " characters");
            return false;
        }
        if (!nativeQueries.isEmpty()) {
            nativeQueries.removeIf(q -> now - q.timestamp() > CROSS_INPUT_MS);
            String words = normalize(text);
            for (var it = nativeQueries.iterator(); it.hasNext();) {
                NativeQuery q = it.next();
                if (q.speakerLabel().equals(speaker) && q.words().equals(words)) {
                    it.remove();
                    accepted.run();
                    return true;
                }
            }
        }
        int chars = text.length(), count = 0;
        for (Pending entry : pending) {
            chars += entry.text().length();
            if (entry.speakerLabel().equals(speaker)) count++;
        }
        if (count >= MAX_PER_SPEAKER || pending.size() >= MAX_PENDING || chars > MAX_PENDING_CHARS) {
            warnLimit(now, "pending message or character limit reached");
            return false;
        }
        int window = source == Source.CHAT ? config.chatCoalesceWindowMs() : config.coalesceWindowMs();
        accepted.run();
        pending.add(new Pending(speaker, text, now, now + window));
        if (state != State.DISPATCHED_BUSY) {
            postTurn = false;
            state = State.COLLECTING;
        }
        return true;
    }

    /** Pair one native query with one shared utterance, in either arrival order, before batching. */
    public void nativeQuery(String speakerLabel, String text) {
        long now = clockMs.getAsLong();
        if (text.length() > MAX_MESSAGE_CHARS) return; // Cannot match an accepted input.
        String words = normalize(text);
        if (words.isEmpty()) return;
        nativeQueries.removeIf(q -> now - q.timestamp() > CROSS_INPUT_MS);
        for (var it = pending.iterator(); it.hasNext();) {
            Pending p = it.next();
            if (now - p.timestamp() <= CROSS_INPUT_MS && p.speakerLabel().equals(speakerLabel)
                    && normalize(p.text()).equals(words)) {
                it.remove();
                finishRemoval();
                return;
            }
        }
        if (nativeQueries.size() == MAX_PENDING) nativeQueries.remove(0);
        nativeQueries.add(new NativeQuery(speakerLabel, words, now));
    }

    /** Record one shared query delivered to the seat so its own echo is ignored once without altering the text. */
    public void recordDelivered(String query) {
        long now = clockMs.getAsLong();
        deliveredQueries.removeIf(q -> now - q.timestamp() > DELIVERED_ECHO_MS);
        if (query.length() > 2 * MAX_PENDING_CHARS) {
            warnLimit(now, "delivered query exceeds echo buffer limit");
            return;
        }
        if (deliveredQueries.size() == MAX_PENDING) deliveredQueries.remove(0);
        deliveredQueries.add(new DeliveredQuery(query, now));
    }

    /** Consume one matching echo of a shared query delivered by this host. */
    public boolean consumeDelivered(String query) {
        long now = clockMs.getAsLong();
        deliveredQueries.removeIf(q -> now - q.timestamp() > DELIVERED_ECHO_MS);
        for (var it = deliveredQueries.iterator(); it.hasNext();) {
            if (it.next().query().equals(query)) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    public void removeSpeaker(String speakerLabel) {
        nativeQueries.removeIf(q -> q.speakerLabel().equals(speakerLabel));
        pending.removeIf(p -> p.speakerLabel().equals(speakerLabel));
        finishRemoval();
    }

    public void clearPending() {
        nativeQueries.clear();
        deliveredQueries.clear();
        pending.clear();
        finishRemoval();
    }

    private void finishRemoval() {
        if (pending.isEmpty() && state == State.COLLECTING) state = State.IDLE;
    }

    public Optional<CoalescedBatch> poll(boolean acceptsInput) {
        if (!acceptsInput) return Optional.empty();
        long now = clockMs.getAsLong();
        // Use the surviving first message, even when the previous dispatch never started.
        boolean overdue = !pending.isEmpty() && now - pending.get(0).timestamp() >= config.coalesceMaxWaitMs();
        if (state == State.DISPATCHED_BUSY && !started && (overdue || now - dispatchedAt >= 5000)) {
            warning.accept("Numen did not start a turn within " + (now - dispatchedAt) + " ms. Releasing the idle seat.");
            onTurnEnded();
        }
        if (state != State.COLLECTING) return Optional.empty();
        long readyAt = postTurn ? postTurnUntil : pending.get(pending.size() - 1).readyAt();
        if (!overdue && now < readyAt) return Optional.empty();
        String first = pending.get(0).speakerLabel();
        boolean single = pending.stream().allMatch(p -> p.speakerLabel().equals(first));
        String text = pending.stream().map(p -> single ? p.text() : "[" + p.speakerLabel() + "]: " + p.text())
                .collect(Collectors.joining(single ? " " : "\n"));
        pending.clear();
        state = State.DISPATCHED_BUSY;
        dispatchedAt = now;
        started = false;
        return Optional.of(new CoalescedBatch(single ? first : "party", text));
    }

    public void onTurnStarted() {
        state = State.DISPATCHED_BUSY;
        started = true;
    }

    public void onTurnEnded() {
        if (state != State.DISPATCHED_BUSY) return;
        if (pending.isEmpty()) state = State.IDLE;
        else {
            state = State.COLLECTING;
            postTurn = true;
            postTurnUntil = clockMs.getAsLong() + config.postTurnDebounceMs();
        }
    }

    public void reset() {
        clearPending();
        state = State.IDLE;
        started = false;
    }
}

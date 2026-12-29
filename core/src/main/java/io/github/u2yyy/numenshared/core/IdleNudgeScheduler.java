package io.github.u2yyy.numenshared.core;

import java.util.function.LongSupplier;

/** Counts only continuous idle time. A task restarts the backoff, a temporary pause preserves it. */
public final class IdleNudgeScheduler {
    private final long baseMs, maxMs;
    private final LongSupplier clockMs;
    private long lastAt, delayMs;

    public IdleNudgeScheduler(long baseMs, long maxMs, LongSupplier clockMs) {
        this.baseMs = baseMs;
        this.maxMs = Math.max(baseMs, maxMs);
        this.clockMs = clockMs;
        reset();
    }

    public void reset() {
        lastAt = clockMs.getAsLong();
        delayMs = baseMs;
    }

    public boolean poll(boolean enabled, boolean activeTask, boolean available) {
        long now = clockMs.getAsLong();
        if (!enabled || baseMs <= 0) {
            lastAt = now;
            return false;
        }
        if (activeTask || !available) {
            lastAt = now;
            if (activeTask) delayMs = baseMs;
            return false;
        }
        if (now - lastAt < delayMs) return false;
        lastAt = now;
        delayMs = Math.min(delayMs * 2, maxMs);
        return true;
    }
}

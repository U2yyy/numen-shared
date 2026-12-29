package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdleNudgeSchedulerTest {
    private long now;
    private final IdleNudgeScheduler nudges = new IdleNudgeScheduler(18_000, 180_000, () -> now);

    private void expectAfter(long seconds) {
        now += seconds * 1000 - 1;
        assertFalse(nudges.poll(true, false, true));
        now++;
        assertTrue(nudges.poll(true, false, true));
        assertFalse(nudges.poll(true, false, true));
    }

    @Test void doublesAndCapsAtThreeMinutes() {
        for (int seconds : new int[]{18, 36, 72, 144, 180, 180}) expectAfter(seconds);
    }

    @Test void playerInputAndTasksRestartAtBaseDelay() {
        expectAfter(18);
        now += 5000;
        nudges.reset();
        expectAfter(18);
        expectAfter(36);
        now += 80_000;
        assertFalse(nudges.poll(true, true, true));
        now += 120_000;
        assertFalse(nudges.poll(true, true, false));
        expectAfter(18);
    }

    @Test void thinkingOrNoTeammatesPostponeWithoutBreakingBackoff() {
        expectAfter(18);
        now += 2000;
        assertFalse(nudges.poll(true, false, false));
        now += 40_000;
        assertFalse(nudges.poll(true, false, false));
        expectAfter(36);
        expectAfter(72);
    }

    @Test void disabledNeverFiresAndReenablingStartsAFreshWait() {
        expectAfter(18);
        for (int i = 0; i < 3; i++) {
            now += 600_000;
            assertFalse(nudges.poll(false, false, true));
        }
        expectAfter(36);
    }

    @Test void respectsDisabledAndLongDedicatedServerIntervals() {
        var disabled = new IdleNudgeScheduler(0, 180_000, () -> now);
        var slow = new IdleNudgeScheduler(240_000, 180_000, () -> now);
        for (int i = 0; i < 2; i++) {
            now += 239_999;
            assertFalse(slow.poll(true, false, true));
            now++;
            assertTrue(slow.poll(true, false, true));
            assertFalse(disabled.poll(true, false, true));
        }
    }
}

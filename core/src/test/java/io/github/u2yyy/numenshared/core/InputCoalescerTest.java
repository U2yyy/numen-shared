package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static io.github.u2yyy.numenshared.core.InputCoalescer.Source.*;
import static io.github.u2yyy.numenshared.core.InputCoalescer.State.*;
import static org.junit.jupiter.api.Assertions.*;

class InputCoalescerTest {
    private long now;
    private final List<String> warnings = new ArrayList<>();
    private final InputCoalescer input = new InputCoalescer(Config.defaults().dialogue(), () -> now, warnings::add);

    @Test void voiceReceiptPrecedesEnqueueAndIsNotSentOnRejection() {
        List<Integer> depths = new ArrayList<>();
        Runnable receipt = () -> depths.add(input.pendingCount());
        assertTrue(input.add("A", "hello", VOICE, receipt));
        assertEquals(List.of(0), depths);
        assertEquals(1, input.pendingCount());
        assertFalse(input.add("A", "x".repeat(InputCoalescer.MAX_MESSAGE_CHARS + 1), VOICE, receipt));
        assertEquals(List.of(0), depths);
        input.nativeQuery("A", "already heard");
        assertTrue(input.add("A", "already heard", VOICE, receipt));
        assertEquals(List.of(0, 1), depths);
        assertEquals(1, input.pendingCount());
    }

    @Test void busySpeakerCannotStarveOtherPlayersOrFloodLogs() {
        input.onTurnStarted();
        for (int i = 0; i < InputCoalescer.MAX_PER_SPEAKER; i++) assertTrue(input.add("Alice", "ok", CHAT));
        for (int i = 0; i < 5000; i++) assertFalse(input.add("Alice", "private", VOICE));
        assertEquals(1, warnings.size());
        assertFalse(warnings.get(0).contains("private"));
        assertTrue(input.add("Bob", "next", VOICE));
        assertEquals(InputCoalescer.MAX_PER_SPEAKER + 1, input.pendingCount());
        assertEquals(DISPATCHED_BUSY, input.state());
        input.removeSpeaker("Alice");
        input.onTurnEnded();
        now = 1000;
        assertEquals("next", input.poll(true).orElseThrow().text());
    }

    @Test void globalLimitRejectsWithoutMovingTheDeadlineAndResetFreesCapacity() {
        for (int i = 0; i < InputCoalescer.MAX_PENDING; i++) assertTrue(input.add("player" + i, "ok", CHAT));
        now = 399;
        assertFalse(input.add("late", "rejected", VOICE));
        assertEquals(InputCoalescer.MAX_PENDING, input.pendingCount());
        now++;
        String batch = input.poll(true).orElseThrow().text();
        assertFalse(batch.contains("rejected"));
        assertEquals(InputCoalescer.MAX_PENDING, batch.lines().count());
        assertTrue(input.add("late", "accepted", CHAT));
        input.reset();
        assertEquals(0, input.pendingCount());
        assertEquals(IDLE, input.state());
    }

    @Test void messageAndAggregateCharacterCapsReleaseOnRemovalAndDispatch() {
        String full = "字".repeat(InputCoalescer.MAX_MESSAGE_CHARS);
        assertFalse(input.add("Alice", full + "x", CHAT));
        assertEquals(IDLE, input.state());
        int count = InputCoalescer.MAX_PENDING_CHARS / full.length();
        for (int i = 0; i < count; i++) assertTrue(input.add("player" + i, full, CHAT));
        assertFalse(input.add("Bob", "x", VOICE));
        input.removeSpeaker("player0");
        assertTrue(input.add("Bob", full, CHAT));
        now = 400;
        assertTrue(input.poll(true).isPresent());
        assertTrue(input.add("Bob", full, VOICE));
    }

    @Test void backgroundFollowAcceptsAnotherCommandWithinTheChatWindow() {
        input.add("A", "跟我走", CHAT);
        now = 400;
        assertTrue(input.poll(true).isPresent());
        input.onTurnStarted();
        input.onTurnEnded();
        boolean backgroundWork = true;
        String phase = null;
        boolean acceptsInput = phase == null;
        boolean completelyIdle = acceptsInput && !backgroundWork;
        now += 5000;
        input.add("A", "去挖矿", CHAT);
        now += 399;
        assertTrue(input.poll(acceptsInput).isEmpty());
        now++;
        assertFalse(completelyIdle);
        assertEquals("去挖矿", input.poll(acceptsInput).orElseThrow().text());
        assertTrue(warnings.isEmpty());
    }

    @Test void leavingRemovesAllOfTheSpeakersBufferedMessages() {
        input.add("A", "one", CHAT);
        input.add("A", "two", VOICE);
        input.removeSpeaker("A");
        assertEquals(0, input.pendingCount());
        assertEquals(IDLE, input.state());
        now = 5000;
        assertTrue(input.poll(true).isEmpty());
    }

    @Test void leavingRebasesTheCapToTheOldestRemainingMessage() {
        input.add("A", "gone", CHAT);
        for (int i = 0; i < 4; i++) {
            now += 1000;
            input.add("B", "x", VOICE);
        }
        input.removeSpeaker("A");
        assertEquals(COLLECTING, input.state());
        assertEquals(4, input.pendingCount());
        now = 4999;
        assertTrue(input.poll(true).isEmpty());
        now++;
        assertTrue(input.poll(false).isEmpty());
        assertEquals(new InputCoalescer.CoalescedBatch("B", "x x x x"), input.poll(true).orElseThrow());
    }

    @Test void leavingRemovesTheLastSpeakersVoiceWindowAndPreservesPostTurnDebounce() {
        input.add("B", "first", CHAT);
        now = 350;
        input.add("A", "gone", VOICE);
        input.removeSpeaker("A");
        now = 400;
        assertEquals("first", input.poll(true).orElseThrow().text());
        input.onTurnStarted();
        input.add("A", "gone", CHAT);
        now = 4000;
        input.add("B", "next", CHAT);
        input.removeSpeaker("A");
        assertEquals(DISPATCHED_BUSY, input.state());
        input.onTurnEnded();
        now = 4599;
        assertTrue(input.poll(true).isEmpty());
        now++;
        assertEquals("next", input.poll(true).orElseThrow().text());
    }

    @Test void modeChangeOrHostReplacementDropsStaleInputWithoutEndingAnActiveTurn() {
        input.add("A", "old", VOICE);
        input.clearPending();
        assertEquals(IDLE, input.state());
        assertEquals(0, input.pendingCount());
        input.onTurnStarted();
        input.add("B", "also old", CHAT);
        input.clearPending();
        assertEquals(DISPATCHED_BUSY, input.state());
        assertEquals(0, input.pendingCount());
        input.onTurnEnded();
        now = 6000;
        assertTrue(input.poll(true).isEmpty());
        input.add("B", "new", CHAT);
        now += 400;
        assertEquals("new", input.poll(true).orElseThrow().text());
    }

    @Test void nativeOwnerQueryMatchesOnlyOnceAndOnlyAcrossInputs() {
        input.nativeQuery("A", "  Follow! ");
        now = 100;
        input.add("A", "follow", VOICE);
        assertEquals(IDLE, input.state());
        input.add("A", "follow", CHAT);
        input.add("A", "follow", CHAT);
        now += 400;
        assertEquals("follow follow", input.poll(true).orElseThrow().text());
        input.onTurnEnded();
        input.nativeQuery("A", "mine");
        now += 3001;
        input.add("A", "mine", CHAT);
        assertEquals(1, input.pendingCount());
    }

    @Test void nativeQueryCanArriveDuringCoalescingWithoutDroppingOtherCommands() {
        input.add("B", "follow", CHAT);
        input.add("A", "follow", VOICE);
        input.add("A", "follow B", CHAT);
        now = 200;
        input.nativeQuery("A", "follow");
        now = 400;
        assertEquals("[B]: follow\n[A]: follow B", input.poll(true).orElseThrow().text());
        input.onTurnEnded();
        input.nativeQuery("A", "mine");
        input.clearPending();
        input.add("A", "mine", CHAT);
        assertEquals(1, input.pendingCount());
    }

    @Test void multipleSpeakersSwitchWindowInBothDirections() {
        input.add("player@111111 (A)", "跟我", VOICE);
        now = 100;
        input.add("B", "等等", CHAT);
        now = 490;
        assertTrue(input.poll(true).isEmpty());
        input.add("player@111111 (A)", "走吧", VOICE);
        now = 1889;
        assertTrue(input.poll(true).isEmpty());
        now++;
        assertEquals("[player@111111 (A)]: 跟我\n[B]: 等等\n[player@111111 (A)]: 走吧", input.poll(true).orElseThrow().text());
        assertEquals(DISPATCHED_BUSY, input.state());
    }

    @Test void singleSpeakerAndBusyBuffer() {
        input.add("A", "mine", CHAT);
        now = 399;
        assertTrue(input.poll(true).isEmpty());
        now++;
        assertEquals("mine", input.poll(true).orElseThrow().text());
        input.onTurnStarted();
        input.add("A", "a", VOICE);
        input.add("A", "tree", VOICE);
        now = 2000;
        assertTrue(input.poll(true).isEmpty());
        input.onTurnEnded();
        assertEquals(COLLECTING, input.state());
        now = 2599;
        assertTrue(input.poll(true).isEmpty());
        now++;
        assertEquals(new InputCoalescer.CoalescedBatch("A", "a tree"), input.poll(true).orElseThrow());
        input.onTurnEnded();
        assertEquals(IDLE, input.state());
    }

    @Test void continuousSpeechAndLongToolRun() {
        for (now = 0; now < 4000; now += 1000) {
            input.add("A", "x", VOICE);
            assertTrue(input.poll(true).isEmpty());
        }
        assertEquals("x x x x", input.poll(true).orElseThrow().text());
        input.onTurnStarted();
        input.add("B", "next", CHAT);
        now += 12000;
        assertTrue(input.poll(true).isEmpty());
        input.onTurnEnded();
        assertTrue(input.poll(false).isEmpty());
        assertEquals("next", input.poll(true).orElseThrow().text());
        assertTrue(warnings.isEmpty());
    }

    @Test void watchdogOnlyBeforeStartAndWhenIdle() {
        input.add("A", "first", VOICE);
        now = 1400;
        assertTrue(input.poll(true).isPresent());
        now += 4999;
        input.poll(true);
        assertEquals(DISPATCHED_BUSY, input.state());
        now++;
        input.poll(false);
        assertTrue(warnings.isEmpty());
        input.poll(true);
        assertEquals(1, warnings.size());
        assertEquals(IDLE, input.state());
    }

    @Test void interruptShortCommandsOnly() {
        List<Boolean> halts = new ArrayList<>();
        input.add("A", "queued", CHAT);
        assertFalse(input.interrupt("stopping", halts::add));
        assertFalse(input.interrupt("stop 是这个游戏里可以喊停的关键词", halts::add));
        assertTrue(input.interrupt("  «SHUT UP!» ", halts::add));
        assertTrue(input.interrupt("停一下，等等", halts::add));
        assertEquals(0, input.pendingCount());
        assertEquals(IDLE, input.state());
        assertEquals(List.of(true, true), halts);
    }

    @Test void watchdogReleasesOverdueSpeechWithoutAnotherDebounce() {
        input.add("A", "first", CHAT);
        now = 400;
        assertTrue(input.poll(true).isPresent());
        now = 500;
        input.add("B", "follow up", VOICE);
        now = 5400;
        assertEquals("follow up", input.poll(true).orElseThrow().text());
        assertEquals(1, warnings.size());
        assertEquals(0, input.pendingCount());
        assertTrue(input.poll(true).isEmpty());
    }

    @Test void unstartedTurnCannotHoldTheNextBatchPastItsCap() {
        input.add("A", "first", CHAT);
        now = 400;
        assertTrue(input.poll(true).isPresent());
        now = 500;
        input.add("B", "next", VOICE);
        now = 4499;
        assertTrue(input.poll(true).isEmpty());
        now++;
        assertTrue(input.poll(false).isEmpty());
        assertTrue(warnings.isEmpty());
        assertEquals("next", input.poll(true).orElseThrow().text());
        assertEquals(1, warnings.size());
    }

    @Test void optionalHaltAndEmptyList() {
        var other = new InputCoalescer(new Config.Dialogue(1, 9, 2, 1, List.of("stop"), false), () -> now, warnings::add);
        other.onTurnStarted();
        other.add("B", "wait", VOICE);
        assertTrue(other.interrupt("STOP!", halt -> assertFalse(halt)));
        assertEquals(0, other.pendingCount());
        assertEquals(DISPATCHED_BUSY, other.state());
        other.onTurnEnded();
        assertEquals(IDLE, other.state());
        var off = new InputCoalescer(new Config.Dialogue(1, 9, 2, 1, List.of(), true), () -> now, warnings::add);
        assertFalse(off.interrupt("stop", halt -> fail()));
    }

    @Test void deliveredEchoConsumesOnceSoSoloRepeatsDeliverAndNativeDedupStillWorks() {
        String speaker = "player@111111 (Alice)";
        String wire = "<query day=\"1\" time=\"06:00\" from=\"" + speaker + "\">帮我砍棵树</query>";

        input.add(speaker, "帮我砍棵树", CHAT);
        now = 400;
        assertEquals("帮我砍棵树", input.poll(true).orElseThrow().text());
        input.recordDelivered(wire);
        input.onTurnStarted();

        // Host's own echo arrives without PARTY_HINT: consumed once, never registered as nativeQuery.
        now = 450;
        assertTrue(input.consumeDelivered(wire));
        assertFalse(input.consumeDelivered(wire));

        // Repeating the exact same line shortly afterwards in solo mode must NOT be deduped.
        now = 650;
        input.add(speaker, "帮我砍棵树", CHAT);
        assertEquals(1, input.pendingCount());
        input.onTurnEnded();
        now = 1250;
        assertEquals("帮我砍棵树", input.poll(true).orElseThrow().text());
        input.onTurnStarted();
        input.onTurnEnded();

        // A genuine native R-key query (not recorded as delivered) still deduplicates shared voice/chat.
        now = 1400;
        assertFalse(input.consumeDelivered(wire));
        input.nativeQuery(speaker, "帮我砍棵树");
        now = 1500;
        input.add(speaker, "帮我砍棵树", VOICE);
        assertEquals(IDLE, input.state());
        assertEquals(0, input.pendingCount());
    }

    @Test void deliveredEchoesClearOnModeSwitchResetAndExpiry() {
        String wire = "<query from=\"A\">跟我走</query>";

        input.recordDelivered(wire);
        input.clearPending();
        assertFalse(input.consumeDelivered(wire));

        input.recordDelivered(wire);
        input.reset();
        assertFalse(input.consumeDelivered(wire));

        input.recordDelivered(wire);
        now += 5001;
        assertFalse(input.consumeDelivered(wire));
    }

    @Test void deduplicationBuffersEvictTheOldestEntryAtCapacity() {
        for (int i = 0; i <= InputCoalescer.MAX_PENDING; i++) {
            input.nativeQuery("Alice", "message " + i);
            input.recordDelivered("query " + i);
        }
        assertFalse(input.consumeDelivered("query 0"));
        assertTrue(input.consumeDelivered("query 1"));
        input.add("Alice", "message 0", CHAT);
        input.add("Alice", "message 1", CHAT);
        now = 400;
        assertEquals("message 0", input.poll(true).orElseThrow().text());
    }
}

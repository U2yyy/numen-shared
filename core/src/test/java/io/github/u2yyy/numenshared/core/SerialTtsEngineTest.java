package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.github.u2yyy.numenshared.core.SerialTtsEngine.Priority.*;
import static org.junit.jupiter.api.Assertions.*;

class SerialTtsEngineTest {
    private final Map<String, CompletableFuture<byte[]>> requests = new LinkedHashMap<>();
    private final List<Integer> played = new ArrayList<>();
    private int stops;
    private final SerialTtsEngine engine = new SerialTtsEngine("Aria", Config.defaults().voice().tts(),
            text -> requests.computeIfAbsent(text, k -> new CompletableFuture<>()), () -> stops++);

    private void tick() { engine.tick(bytes -> played.add((int) bytes[0])); }

    @Test void outOfOrderPrefetchAndToolTurnsAppendWithoutStopping() {
        engine.say("一。二。三。", NORMAL);
        assertEquals(List.of("一。", "二。"), List.copyOf(requests.keySet()));
        requests.get("二。").complete(new byte[]{2,0});
        tick();
        assertTrue(played.isEmpty());
        engine.say("工具完成。", NORMAL);
        assertEquals(4, engine.pending());
        requests.get("一。").complete(new byte[]{1,0});
        tick();
        assertEquals(List.of(1,2), played);
        requests.get("工具完成。").complete(new byte[]{4,0});
        requests.get("三。").complete(new byte[]{3,0});
        tick();
        assertEquals(List.of(1,2,3,4), played);
        assertEquals(0, stops);
        assertEquals(SerialTtsEngine.State.SILENT, engine.state());
    }

    @Test void streamingUrgencyPreemptsOnceAndToolTurnsRetainEarlierClips() {
        engine.say("旧语音。", NORMAL);
        engine.beginTurn();
        assertFalse(engine.appendDelta("注意", URGENT));
        assertEquals(0, stops);
        assertTrue(engine.appendDelta("危险！", URGENT));
        assertTrue(requests.get("旧语音。").isCancelled());
        assertEquals(List.of("旧语音。", "注意危险！"), List.copyOf(requests.keySet()));
        assertTrue(engine.appendDelta("快后退！还来得及", URGENT));
        assertTrue(engine.finishTurn("注意危险！快后退！还来得及", URGENT));

        engine.beginTurn();
        assertTrue(engine.appendDelta("处理好了。", NORMAL));
        assertFalse(engine.finishTurn("处理好了。", NORMAL));
        engine.endTurn();
        assertEquals(4, engine.pending());
        assertEquals(1, stops);

        requests.get("快后退！").complete(new byte[]{2, 0});
        tick();
        assertTrue(played.isEmpty());
        requests.get("注意危险！").complete(new byte[]{1, 0});
        tick();
        requests.get("处理好了。").complete(new byte[]{4, 0});
        requests.get("还来得及").complete(new byte[]{3, 0});
        tick();
        assertEquals(List.of(1, 2, 3, 4), played);
    }

    @Test void stopDiscardsInFlightSpeechWhileRunEndOnlyDropsItsUnfinishedTail() {
        engine.beginTurn();
        assertTrue(engine.appendDelta("收到。未完成", NORMAL));
        engine.endTurn();
        assertEquals(1, engine.pending());
        engine.beginTurn();
        assertTrue(engine.appendDelta("先等等。剩下的", NORMAL));
        engine.stop();
        assertTrue(requests.get("收到。").isCancelled());
        assertTrue(requests.get("先等等。").isCancelled());
        assertFalse(engine.appendDelta("先不说了。", NORMAL));
        assertFalse(engine.finishTurn("先等等。剩下的先不说了。", NORMAL));
        assertEquals(0, engine.pending());
        assertTrue(engine.finishTurn("新的外接回复。", NORMAL));
    }

    @Test void rejectsNinthAndLaterEvenAcrossCalls() {
        engine.say("1。2。3。4。5。6。7。", NORMAL);
        engine.say("8。9。10。", NORMAL);
        assertEquals(8, engine.pending());
        assertTrue(engine.problem().contains("已满"));
        for (int i = 1; i <= 8; i++) {
            requests.get(i + "。").complete(new byte[]{(byte) i,0});
            tick();
        }
        assertEquals(8, played.size());
        assertEquals(8, requests.size());
    }

    @Test void urgentAndStopInvalidateBothFuturesAndCompletedButUndeliveredClips() {
        engine.say("old! late! stale!", NORMAL);
        requests.get("old!").complete(new byte[]{1,0});
        engine.say("danger!", URGENT);
        assertTrue(requests.get("late!").isCancelled());
        assertFalse(requests.containsKey("stale!"));
        requests.get("danger!").complete(new byte[]{5,0});
        tick();
        assertEquals(List.of(5), played);
        engine.say("a! b! c!", NORMAL);
        engine.stop();
        assertTrue(requests.get("a!").isCancelled());
        assertTrue(requests.get("b!").isCancelled());
        assertEquals(2, engine.generation());
        assertEquals(2, stops);
        assertEquals(0, engine.pending());
        tick();
        assertEquals(List.of(5), played);
    }

    @Test void deadlineCancelsProviderAndReleasesNextSentence() {
        assertEquals(Duration.ofSeconds(30), SerialTtsEngine.TIMEOUT);
        var hung = new CompletableFuture<byte[]>();
        var timed = new SerialTtsEngine("Aria", Config.defaults().voice().tts(), s -> s.equals("hung!")
                ? hung : CompletableFuture.completedFuture(new byte[]{7,0}), () -> stops++, Duration.ofMillis(40));
        timed.say("hung! next!", NORMAL);
        assertThrows(CancellationException.class, () -> hung.get(3, TimeUnit.SECONDS));
        timed.tick(pcm -> played.add((int) pcm[0]));
        assertEquals(List.of(7), played);
        assertEquals("TTS TimeoutException", timed.problem());
    }

    @Test void failuresAndInvalidPcmSkipHeadAndNeverExposeProviderText() {
        engine.say("bad! empty! odd! large! okay!", NORMAL);
        requests.get("bad!").completeExceptionally(new IllegalStateException("private token HTTP 403"));
        tick();
        assertEquals("TTS IllegalStateException", engine.problem());
        requests.get("empty!").complete(new byte[0]);
        tick();
        requests.get("odd!").complete(new byte[1]);
        tick();
        requests.get("large!").complete(new byte[2 * SharedProtocol.MAX_CLIP_SAMPLES + 2]);
        requests.get("okay!").complete(new byte[]{8,0});
        tick();
        assertEquals(List.of(8), played);
        assertEquals("TTS IllegalArgumentException", engine.problem());
        assertEquals("STT HttpFailure HTTP 403", VoiceHttp.failure("STT", new VoiceHttp.HttpFailure(403)));
    }

    @Test void providerOpenFailureIsReportedAndDoesNotBlockNext() {
        var provider = new SerialTtsEngine("Aria", Config.defaults().voice().tts(), text -> {
            if (text.equals("first!")) throw new IllegalArgumentException("sensitive endpoint");
            return CompletableFuture.completedFuture(new byte[]{4,0});
        }, () -> stops++);
        provider.say("first! next!", NORMAL);
        provider.tick(pcm -> played.add((int) pcm[0]));
        assertEquals(List.of(4), played);
        assertEquals("TTS IllegalArgumentException", provider.problem());
    }
}

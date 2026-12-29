package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StreamingSentenceBufferTest {
    private final StreamingSentenceBuffer stream = new StreamingSentenceBuffer(180);

    @Test void characterDeltasPreserveDecimalsAbbreviationsEllipsesAndNewlines() {
        stream.beginTurn("Aria");
        String raw = "……你好！Dr. Lee has 3.14 apples... Leave a note\nAnd wait";
        var spoken = new ArrayList<String>();
        for (int i = 0; i < raw.length(); i++) spoken.addAll(stream.append(raw.substring(i, i + 1)));
        assertEquals(List.of("……你好！", "Dr. Lee has 3.14 apples...", "Leave a note"), spoken);
        assertEquals(List.of("And wait"), stream.finish(raw));
    }

    @Test void firstSentenceIsReadyBeforeToolArgumentsAndFinalOnlyAddsTail() {
        stream.beginTurn("Aria");
        assertEquals(List.of(), stream.append("我先去"));
        assertEquals(List.of("我先去看看。"), stream.append("看看。稍等"));
        // Lua arguments arrive on the tool stream. No further content event is needed for sentence one.
        assertEquals(List.of("稍等一下。"), stream.finish("我先去看看。稍等一下。"));
    }

    @Test void onlyWholePassIsSilentAcrossEveryChunkBoundary() {
        for (String pass : List.of("PASS", "  **(PaSs)**！\n", "Aria: **(PASS.)**", "## <Aria>：\n> **PASS**！",
                "**Aria**： [PASS](https://example.invalid)！", "(PA**SS).", "P![A](x)SS", "Aria![：](x)PASS")) {
            for (int i = 0; i <= pass.length(); i++) {
                stream.beginTurn("Aria");
                assertTrue(stream.append(pass.substring(0, i)).isEmpty(), pass);
                assertTrue(stream.append(pass.substring(i)).isEmpty(), pass);
                assertTrue(stream.finish(pass).isEmpty(), pass);
            }
        }
        stream.beginTurn("Aria");
        assertTrue(stream.append("PA").isEmpty());
        assertTrue(stream.append("SS!").isEmpty());
        assertEquals(List.of("PASS!", "继续走。"), stream.append(" 继续走。"));
        assertTrue(stream.finish("PASS! 继续走。").isEmpty());
    }

    @Test void bracketInsideLinkTargetDoesNotReleaseMarkdownOrMoveTheSpokenCursor() {
        stream.beginTurn("Aria");
        assertEquals(List.of("看这里！"), stream.append("看这里！"));
        assertTrue(stream.append("[桥好了！](path[").isEmpty());
        assertEquals(List.of("桥好了！"), stream.append("2)稍等"));
        assertEquals(List.of("稍等"), stream.finish("看这里！[桥好了！](path[2)稍等"));
    }

    @Test void roleAndMarkdownCanBeSplitAtAnyCharacter() {
        for (String label : List.of("<Aria>： ", "**Aria**: ")) {
            String raw = label + "**看这边！** [走吧](https://example.invalid/?a=b)! 最后一段";
            for (int i = 0; i <= raw.length(); i++) {
                stream.beginTurn("Aria");
                var spoken = new ArrayList<>(stream.append(raw.substring(0, i)));
                spoken.addAll(stream.append(raw.substring(i)));
                assertEquals(List.of("看这边！", "走吧!"), spoken, raw.substring(0, i));
                assertEquals(List.of("最后一段"), stream.finish(raw));
            }
        }
    }

    @Test void safetyLimitAppliesImmediatelyWithoutSplittingUnicodeOrReadingRole() {
        var shortStream = new StreamingSentenceBuffer(3);
        shortStream.beginTurn("Aria");
        assertTrue(shortStream.append("Aria: PASS！").isEmpty());
        assertTrue(shortStream.finish("Aria: PASS！").isEmpty());
        shortStream.beginTurn("Aria");
        assertTrue(shortStream.append("Ari").isEmpty());
        assertTrue(shortStream.append("a: 好好\uD83D").isEmpty());
        assertEquals(List.of("好好🙂"), shortStream.append("\uDE42"));
        assertEquals(List.of("走"), shortStream.finish("Aria: 好好🙂走"));
    }

    @Test void nonStreamingFinalSpeaksEverythingAndEmptyFinalClearsResidual() {
        stream.beginTurn("Aria");
        assertEquals(List.of("一。", "二。", "三"), stream.finish("一。二。三"));
        assertEquals(List.of("完整外接回复。"), stream.finish("完整外接回复。"));
        stream.beginTurn("Aria");
        assertEquals(List.of("第一句。"), stream.append("第一句。残余"));
        assertTrue(stream.finish("").isEmpty());
        assertEquals(List.of("新句。"), stream.finish("新句。"));
    }

    @Test void resetAndBeginTurnClearUnfinishedTextAndCommittedPosition() {
        stream.beginTurn("Aria");
        assertEquals(List.of("第一句。"), stream.append("第一句。残余"));
        stream.reset();
        assertEquals(List.of("清空了。"), stream.append("清空了。"));
        assertTrue(stream.append("另一个残余").isEmpty());
        stream.beginTurn("Nina");
        assertEquals(List.of("新回合。"), stream.append("<Nina> 新回合。"));
        assertTrue(stream.finish("<Nina> 新回合。").isEmpty());
    }
}

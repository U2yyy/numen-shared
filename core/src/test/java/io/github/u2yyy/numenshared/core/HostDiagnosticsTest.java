package io.github.u2yyy.numenshared.core;

import io.github.u2yyy.numenshared.core.HostDiagnostics.CompanionInfo;
import io.github.u2yyy.numenshared.core.HostDiagnostics.Snapshot;
import io.github.u2yyy.numenshared.core.InputCoalescer.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class HostDiagnosticsTest {
    private static CompanionInfo companion(String name, boolean voice, boolean attached, boolean bound) {
        return new CompanionInfo(name, voice, attached, bound, State.IDLE, 0, SerialTtsEngine.State.SILENT, "");
    }

    @Test void unsharedAndTextOnly() {
        assertTrue(HostDiagnostics.startupReport(new Snapshot(List.of(), 0, false, false, true)).isEmpty());
        assertTrue(HostDiagnostics.startupReport(new Snapshot(List.of(), 1, false, false, true)).get(0).contains("按 R"));
        var text = new Snapshot(List.of(companion("Aria", false, true, false)), 0, false, false, true);
        assertTrue(HostDiagnostics.startupReport(text).get(0).contains("全队文字已就绪"));
        var offline = new Snapshot(List.of(companion("Aria", false, false, false)), 0, true, false, true);
        assertFalse(HostDiagnostics.startupReport(offline).get(0).contains("就绪"));
    }

    static IntStream voiceCombinations() { return IntStream.range(0, 16); }

    @ParameterizedTest @MethodSource("voiceCombinations")
    void voiceReadinessRequiresAttachedBrainVoiceInputBindingAndUnmuted(int flags) {
        boolean attached = (flags & 1) != 0, bound = (flags & 2) != 0;
        boolean stt = (flags & 4) != 0, muted = (flags & 8) != 0;
        var snapshot = new Snapshot(List.of(companion("Aria", true, attached, bound),
                companion("Luna", true, true, true), companion("Mika", false, true, false)), 0, stt, muted, true);
        String text = String.join("\n", HostDiagnostics.startupReport(snapshot));
        boolean ready = attached && bound && stt && !muted;
        assertEquals(ready, text.contains("已就绪"));
        assertEquals(!attached, text.contains("大脑尚未接入"));
        assertEquals(muted, text.contains("已静音"));
        assertEquals(!stt, text.contains("尚未配置语音输入"));
        assertEquals(attached && !bound, text.contains("Aria 声线不可用"));
        assertFalse(text.contains("Mika"));
        if (ready) {
            for (String hint : List.of("Numen 原生语音键", "B", "转写回显", "3D 语音", "未装扩展", "公屏文字")) {
                assertTrue(text.contains(hint));
            }
        } else {
            assertFalse(HostDiagnostics.formatStatus(snapshot).contains("已就绪"));
        }
    }

    @Test void statusIncludesQueueAndFailureWithoutFalseReadiness() {
        var first = new CompanionInfo("Aria", true, true, true, State.DISPATCHED_BUSY, 2,
                SerialTtsEngine.State.SYNTHESIZING, "TTS TimeoutException");
        var second = new CompanionInfo("Luna", false, false, false, State.COLLECTING, 3,
                SerialTtsEngine.State.SILENT, "");
        String status = HostDiagnostics.formatStatus(new Snapshot(List.of(first, second), 0, true, false, true));
        for (String word : List.of("空闲提醒：开", "正在思考回应", "排队 2 句", "正在合成", "TTS TimeoutException",
                "全队文字", "等待房主本机座位", "已收 3 句", "待机")) assertTrue(status.contains(word));
    }
}

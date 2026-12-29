package io.github.u2yyy.numenshared.core;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public final class HostDiagnostics {
    private HostDiagnostics() {}

    public record CompanionInfo(String name, boolean voiceMode, boolean brainAttached, boolean voiceBound,
            InputCoalescer.State inputState, int pendingCount, SerialTtsEngine.State ttsState, String ttsProblem) {}

    public record Snapshot(List<CompanionInfo> companions, int unsharedCount, boolean sttConfigured,
                           boolean muted, boolean idleNudgeEnabled) {}

    public static List<String> startupReport(Snapshot snapshot) {
        if (snapshot.companions().isEmpty()) {
            return snapshot.unsharedCount() == 0 ? List.of() : List.of(
                    "[Numen Shared] 已检测到同伴，按 R 打开同伴资料页，选择「全队文字」或「全队共享（含 3D 语音）」。");
        }
        var lines = new ArrayList<String>();
        var waiting = snapshot.companions().stream().filter(c -> !c.brainAttached()).toList();
        if (!waiting.isEmpty()) lines.add(names(waiting) + " 正在等待房主本机座席，大脑尚未接入。");
        var speaking = snapshot.companions().stream().filter(CompanionInfo::voiceMode).toList();
        if (speaking.isEmpty()) {
            if (waiting.isEmpty()) lines.add("[Numen Shared] 全队文字已就绪，" + names(snapshot.companions()) + " 可接收公屏聊天。");
            return lines;
        }
        var unbound = speaking.stream().filter(c -> c.brainAttached() && !c.voiceBound()).toList();
        if (!unbound.isEmpty()) lines.add(names(unbound) + " 声线不可用，请按 R 检查语音开关和声线绑定。");
        if (!snapshot.sttConfigured()) lines.add("尚未配置语音输入，请按 R → 设置 → 语音输入填写服务商与 Key。");
        if (snapshot.muted()) lines.add("共享播报已静音，可用 /numen shared unmute 恢复。");
        if (lines.isEmpty()) {
            lines.add("[Numen Shared] 3D 共享语音已就绪（" + names(speaking) + "）。房主继续用 Numen 原生语音键，"
                    + "装了扩展的好友按住 B 说话，可看到实时录音提示、转写回显并听到 3D 语音。未装扩展的好友使用公屏文字。");
        }
        return List.copyOf(lines);
    }

    public static String formatStatus(Snapshot snapshot) {
        var status = new StringBuilder("局域网原生 R 键模式")
                .append(snapshot.sttConfigured() ? " | 已配语音输入" : " | 未配语音输入")
                .append(snapshot.muted() ? " | 3D 语音已静音" : " | 3D 语音未静音")
                .append(snapshot.idleNudgeEnabled() ? " | 空闲提醒：开" : " | 空闲提醒：关");
        if (snapshot.companions().isEmpty()) status.append(" | 请在 R 键同伴资料页开启「共享模式」");
        for (var companion : snapshot.companions()) {
            String input = switch (companion.inputState()) {
                case IDLE -> "空闲";
                case COLLECTING -> "等待多人说完（已收 " + companion.pendingCount() + " 句）";
                case DISPATCHED_BUSY -> "正在思考回应" + (companion.pendingCount() > 0
                        ? "，排队 " + companion.pendingCount() + " 句" : "");
            };
            String playback = switch (companion.ttsState()) {
                case SILENT -> "待机";
                case SYNTHESIZING -> "正在合成";
            };
            status.append('\n').append(companion.name())
                    .append(companion.voiceMode() ? " | 全队共享（含 3D 语音）" : " | 全队文字")
                    .append(companion.voiceBound() ? " | 已绑声线" : " | 未绑声线");
            if (!companion.brainAttached()) status.append(" | 等待房主本机座位");
            status.append(" | ").append(input).append(" | 播报：").append(playback);
            if (!companion.ttsProblem().isBlank()) status.append(" | 最近播报问题：").append(companion.ttsProblem());
        }
        return status.toString();
    }

    private static String names(List<CompanionInfo> companions) {
        return companions.stream().map(CompanionInfo::name).collect(Collectors.joining("、"));
    }
}

package io.github.u2yyy.numenshared.core;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record Config(int schemaVersion, Companion companion, Llm llm, Dialogue dialogue, Voice voice) {
    public record Companion(String name, String ownerNamespace, List<String> allowedPlayers,
                            String permissionPreset, int initiative, int idleNudgeSeconds, int dormantAfterTicks,
                            double teammateAlertRadius, boolean giveStarterKit, int maxChatReplyChars,
                            boolean includePartyGuide) {
        public boolean allows(UUID id, String playerName) {
            return allowedPlayers.isEmpty() || allowedPlayers.stream().anyMatch(
                    s -> s.equalsIgnoreCase(playerName) || s.equalsIgnoreCase(id.toString()));
        }
    }

    public record Llm(String baseUrl, String apiKey, String apiKeyEnv, String model, int contextWindow,
                      Integer maxTokens, String reasoningEffort, boolean allowInsecureHttp) {
        public boolean missingApiKey() {
            return apiKey.isEmpty() && !ConfigLoader.isLoopback(baseUrl);
        }
    }

    public record Dialogue(int coalesceWindowMs, int coalesceMaxWaitMs, int postTurnDebounceMs,
                           int chatCoalesceWindowMs, List<String> interruptKeywords, boolean interruptHaltsBrain) {}

    public record Voice(boolean enabled, double audioDistance, double volume,
                        int micWakeWindowMs, List<String> wakeKeywords, Stt stt, Tts tts) {}

    public record Stt(boolean enabled, String baseUrl, String apiKey, String apiKeyEnv, String model,
                      String language, String prompt, int timeoutMs, boolean allowInsecureHttp,
                      Map<String, String> corrections) {}

    public record Tts(boolean enabled, String provider, String baseUrl, String apiKey, String apiKeyEnv,
                      String model, String voice, double speed, String fishReferenceId, int maxCharsPerSegment,
                      int timeoutMs, boolean allowInsecureHttp) {}

    public static Config defaults() {
        String base = "https://api.siliconflow.cn/v1";
        String voiceModel = "FunAudioLLM/CosyVoice2-0.5B";
        return new Config(1,
                new Companion("Aria", "numen_shared:party", List.of(), "observe", 6, 45, 1200, 32.0, false, 300, true),
                new Llm(base, "", "NUMEN_SHARED_LLM_API_KEY", "deepseek-ai/DeepSeek-V3", 128000, null, "auto", false),
                new Dialogue(1400, 4000, 600, 400, List.of("闭嘴", "停一下", "别说了", "stop", "shut up"), true),
                new Voice(true, 48.0, 1.0, 20000, List.of(),
                        new Stt(false, base, "", "NUMEN_SHARED_STT_API_KEY", "FunAudioLLM/SenseVoiceSmall",
                                "zh", "", 15000, false, Map.of()),
                        new Tts(true, "openai", base, "", "NUMEN_SHARED_TTS_API_KEY", voiceModel,
                                voiceModel + ":alex", 1.0, "", 180, 15000, false)));
    }
}

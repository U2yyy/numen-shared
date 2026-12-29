package io.github.u2yyy.numenshared.core;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Set;

public final class ConfigLoader {
    private static final Gson JSON = new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .setPrettyPrinting().serializeNulls().disableHtmlEscaping().create();
    private static final JsonObject TEMPLATE = JSON.toJsonTree(Config.defaults()).getAsJsonObject();
    private static final String PERSONA = """
            你是大家一起冒险的 Minecraft 队友。说话自然、简短，记住是谁在提问，尽量用对方的语言回答。
            注意队友的安全和分工。拆建筑、消耗珍贵物品、涉及其他人财物前先征得同意。
            没看见的事不要编造，行动后再说结果。大家在闲聊且不需要你时，只回复 PASS。
            """;

    public record Loaded(Config config, String persona) {}

    private ConfigLoader() {}

    public static Loaded initialize(Path dir) throws IOException {
        Path presets = Files.createDirectories(dir.resolve("presets"));
        create(dir.resolve("config.json"), JSON.toJson(TEMPLATE));
        create(dir.resolve("persona.md"), PERSONA);
        template(presets.resolve("siliconflow-all-in-one.json"), JSON.toJson(TEMPLATE));
        JsonObject fish = preset("https://api.deepseek.com/v1", "deepseek-chat", "https://api.siliconflow.cn/v1",
                "FunAudioLLM/SenseVoiceSmall", "https://api.fish.audio", "s1", "");
        var tts = fish.getAsJsonObject("voice").getAsJsonObject("tts");
        tts.addProperty("provider", "fish_audio");
        tts.addProperty("fish_reference_id", "YOUR_REFERENCE_ID");
        template(presets.resolve("deepseek-siliconflow-fish.json"), JSON.toJson(fish));
        String openai = "https://api.openai.com/v1";
        template(presets.resolve("openai-official.json"), JSON.toJson(preset(openai, "gpt-4o-mini", openai,
                "whisper-1", openai, "tts-1", "alloy")));
        JsonObject local = preset("http://localhost:11434/v1", "qwen2.5:7b", "http://localhost:8000/v1",
                "whisper-1", "http://localhost:8001/v1", "tts-1", "alloy");
        template(presets.resolve("local-gateway-ollama.json"), JSON.toJson(local));
        return load(dir, System.getenv());
    }

    private static void create(Path file, String contents) throws IOException {
        if (Files.notExists(file)) Files.writeString(file, contents + "\n", StandardOpenOption.CREATE_NEW);
    }

    private static void template(Path file, String contents) throws IOException {
        if (Files.exists(file)) return;
        Files.writeString(file, contents + "\n", StandardOpenOption.CREATE_NEW);
        if (!file.toFile().setReadOnly()) throw new IOException("Cannot mark preset read-only: " + file);
    }

    private static JsonObject preset(String base, String model, String sttBase, String sttModel,
                                     String ttsBase, String ttsModel, String voice) {
        JsonObject result = TEMPLATE.deepCopy();
        JsonObject llm = result.getAsJsonObject("llm");
        llm.addProperty("base_url", base);
        llm.addProperty("model", model);
        JsonObject audio = result.getAsJsonObject("voice");
        audio.getAsJsonObject("stt").addProperty("base_url", sttBase);
        audio.getAsJsonObject("stt").addProperty("model", sttModel);
        JsonObject tts = audio.getAsJsonObject("tts");
        tts.addProperty("base_url", ttsBase);
        tts.addProperty("model", ttsModel);
        tts.addProperty("voice", voice);
        return result;
    }

    public static Loaded load(Path dir, Map<String, String> env) throws IOException {
        JsonElement data;
        try (JsonReader reader = new JsonReader(Files.newBufferedReader(dir.resolve("config.json")))) {
            data = JSON.getAdapter(JsonElement.class).read(reader);
            require(reader.peek() == JsonToken.END_DOCUMENT, "config.json trailing data");
        }
        checkShape(data, TEMPLATE, "config");
        JsonObject root = data.getAsJsonObject();
        var llm = root.getAsJsonObject("llm");
        var audio = root.getAsJsonObject("voice");
        var stt = audio.getAsJsonObject("stt");
        var tts = audio.getAsJsonObject("tts");
        resolveKey(llm, env);
        resolveKey(stt, env);
        resolveKey(tts, env);
        Config config = parse(root);
        validate(config);
        URI origin = URI.create(config.llm().baseUrl());
        for (var service : new JsonObject[]{stt, tts}) {
            URI endpoint = URI.create(service.get("base_url").getAsString());
            if (service.get("api_key").getAsString().isEmpty() && origin.getScheme().equalsIgnoreCase(endpoint.getScheme())
                    && origin.getAuthority().equalsIgnoreCase(endpoint.getAuthority())) {
                service.addProperty("api_key", config.llm().apiKey());
            }
        }
        String persona = Files.readString(dir.resolve("persona.md")).strip();
        require(!persona.isEmpty(), "persona.md is empty");
        return new Loaded(parse(root), persona);
    }

    private static Config parse(JsonObject root) {
        try {
            return JSON.fromJson(root, Config.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("Invalid config.json value or integer range", e);
        }
    }

    // Gson coerces e.g. "false" to boolean and missing integers to zero. Check the wire types first.
    private static void checkShape(JsonElement data, JsonElement expected, String path) {
        if (expected.isJsonObject()) {
            require(data.isJsonObject(), path);
            JsonObject obj = data.getAsJsonObject();
            if (path.equals("config.voice.stt.corrections")) {
                obj.entrySet().forEach(e -> require(!e.getKey().isBlank() && string(e.getValue()), path));
                return;
            }
            var schema = expected.getAsJsonObject();
            for (String key : schema.keySet()) {
                require(obj.has(key), path + "." + key + " missing");
                checkShape(obj.get(key), schema.get(key), path + "." + key);
            }
            require(obj.size() == schema.size(), path + " has unknown fields");
        } else if (expected.isJsonArray()) {
            require(data.isJsonArray(), path);
            for (var item : data.getAsJsonArray()) require(string(item) && !item.getAsString().isBlank(), path);
        } else if (expected.isJsonNull()) {
            require(data.isJsonNull() || integer(data), path);
        } else if (string(expected)) {
            require(string(data), path);
        } else if (expected.getAsJsonPrimitive().isBoolean()) {
            require(data.isJsonPrimitive() && data.getAsJsonPrimitive().isBoolean(), path);
        } else if (integer(expected)) {
            require(integer(data), path);
        } else {
            require(data.isJsonPrimitive() && data.getAsJsonPrimitive().isNumber() && Double.isFinite(data.getAsDouble()), path);
        }
    }

    private static boolean integer(JsonElement value) {
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() && value.getAsString().matches("-?[0-9]+")
                && value.getAsBigInteger().bitLength() <= 31;
    }

    private static boolean string(JsonElement value) {
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
    }

    private static void resolveKey(JsonObject obj, Map<String, String> env) {
        String variable = obj.get("api_key_env").getAsString();
        String override = env.get(variable);
        String key = override == null || override.isBlank() ? obj.get("api_key").getAsString() : override;
        require(key.strip().matches("[ -~]*"), "API key contains invalid characters");
        obj.addProperty("api_key", key.strip());
    }

    private static void validate(Config config) {
        require(config.schemaVersion() == 1, "schema_version");
        var c = config.companion();
        require(c.name().matches("[A-Za-z0-9_]{3,16}"), "companion.name");
        require(!c.ownerNamespace().isBlank(), "owner_namespace");
        require(Set.of("observe", "bypass", "factory").contains(c.permissionPreset()), "permission_preset");
        require(c.initiative() >= 1 && c.initiative() <= 10, "initiative");
        require(c.idleNudgeSeconds() >= 0 && c.dormantAfterTicks() >= 0, "idle_nudge_seconds / dormant_after_ticks");
        require(c.teammateAlertRadius() >= 0 && c.maxChatReplyChars() > 0, "teammate_alert_radius / max_chat_reply_chars");
        var l = config.llm();
        validateUrl(l.baseUrl(), l.allowInsecureHttp(), "llm");
        require(!l.model().isBlank() && l.contextWindow() > 0, "llm.model / context_window");
        require(l.maxTokens() == null || l.maxTokens() > 0 && l.maxTokens() <= l.contextWindow(), "llm.max_tokens");
        require(Set.of("auto","none","minimal","low","medium","high","xhigh","max").contains(l.reasoningEffort()),
                "llm.reasoning_effort");
        var d = config.dialogue();
        require(d.coalesceWindowMs() >= 0 && d.chatCoalesceWindowMs() >= 0 && d.coalesceMaxWaitMs() > 0
                && d.postTurnDebounceMs() >= 0, "dialogue timing");
        var v = config.voice();
        require(v.audioDistance() > 0 && v.audioDistance() <= Float.MAX_VALUE && v.volume() >= 0, "audio_distance / volume");
        require(v.micWakeWindowMs() >= 0, "mic_wake_window_ms");
        var s = v.stt();
        validateUrl(s.baseUrl(), s.allowInsecureHttp(), "stt");
        require(s.timeoutMs() > 0 && !s.model().isBlank(), "stt.timeout_ms / model");
        var t = v.tts();
        validateUrl(t.baseUrl(), t.allowInsecureHttp(), "tts");
        require(t.speed() > 0 && t.timeoutMs() > 0 && t.maxCharsPerSegment() > 0, "tts.speed / timeout_ms / max_chars_per_segment");
        require(Set.of("openai","fish_audio").contains(t.provider()), "tts.provider");
        if (t.provider().equals("openai")) {
            require(!t.model().isBlank() && !t.voice().isBlank(), "tts.model / voice");
        } else {
            require(t.model().matches("[ -~]*"), "tts.model");
            FishAudioTtsClient.referenceId(t.fishReferenceId());
        }
    }

    public static boolean isLoopback(String baseUrl) {
        String host = URI.create(baseUrl).getHost();
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
    }

    static void validateUrl(String base, boolean insecure, String service) {
        URI uri;
        try {
            uri = URI.create(base);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid " + service + ".base_url", e);
        }
        require(uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                && uri.getFragment() == null && uri.getPort() != 0 && uri.getPort() <= 65535, service + ".base_url");
        require("https".equalsIgnoreCase(uri.getScheme()) || ("http".equalsIgnoreCase(uri.getScheme())
                && (insecure || isLoopback(base))), service + ".base_url requires HTTPS");
    }

    private static void require(boolean valid, String field) {
        if (!valid) throw new IllegalArgumentException("Invalid " + field);
    }
}

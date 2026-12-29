package io.github.u2yyy.numenshared.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigLoaderTest {
    @TempDir Path dir;
    private JsonObject json;

    @BeforeEach void setup() throws IOException {
        ConfigLoader.initialize(dir);
        json = JsonParser.parseString(Files.readString(dir.resolve("config.json"))).getAsJsonObject();
    }

    private Config read(Map<String, String> env) throws IOException {
        Files.writeString(dir.resolve("config.json"), json.toString());
        return ConfigLoader.load(dir, env).config();
    }

    @Test void firstStartAndTemplates() throws IOException {
        assertEquals(Config.defaults(), read(Map.of()));
        assertTrue(json.getAsJsonObject("llm").get("max_tokens").isJsonNull());
        assertTrue(read(Map.of()).voice().wakeKeywords().isEmpty());
        for (String preset : List.of("siliconflow-all-in-one", "openai-official", "local-gateway-ollama",
                "deepseek-siliconflow-fish")) {
            Files.writeString(dir.resolve("config.json"), Files.readString(dir.resolve("presets/" + preset + ".json")));
            var config = ConfigLoader.load(dir, Map.of()).config();
            assertEquals(1, config.schemaVersion());
            assertEquals("observe", config.companion().permissionPreset());
            assertFalse(config.voice().stt().enabled());
            assertEquals(48.0, config.voice().audioDistance());
        }
        Files.writeString(dir.resolve("persona.md"), "my persona");
        assertEquals("my persona", ConfigLoader.initialize(dir).persona());
    }

    @Test void safeDefaultsAndExplicitOverride() throws IOException {
        var defaults = read(Map.of());
        assertEquals("observe", defaults.companion().permissionPreset());
        assertFalse(defaults.voice().stt().enabled());
        assertEquals(48.0, defaults.voice().audioDistance());
        var companion = json.getAsJsonObject("companion");
        companion.addProperty("permission_preset", "bypass");
        json.getAsJsonObject("voice").getAsJsonObject("stt").addProperty("enabled", true);
        var explicit = read(Map.of());
        assertTrue(explicit.companion().allowedPlayers().isEmpty());
        assertEquals("bypass", explicit.companion().permissionPreset());
        assertTrue(explicit.voice().stt().enabled());
        companion.addProperty("permission_preset", "admin");
        assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
    }

    @Test void onlyLoopbackMayRunWithoutAnLlmKey() throws IOException {
        assertTrue(read(Map.of()).llm().missingApiKey());
        assertFalse(read(Map.of("NUMEN_SHARED_LLM_API_KEY", "sample")).llm().missingApiKey());
        var llm = json.getAsJsonObject("llm");
        llm.addProperty("base_url", "https://localhost.example.org/v1");
        assertTrue(read(Map.of()).llm().missingApiKey());
        llm.addProperty("base_url", "http://[::1]:8000/v1");
        assertFalse(read(Map.of()).llm().missingApiKey());
    }

    @Test void rejectBadShapeOrValues() throws IOException {
        var llm = json.getAsJsonObject("llm");
        for (int value : List.of(0, -1, 128001)) {
            llm.addProperty("max_tokens", value);
            assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
        }
        llm.addProperty("max_tokens", 128000);
        assertEquals(128000, read(Map.of()).llm().maxTokens());
        llm.addProperty("max_tokens", "100");
        assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
        llm.remove("max_tokens");
        assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
    }

    @Test void rejectBadCompanionAndVoice() {
        var companion = json.getAsJsonObject("companion");
        companion.addProperty("initiative", 11);
        assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
        companion.addProperty("initiative", 1);
        json.getAsJsonObject("voice").addProperty("audio_distance", -0.1);
        assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
    }

    @Test void invalidReloadLeavesPreviousSnapshotUntouched() throws IOException {
        var running = ConfigLoader.load(dir, Map.of());
        json.getAsJsonObject("companion").addProperty("name", "Echo");
        Files.writeString(dir.resolve("persona.md"), "  ");
        assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
        assertEquals("Aria", running.config().companion().name());
        assertFalse(running.persona().isBlank());
        Files.writeString(dir.resolve("persona.md"), "New persona");
        assertEquals("Echo", read(Map.of()).companion().name());
    }

    @Test void validateServiceUrlsIndependently() throws IOException {
        var audio = json.getAsJsonObject("voice");
        for (String name : List.of("stt", "tts")) {
            var service = audio.getAsJsonObject(name);
            service.addProperty("base_url", "http://speech.example.org/v1");
            assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
            service.addProperty("allow_insecure_http", true);
            assertNotNull(read(Map.of()));
        }
    }

    @Test void keyPrecedenceAndOriginIsolation() throws IOException {
        json.getAsJsonObject("llm").addProperty("api_key", "file");
        assertEquals("file", read(Map.of()).llm().apiKey());
        Map<String,String> env = Map.of("NUMEN_SHARED_LLM_API_KEY","env","NUMEN_SHARED_STT_API_KEY","speech");
        var conf = read(env);
        assertNull(conf.llm().maxTokens());
        assertEquals("env", conf.llm().apiKey());
        assertEquals("speech", conf.voice().stt().apiKey());
        assertEquals("env", conf.voice().tts().apiKey());
        json.getAsJsonObject("voice").getAsJsonObject("tts").addProperty("base_url","https://example.org/v1");
        assertEquals("", read(env).voice().tts().apiKey());
        assertFalse(Files.readString(dir.resolve("config.json")).contains("\"speech\""));
    }

    @Test void loopbackMatchesOnlyExactHosts() {
        for (String host : List.of("localhost", "LOCALHOST", "127.0.0.1", "[::1]")) {
            assertTrue(ConfigLoader.isLoopback("http://" + host + ":8000/v1"));
            assertTrue(ConfigLoader.isLoopback("https://" + host + "/v1/audio/speech"));
        }
        for (String host : List.of("localhost.example.org", "127.0.0.1.example.org", "127.0.0.2",
                "192.168.1.10", "[::2]", "localhost@example.org")) {
            assertFalse(ConfigLoader.isLoopback("http://" + host + "/localhost"));
        }
    }

    @Test void localPresetNeedsNoPlaceholderCredentials() throws IOException {
        Files.writeString(dir.resolve("config.json"), Files.readString(dir.resolve("presets/local-gateway-ollama.json")));
        var config = ConfigLoader.load(dir, Map.of()).config();
        assertTrue(config.llm().apiKey().isEmpty());
        assertTrue(config.voice().stt().apiKey().isEmpty());
        assertTrue(config.voice().tts().apiKey().isEmpty());
    }

    @Test void loopbackAndRemoteHttp() throws IOException {
        var llm = json.getAsJsonObject("llm");
        for (String host : List.of("localhost","127.0.0.1","[::1]")) {
            llm.addProperty("base_url", "http://" + host + ":8000/v1");
            assertNotNull(read(Map.of()));
        }
        for (String url : List.of("https://user:password@example.org","https://example.org?x=3","file:///etc",
                "http://127.0.0.1.example.org","http://example.org/v1")) {
            llm.addProperty("base_url", url);
            assertThrows(IllegalArgumentException.class, () -> read(Map.of()));
        }
        llm.addProperty("allow_insecure_http", true);
        assertNotNull(read(Map.of()));
    }
}

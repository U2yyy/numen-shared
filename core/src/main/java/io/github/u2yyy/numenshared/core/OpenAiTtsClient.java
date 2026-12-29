package io.github.u2yyy.numenshared.core;

import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;

public record OpenAiTtsClient(Config.Tts config, double volume) {
    public CompletableFuture<byte[]> synthesize(String text) {
        var request = VoiceHttp.request(config.baseUrl(), "/audio/speech", config.apiKey(), config.timeoutMs(),
                config.allowInsecureHttp());
        JsonObject data = new JsonObject();
        data.addProperty("model", config.model());
        data.addProperty("voice", config.voice());
        data.addProperty("input", text);
        data.addProperty("response_format", "wav");
        data.addProperty("speed", config.speed());
        return VoiceHttp.speech(request, data, volume);
    }
}

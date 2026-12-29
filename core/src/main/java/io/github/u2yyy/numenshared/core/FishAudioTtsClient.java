package io.github.u2yyy.numenshared.core;

import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

public record FishAudioTtsClient(Config.Tts config, double volume) {
    private static final Pattern REFERENCE = Pattern.compile("(?:(?:https?://)?(?:www\\.)?fish\\.audio/m/)?([a-zA-Z0-9_-]+)/?(?:[?#].*)?");

    public static String referenceId(String value) {
        var match = REFERENCE.matcher(value.strip());
        if (!match.matches()) throw new IllegalArgumentException("Invalid tts.fish_reference_id");
        return match.group(1);
    }

    public CompletableFuture<byte[]> synthesize(String text) {
        var request = VoiceHttp.request(config.baseUrl(), "/tts", config.apiKey(), config.timeoutMs(), config.allowInsecureHttp());
        if (!config.model().isBlank()) request.header("model", config.model());
        JsonObject data = new JsonObject();
        data.addProperty("text", text);
        data.addProperty("reference_id", referenceId(config.fishReferenceId()));
        data.addProperty("format", "wav");
        return VoiceHttp.speech(request, data, volume);
    }
}

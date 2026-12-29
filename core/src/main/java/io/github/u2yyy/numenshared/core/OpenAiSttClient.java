package io.github.u2yyy.numenshared.core;

import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public record OpenAiSttClient(Config.Stt config) {
    /** Headerless 16 kHz mono PCM, signed 16-bit little-endian. */
    public CompletableFuture<String> transcribe(byte[] pcm16k) {
        String boundary = "shared-" + UUID.randomUUID();
        var bytes = new ByteArrayOutputStream();
        field(bytes, boundary, "model", config.model());
        if (!config.language().isBlank()) field(bytes, boundary, "language", config.language());
        if (!config.prompt().isBlank()) field(bytes, boundary, "prompt", config.prompt());
        bytes.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\""
                + "\r\nContent-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        bytes.writeBytes(PcmAudioOps.wav16k(pcm16k));
        bytes.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        var request = VoiceHttp.request(config.baseUrl(), "/audio/transcriptions", config.apiKey(), config.timeoutMs(),
                config.allowInsecureHttp()).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build();
        return VoiceHttp.send(request, VoiceHttp.STT_LIMIT, body -> {
            var result = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject().get("text");
            if (result == null || !result.isJsonPrimitive() || !result.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("STT response requires string field text");
            }
            String text = result.getAsString();
            for (var correction : config.corrections().entrySet()) {
                text = text.replace(correction.getKey(), correction.getValue());
            }
            return text.strip();
        });
    }

    private static void field(ByteArrayOutputStream bytes, String boundary, String name, String value) {
        bytes.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n").getBytes(StandardCharsets.UTF_8));
    }
}

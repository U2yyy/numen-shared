package io.github.u2yyy.numenshared.core;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class VoiceHttpClientsTest {
    private record Request(String path, String contentType, String authorization, String model, byte[] body) {}

    private static final class Mock implements AutoCloseable {
        final HttpServer server;
        final AtomicReference<Request> request = new AtomicReference<>();
        final String base;

        Mock(int status, byte[] response) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    var h = exchange.getRequestHeaders();
                    request.set(new Request(exchange.getRequestMethod() + " " + exchange.getRequestURI(),
                            h.getFirst("Content-Type"), h.getFirst("Authorization"), h.getFirst("model"),
                            exchange.getRequestBody().readAllBytes()));
                    exchange.sendResponseHeaders(status, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            base = "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override public void close() { server.stop(0); }
    }

    private static Config.Tts tts(String base, String provider, String ref) {
        return new Config.Tts(true, provider, base, "example", "", "s1", "alloy", 1.1, ref, 180, 3000, false);
    }

    @Test void multipartUpload() throws IOException {
        try (var mock = new Mock(200, "{\"text\":\"方快\"}".getBytes(StandardCharsets.UTF_8))) {
            for (String suffix : new String[]{"", "/v1/", "/v1/audio/transcriptions"}) {
                var stt = new Config.Stt(true, mock.base + suffix, "example", "", "sense", "zh", "Minecraft", 3000,
                        false, Map.of("方快", "方块"));
                assertEquals("方块", new OpenAiSttClient(stt).transcribe(new byte[640]).join());
                var req = mock.request.get();
                assertEquals("POST /v1/audio/transcriptions", req.path());
                assertEquals("Bearer example", req.authorization());
                assertTrue(req.contentType().startsWith("multipart/form-data; boundary="));
                String multipart = new String(req.body(), StandardCharsets.ISO_8859_1);
                for (String part : new String[]{"filename=\"audio.wav\"", "RIFF", "WAVE", "sense", "zh", "Minecraft"}) {
                    assertTrue(multipart.contains(part));
                }
            }
        }
    }

    @Test void nativeRecordingIsNotDownsampledAgain() throws IOException {
        try (var mock = new Mock(200, "{\"text\":\"ok\"}".getBytes(StandardCharsets.UTF_8))) {
            var stt = new Config.Stt(true, mock.base, "", "", "sense", "", "", 3000, false, Map.of());
            byte[] pcm = {1, 2, -1, -2, 3, 4};
            assertEquals("ok", new OpenAiSttClient(stt).transcribe(pcm).join());
            byte[] multipart = mock.request.get().body();
            int start = new String(multipart, StandardCharsets.ISO_8859_1).indexOf("RIFF");
            assertTrue(start >= 0);
            assertArrayEquals(PcmAudioOps.wav16k(pcm), Arrays.copyOfRange(multipart, start, start + 44 + pcm.length));
        }
    }

    @Test void advertisedOversizeFailsBeforeJsonOrAudioDecoding() throws IOException {
        try (var mock = new Mock(200, new byte[VoiceHttp.STT_LIMIT + 1])) {
            var stt = new Config.Stt(true, mock.base, "", "", "sense", "", "", 3000, false, Map.of());
            var failure = assertThrows(CompletionException.class, () -> new OpenAiSttClient(stt).transcribe(new byte[2]).join());
            assertTrue(failure.getCause().getMessage().contains(VoiceHttp.STT_LIMIT + " bytes"));
        }
        try (var mock = new Mock(200, new byte[VoiceHttp.TTS_LIMIT + 1])) {
            var open = new OpenAiTtsClient(tts(mock.base, "openai", ""), 1);
            var fish = new FishAudioTtsClient(tts(mock.base, "fish_audio", "test"), 1);
            var first = assertThrows(CompletionException.class, () -> open.synthesize("test").join());
            var second = assertThrows(CompletionException.class, () -> fish.synthesize("test").join());
            for (var failure : new CompletionException[]{first, second}) {
                assertTrue(failure.getCause().getMessage().contains(VoiceHttp.TTS_LIMIT + " bytes"));
            }
        }
    }

    @Test void speechWav() throws IOException {
        try (var mock = new Mock(200, PcmAudioOps.wav16k(new byte[]{-12,1}))) {
            var client = new OpenAiTtsClient(tts(mock.base + "/v1/audio/speech", "openai", ""), 2);
            assertArrayEquals(new byte[]{-24,3,-24,3}, client.synthesize("走吧").join());
            var req = mock.request.get();
            assertEquals("POST /v1/audio/speech", req.path());
            assertEquals("application/json", req.contentType());
            var data = JsonParser.parseString(new String(req.body(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("wav", data.get("response_format").getAsString());
            assertEquals("走吧", data.get("input").getAsString());
            assertEquals("alloy", data.get("voice").getAsString());
            assertEquals("s1", data.get("model").getAsString());
            assertEquals(1.1, data.get("speed").getAsDouble());
        }
    }

    @Test void fishUrlAndHeader() throws IOException {
        try (var mock = new Mock(200, PcmAudioOps.wav16k(new byte[640]))) {
            var client = new FishAudioTtsClient(tts(mock.base + "/v1", "fish_audio", "https://fish.audio/m/abc-123/"), 1);
            assertEquals(960, client.synthesize("hello").join().length);
            var req = mock.request.get();
            assertEquals("POST /v1/tts", req.path());
            assertEquals("s1", req.model());
            assertEquals("Bearer example", req.authorization());
            var data = JsonParser.parseString(new String(req.body(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("abc-123", data.get("reference_id").getAsString());
            assertEquals("hello", data.get("text").getAsString());
            assertEquals("wav", data.get("format").getAsString());
        }
    }

    @Test void rejectsNon2xx() throws IOException {
        try (var mock = new Mock(401, "private failure".getBytes(StandardCharsets.UTF_8))) {
            var client = new OpenAiTtsClient(tts(mock.base, "openai", ""), 1);
            var failure = assertThrows(CompletionException.class, () -> client.synthesize("hello").join());
            assertTrue(failure.getCause().getMessage().contains("401"));
            assertFalse(failure.getCause().getMessage().contains("private failure"));
        }
    }

    @Test void normalizeReference() {
        assertEquals("my_id", FishAudioTtsClient.referenceId("my_id"));
        assertEquals("my_id", FishAudioTtsClient.referenceId("fish.audio/m/my_id?x=1"));
        assertThrows(IllegalArgumentException.class, () -> FishAudioTtsClient.referenceId("https://example.org/m/my_id"));
    }
}

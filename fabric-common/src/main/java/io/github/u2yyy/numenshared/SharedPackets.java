package io.github.u2yyy.numenshared;

import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Function;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;

/** Identical wire format on both versions. No buffer escapes the receiving callback. */
public final class SharedPackets {
    private SharedPackets() {}

    public enum Channel {
        HELLO_S2C("hello_s2c", true, b -> new HelloS2C(b.readInt(), b.readInt(), b.readBoolean(), b.readBoolean())),
        HELLO_C2S("hello_c2s", false, b -> new HelloC2S(b.readInt(), b.readBoolean(), b.readBoolean())),
        START("voice_start", false, b -> new VoiceStartC2S(b.readInt(), b.readInt())),
        CHUNK("voice_chunk", false, b -> new VoiceChunkC2S(b.readInt(), b.readInt(), b.readInt(), audio(b))),
        END("voice_end", false, b -> new VoiceEndC2S(b.readInt(), b.readInt(), b.readBoolean())),
        TRANSCRIPT("transcript", true, b -> new TranscriptS2C(b.readInt(), text(b), text(b), b.readByte(), text(b))),
        AUDIO_START("audio_start", true, b -> new AudioStartS2C(b.readUUID(), b.readInt(), b.readInt(),
                b.readInt(), b.readInt(), b.readFloat())),
        AUDIO_CHUNK("audio_chunk", true, b -> new AudioChunkS2C(b.readUUID(), b.readInt(), b.readInt(),
                b.readInt(), audio(b))),
        AUDIO_END("audio_end", true, b -> new AudioEndS2C(b.readUUID(), b.readInt(), b.readInt())),
        AUDIO_STOP("audio_stop", true, b -> new AudioStopS2C(b.readUUID(), b.readInt())),
        REPLY("companion_reply", true, b -> new CompanionReplyS2C(b.readUUID(), text(b), text(b)));

        public final ResourceLocation id;
        public final boolean clientbound;
        private final Function<FriendlyByteBuf, Packet> reader;

        Channel(String path, boolean clientbound, Function<FriendlyByteBuf, Packet> reader) {
            id = ResourceLocation.tryParse(NumenShared.ID + ":" + path);
            this.clientbound = clientbound;
            this.reader = reader;
        }

        public Packet decode(FriendlyByteBuf b) {
            // Version is the only shared field with an incompatible peer. Do not parse
            // an unknown body or reject that connection for having a different layout.
            boolean hello = this == HELLO_C2S || this == HELLO_S2C;
            if (hello && b.readableBytes() < Integer.BYTES) throw new DecoderException("Missing protocol version");
            if (hello && b.getInt(b.readerIndex()) != PROTOCOL_VERSION) {
                int version = b.readInt();
                b.skipBytes(b.readableBytes());
                return this == HELLO_C2S ? new HelloC2S(version, false, false)
                        : new HelloS2C(version, 0, false, false);
            }
            Packet packet;
            try {
                packet = reader.apply(b);
            } catch (IndexOutOfBoundsException truncated) {
                throw new DecoderException("Truncated packet on " + id, truncated);
            }
            if (b.isReadable()) throw new DecoderException("Trailing data on " + id);
            return packet;
        }
    }

    private static int length(FriendlyByteBuf b, int limit) {
        int n = b.readVarInt();
        if (n < 0 || n > limit || n > b.readableBytes()) throw new DecoderException("Invalid field length: " + n);
        return n;
    }

    private static byte[] audio(FriendlyByteBuf b) {
        byte[] data = new byte[length(b, MAX_AUDIO_CHUNK_BYTES)];
        b.readBytes(data);
        return data;
    }

    private static String text(FriendlyByteBuf b) {
        int n = length(b, MAX_TEXT_UTF8_BYTES);
        String value = b.toString(b.readerIndex(), n, StandardCharsets.UTF_8);
        b.skipBytes(n);
        return value;
    }

    private static void writeText(FriendlyByteBuf b, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT_UTF8_BYTES) throw new EncoderException("Shared text exceeds UTF-8 limit");
        b.writeByteArray(bytes);
    }

    public interface Packet {
        Channel channel();
        void write(FriendlyByteBuf b);
    }

    public record HelloS2C(int protocolVersion, int sessionId, boolean voiceInputAllowed,
                           boolean voicePlaybackEnabled) implements Packet {
        public Channel channel() { return Channel.HELLO_S2C; }
        public void write(FriendlyByteBuf b) {
            b.writeInt(protocolVersion).writeInt(sessionId).writeBoolean(voiceInputAllowed).writeBoolean(voicePlaybackEnabled);
        }
    }

    public record HelloC2S(int protocolVersion, boolean canRecord, boolean canPlay) implements Packet {
        public Channel channel() { return Channel.HELLO_C2S; }
        public void write(FriendlyByteBuf b) { b.writeInt(protocolVersion).writeBoolean(canRecord).writeBoolean(canPlay); }
    }

    public interface Audio extends Packet {
        UUID companionId();
        int generation();
    }

    public record AudioStartS2C(UUID companionId, int generation, int clipSeq, int sampleRate,
                                int totalSamples, float volume) implements Audio {
        public AudioStartS2C {
            if (sampleRate != SAMPLE_RATE || totalSamples <= 0 || totalSamples > MAX_CLIP_SAMPLES
                    || !Float.isFinite(volume) || volume < 0 || volume > 1) {
                throw new DecoderException("Invalid shared audio format");
            }
        }
        public Channel channel() { return Channel.AUDIO_START; }
        public void write(FriendlyByteBuf b) {
            b.writeUUID(companionId);
            b.writeInt(generation).writeInt(clipSeq).writeInt(sampleRate).writeInt(totalSamples).writeFloat(volume);
        }
    }

    public record AudioChunkS2C(UUID companionId, int generation, int clipSeq, int chunkSeq,
                                byte[] adpcm) implements Audio {
        public Channel channel() { return Channel.AUDIO_CHUNK; }
        public void write(FriendlyByteBuf b) {
            if (adpcm.length > MAX_AUDIO_CHUNK_BYTES) throw new EncoderException("Shared audio chunk too large");
            b.writeUUID(companionId);
            b.writeInt(generation).writeInt(clipSeq).writeInt(chunkSeq);
            b.writeByteArray(adpcm);
        }
    }

    public record AudioEndS2C(UUID companionId, int generation, int clipSeq) implements Audio {
        public Channel channel() { return Channel.AUDIO_END; }
        public void write(FriendlyByteBuf b) {
            b.writeUUID(companionId);
            b.writeInt(generation).writeInt(clipSeq);
        }
    }

    public record AudioStopS2C(UUID companionId, int generation) implements Audio {
        public Channel channel() { return Channel.AUDIO_STOP; }
        public void write(FriendlyByteBuf b) {
            b.writeUUID(companionId);
            b.writeInt(generation);
        }
    }

    public interface Voice extends Packet {
        int sessionId();
        int utteranceId();
    }

    public record VoiceStartC2S(int sessionId, int utteranceId) implements Voice {
        public Channel channel() { return Channel.START; }
        public void write(FriendlyByteBuf b) { b.writeInt(sessionId).writeInt(utteranceId); }
    }

    public record VoiceChunkC2S(int sessionId, int utteranceId, int seq, byte[] pcm16k) implements Voice {
        public Channel channel() { return Channel.CHUNK; }
        public void write(FriendlyByteBuf b) {
            if (pcm16k.length > MAX_AUDIO_CHUNK_BYTES) throw new EncoderException("Shared audio chunk too large");
            b.writeInt(sessionId).writeInt(utteranceId).writeInt(seq);
            b.writeByteArray(pcm16k);
        }
    }

    public record VoiceEndC2S(int sessionId, int utteranceId, boolean cancelled) implements Voice {
        public Channel channel() { return Channel.END; }
        public void write(FriendlyByteBuf b) { b.writeInt(sessionId).writeInt(utteranceId).writeBoolean(cancelled); }
    }

    public record TranscriptS2C(int utteranceId, String companionName, String text, byte status,
                                String note) implements Packet {
        public TranscriptS2C {
            if (status != DELIVERED && status != NOT_DELIVERED && status != FAILED) {
                throw new DecoderException("Unknown transcript status: " + status);
            }
        }
        public Channel channel() { return Channel.TRANSCRIPT; }
        public void write(FriendlyByteBuf b) {
            b.writeInt(utteranceId);
            writeText(b, companionName);
            writeText(b, text);
            b.writeByte(status);
            writeText(b, note);
        }
    }

    public record CompanionReplyS2C(UUID companionId, String companionName, String text) implements Packet {
        public Channel channel() { return Channel.REPLY; }
        public void write(FriendlyByteBuf b) {
            b.writeUUID(companionId);
            writeText(b, companionName);
            writeText(b, text);
        }
    }
}

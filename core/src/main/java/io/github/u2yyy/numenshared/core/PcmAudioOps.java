package io.github.u2yyy.numenshared.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public final class PcmAudioOps {
    private PcmAudioOps() {}

    private static int sample(ByteBuffer in, int offset, int channels, int bits) {
        int sum = 0;
        for (int i = 0; i < channels; i++) {
            sum += bits == 16 ? in.getShort(offset + i * 2) : (Byte.toUnsignedInt(in.get(offset + i)) - 128) * 256;
        }
        return sum / channels;
    }

    /** Headerless 16 kHz mono PCM, signed 16-bit little-endian. */
    public static byte[] wav16k(byte[] pcm16k) {
        int bytes = pcm16k.length;
        if ((bytes & 1) != 0) throw new IllegalArgumentException("Incomplete 16-bit PCM sample");
        ByteBuffer out = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(bytes + 36);
        out.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        out.putShort((short) 1).putShort((short) 1).putInt(16000).putInt(32000).putShort((short) 2).putShort((short) 16);
        out.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
        out.put(pcm16k);
        return out.array();
    }

    private static String tag(ByteBuffer buffer) {
        byte[] bytes = new byte[4];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    /** Decode directly into bounded, signed 24 kHz mono PCM16LE. */
    public static byte[] decode24k(byte[] wav, double gain) {
        if (!Double.isFinite(gain) || gain < 0) throw new IllegalArgumentException("Invalid gain");
        ByteBuffer in = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        if (wav.length < 12 || !tag(in).equals("RIFF") || !tag(in.position(8)).equals("WAVE")) {
            throw new IllegalArgumentException("Expected RIFF/WAVE");
        }
        int channels = 0, rate = 0, bits = 0;
        while (in.remaining() >= 8) {
            String type = tag(in);
            long size = Integer.toUnsignedLong(in.getInt());
            if (type.equals("data")) {
                if (channels == 0) throw new IllegalArgumentException("WAV format missing");
                int stride = channels * (bits / 8);
                // Streaming WAV encoders (e.g. Fish Audio / ffmpeg) write placeholder chunk lengths larger than the payload.
                if (size == 0 || size > in.remaining()) size = in.remaining();
                if (size == 0 || size % stride != 0) {
                    throw new IllegalArgumentException("Invalid WAV data size: " + size + " (stride " + stride + ")");
                }
                int frames = (int) size / stride;
                long count = Math.round((double) frames * SharedProtocol.SAMPLE_RATE / rate);
                if (count == 0 || count > SharedProtocol.MAX_CLIP_SAMPLES) {
                    throw new IllegalArgumentException("Invalid WAV duration");
                }
                ByteBuffer out = ByteBuffer.allocate((int) count * 2).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < count; i++) {
                    double pos = (double) i * rate / SharedProtocol.SAMPLE_RATE;
                    int index = (int) pos;
                    int a = sample(in, in.position() + index * stride, channels, bits);
                    int b = sample(in, in.position() + Math.min(index + 1, frames - 1) * stride, channels, bits);
                    double value = (a + (b - a) * (pos - index)) * gain;
                    out.putShort((short) Math.round(Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value))));
                }
                return out.array();
            }
            long end = in.position() + size + (size & 1);
            if (end > wav.length) throw new IllegalArgumentException("Truncated WAV chunk");
            if (type.equals("fmt ")) {
                if (size < 16 || in.getShort() != 1) throw new IllegalArgumentException("Expected PCM WAV");
                channels = in.getShort();
                rate = in.getInt();
                in.position(in.position() + 6);
                bits = in.getShort();
                if ((channels != 1 && channels != 2) || (bits != 8 && bits != 16) || rate < 8000 || rate > 384000) {
                    throw new IllegalArgumentException("Unsupported WAV format");
                }
            }
            in.position((int) end);
        }
        throw new IllegalArgumentException("Missing WAV data");
    }
}

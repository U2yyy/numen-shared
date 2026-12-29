package io.github.u2yyy.numenshared.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/** Independent mono IMA blocks. The predictor is sample zero, followed by low nibble first.
 * The sample count distinguishes a final padding nibble from an actual sample. */
public final class ImaAdpcm {
    private static final int[] STEPS = {
            7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,
            34,37,41,45,50,55,60,66,73,80,88,97,107,118,130,143,
            157,173,190,209,230,253,279,307,337,371,408,449,494,544,598,658,
            724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,2272,2499,2749,3024,
            3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,
            15289,16818,18500,20350,22385,24623,27086,29794,32767
    };
    private static final int[] INDEX = {-1,-1,-1,-1,2,4,6,8};
    private int predictor, index;

    private ImaAdpcm(int predictor, int index) {
        this.predictor = predictor;
        this.index = index;
    }

    private short advance(int code) {
        int step = STEPS[index];
        int diff = step >> 3;
        if ((code & 4) != 0) diff += step;
        if ((code & 2) != 0) diff += step >> 1;
        if ((code & 1) != 0) diff += step >> 2;
        predictor += (code & 8) == 0 ? diff : -diff;
        predictor = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, predictor));
        index = Math.max(0, Math.min(88, index + INDEX[code & 7]));
        return (short) predictor;
    }

    private int encodeSample(short sample) {
        int step = STEPS[index];
        int delta = Math.abs(sample - predictor);
        int code = sample < predictor ? 8 : 0;
        for (int bit = 4; bit > 0; bit >>= 1, step >>= 1) {
            if (delta >= step) {
                code |= bit;
                delta -= step;
            }
        }
        advance(code);
        return code;
    }

    public static int blockBytes(int samples) {
        if (samples < 0 || samples > SharedProtocol.BLOCK_SAMPLES) throw new IllegalArgumentException("Invalid block size");
        return samples == 0 ? 0 : 4 + samples / 2;
    }

    public static byte[] encode(byte[] pcm, int offset, int samples) {
        int bytes = blockBytes(samples);
        Objects.checkFromIndexSize(offset, samples * 2, pcm.length);
        byte[] block = new byte[bytes];
        if (samples == 0) return block;
        var in = ByteBuffer.wrap(pcm, offset, samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        short first = in.getShort();
        int index = 0;
        if (samples > 1) {
            int delta = Math.abs(in.getShort(in.position()) - first);
            while (index < 88 && STEPS[index] < delta) index++;
        }
        var state = new ImaAdpcm(first, index);
        block[0] = (byte) first;
        block[1] = (byte) (first >> 8);
        block[2] = (byte) index;
        for (int i = 4; i < bytes; i++) {
            int low = state.encodeSample(in.getShort());
            int high = in.hasRemaining() ? state.encodeSample(in.getShort()) : 0;
            block[i] = (byte) (low | (high << 4));
        }
        return block;
    }

    public static void decode(byte[] block, int samples, byte[] pcm, int offset) {
        if (block.length != blockBytes(samples)) throw new IllegalArgumentException("Invalid IMA length");
        Objects.checkFromIndexSize(offset, samples * 2, pcm.length);
        if (samples == 0) return;
        int index = Byte.toUnsignedInt(block[2]);
        if (index > 88 || block[3] != 0) throw new IllegalArgumentException("Invalid IMA header");
        short first = (short) ((block[0] & 255) | block[1] << 8);
        var state = new ImaAdpcm(first, index);
        var out = ByteBuffer.wrap(pcm, offset, samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        out.putShort(first);
        for (int i = 4; i < block.length; i++) {
            out.putShort(state.advance(block[i] & 15));
            if (out.hasRemaining()) out.putShort(state.advance((block[i] & 255) >> 4));
        }
    }
}

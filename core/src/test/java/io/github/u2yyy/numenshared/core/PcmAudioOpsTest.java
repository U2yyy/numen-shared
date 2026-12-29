package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class PcmAudioOpsTest {
    @Test void nativePcm16kPreservesEveryLittleEndianSample() {
        byte[] pcm = {0x34, 0x12, -2, -1, 0, -128, -1, 127};
        byte[] wav = PcmAudioOps.wav16k(pcm);
        var header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(44 + pcm.length, wav.length);
        assertEquals(wav.length - 8, header.getInt(4));
        assertEquals(1, header.getShort(20));
        assertEquals(1, header.getShort(22));
        assertEquals(16000, header.getInt(24));
        assertEquals(32000, header.getInt(28));
        assertEquals(2, header.getShort(32));
        assertEquals(16, header.getShort(34));
        assertEquals(pcm.length, header.getInt(40));
        assertArrayEquals(pcm, Arrays.copyOfRange(wav, 44, wav.length));
        assertEquals(32044, PcmAudioOps.wav16k(new byte[32000]).length);
        assertThrows(IllegalArgumentException.class, () -> PcmAudioOps.wav16k(new byte[3]));
    }

    private static byte[] pcm(int... samples) {
        var buffer = ByteBuffer.allocate(2 * samples.length).order(ByteOrder.LITTLE_ENDIAN);
        for (int sample : samples) buffer.putShort((short) sample);
        return buffer.array();
    }

    @Test void roundTripAndStreamingLength() {
        byte[] wav = PcmAudioOps.wav16k(pcm(0, 300, 600, 900));
        byte[] expected = pcm(0, 200, 400, 600, 800, 900);
        for (int size : new int[]{8, -1, 0x7ffff000, 0}) {
            ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).putInt(4, size + 36).putInt(40, size);
            assertArrayEquals(expected, PcmAudioOps.decode24k(wav, 1));
        }
    }

    @Test void stereoAndUnsigned8bit() {
        byte[] wave = PcmAudioOps.wav16k(pcm(1000, -500));
        var header = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN);
        header.putShort(22, (short) 2).putInt(24, 24000).putShort(32, (short) 4);
        assertArrayEquals(pcm(250), PcmAudioOps.decode24k(wave, 1));
        header.putShort(34, (short) 8).putShort(32, (short) 2).putInt(44, 0xff008080);
        assertArrayEquals(pcm(0, -128), PcmAudioOps.decode24k(wave, 1));
    }

    @Test void downsampleAndSaturateGain() {
        byte[] wav = PcmAudioOps.wav16k(pcm(30000, 22, -30000, 0));
        ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 48000);
        assertArrayEquals(pcm(32767, -32768), PcmAudioOps.decode24k(wav, 2));
        assertThrows(IllegalArgumentException.class, () -> PcmAudioOps.decode24k(wav, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> PcmAudioOps.decode24k(new byte[50], 1));
        assertThrows(IllegalArgumentException.class, () -> PcmAudioOps.decode24k(PcmAudioOps.wav16k(new byte[0]), 1));
    }

    @Test void capAppliesAfterResamplingBeforeAllocatingOutput() {
        byte[] exact = PcmAudioOps.wav16k(new byte[16000 * 60 * 2]);
        assertEquals(1_440_000 * 2, PcmAudioOps.decode24k(exact, 1).length);
        byte[] tooLong = PcmAudioOps.wav16k(new byte[16000 * 60 * 2 + 2]);
        assertThrows(IllegalArgumentException.class, () -> PcmAudioOps.decode24k(tooLong, 1));
        ByteBuffer.wrap(exact).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 8000).putInt(40, -1);
        assertThrows(IllegalArgumentException.class, () -> PcmAudioOps.decode24k(exact, 1));
    }
}

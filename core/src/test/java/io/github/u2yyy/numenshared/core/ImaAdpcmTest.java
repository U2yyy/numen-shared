package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

class ImaAdpcmTest {
    private static byte[] signal(int count) {
        var pcm = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) pcm.putShort((short) (14000 * Math.sin((i + 4) * 0.12)));
        return pcm.array();
    }

    private static void similar(byte[] source, byte[] decoded) {
        var expected = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        var actual = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(source.length, decoded.length);
        while (expected.hasRemaining()) assertEquals(expected.getShort(), actual.getShort(), 600);
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3, 127, 2399, 2400})
    void completeRoundTrip(int count) {
        byte[] source = signal(count);
        byte[] block = ImaAdpcm.encode(source, 0, count);
        assertEquals(count == 0 ? 0 : 4 + count / 2, block.length);
        if (count > 0) {
            assertEquals(source[0], block[0]);
            assertEquals(source[1], block[1]);
            assertTrue(Byte.toUnsignedInt(block[2]) <= 88);
            assertEquals(0, block[3]);
        }
        byte[] output = new byte[count * 2];
        ImaAdpcm.decode(block, count, output, 0);
        similar(source, output);
    }

    @Test void standardLowNibbleFirstAndIndexUpdates() {
        byte[] out = new byte[6];
        ImaAdpcm.decode(new byte[]{0, 0, 0, 0, (byte) 0xf7}, 3, out, 0);
        assertArrayEquals(new byte[]{0, 0, 11, 0, -19, -1}, out);
    }

    @Test void saturatesPredictorAndIndexWithoutWrapping() {
        byte[] output = new byte[6];
        ImaAdpcm.decode(new byte[]{-1,127,88,0,0x77}, 3, output, 0);
        assertArrayEquals(new byte[]{-1,127,-1,127,-1,127}, output);
        ImaAdpcm.decode(new byte[]{0,-128,88,0,-1}, 3, output, 0);
        assertArrayEquals(new byte[]{0,-128,0,-128,0,-128}, output);
        byte[] pcm = {-1,127,0,-128,-1,127};
        ImaAdpcm.decode(ImaAdpcm.encode(pcm, 0, 3), 3, output, 0);
        assertTrue(output[3] < 0 && output[5] > 0);
    }

    @Test void independentBlocksCanDecodeInReverseOrder() {
        int count = 2 * BLOCK_SAMPLES + 37;
        byte[] source = signal(count);
        byte[] output = new byte[source.length];
        var clip = new AudioDownlink.Clip(UUID.randomUUID(), 1, 1, source);
        assertEquals(3, clip.blockCount());
        assertEquals(1204, clip.block(0).length);
        for (int i = 2; i >= 0; i--) {
            ImaAdpcm.decode(clip.block(i), i == 2 ? 37 : BLOCK_SAMPLES, output, i * BLOCK_SAMPLES * 2);
        }
        similar(source, output);
    }

    @Test void rejectsMalformedBlocks() {
        for (byte[] block : new byte[][]{{0,0,89,0}, {0,0,0,1}, {0,0}, {0,0,0,0,0}}) {
            assertThrows(IllegalArgumentException.class, () -> ImaAdpcm.decode(block, 1, new byte[2], 0));
        }
        assertThrows(IllegalArgumentException.class, () -> ImaAdpcm.blockBytes(BLOCK_SAMPLES + 1));
    }
}

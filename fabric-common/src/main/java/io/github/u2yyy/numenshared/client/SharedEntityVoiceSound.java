package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.client.agent.ClientNumenLookup;
import com.dwinovo.numen.api.client.voice.PcmAudio;
import com.dwinovo.numen.api.client.voice.VoicePcmSource;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class SharedEntityVoiceSound extends AbstractTickableSoundInstance implements VoicePcmSource {
    private static final SoundEvent VOICE = SoundEvent.createVariableRangeEvent(
            ResourceLocation.tryParse("numen_shared:companion_voice"));
    private final UUID companion;
    private final PcmAudio audio;

    SharedEntityVoiceSound(UUID companion, PcmAudio audio, float volume) {
        super(VOICE, SoundSource.VOICE, SoundInstance.createUnseededRandom());
        this.companion = companion;
        this.audio = audio;
        this.volume = volume;
        attenuation = Attenuation.LINEAR;
        tick();
    }

    @Override public void tick() {
        var body = ClientNumenLookup.resolve(companion);
        if (body == null || body.isRemoved() || !body.isAlive()) {
            stop();
            return;
        }
        x = body.getX();
        y = body.getEyeY();
        z = body.getZ();
    }

    @Override public CompletableFuture<AudioStream> openStream() {
        return CompletableFuture.completedFuture(new AudioStream() {
            private final AudioFormat format = new AudioFormat(audio.sampleRate(), 16, 1, true, false);
            private int position;

            @Override public AudioFormat getFormat() { return format; }

            @Override public ByteBuffer read(int size) {
                int length = Math.min(size, audio.data().length - position);
                var buffer = ByteBuffer.allocateDirect(length);
                buffer.put(audio.data(), position, length);
                position += length;
                return buffer.flip();
            }

            @Override public void close() { position = audio.data().length; }
        });
    }
}

package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.client.agent.ClientNumenLookup;
import com.dwinovo.numen.api.client.hud.TalkHint;
import com.dwinovo.numen.api.client.voice.PcmAudio;
import io.github.u2yyy.numenshared.SharedPackets.*;
import io.github.u2yyy.numenshared.core.ImaAdpcm;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.sounds.SoundManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;

/** Only the decoder sees the sealed block list. All queue and sound operations run on the client thread. */
final class SharedVoicePlayer {
    private static final Logger LOG = LoggerFactory.getLogger(SharedVoicePlayer.class);
    private static final int MAX_BUFFERED = 32;
    static final SharedVoicePlayer INSTANCE = new SharedVoicePlayer();
    private final ThreadPoolExecutor decoder = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_BUFFERED), task -> {
                Thread thread = new Thread(task, "Numen Shared ADPCM");
                thread.setDaemon(true);
                return thread;
            });
    private final Map<UUID, Track> tracks = new HashMap<>();
    private ClientLevel level;

    private record Sentence(CompletableFuture<PcmAudio> audio, float volume) {}

    private static final class Assembly {
        final AudioStartS2C start;
        final List<byte[]> blocks = new ArrayList<>();
        int received;

        Assembly(AudioStartS2C start) { this.start = start; }

        boolean append(AudioChunkS2C chunk) {
            int count = Math.min(BLOCK_SAMPLES, start.totalSamples() - received);
            if (count == 0 || chunk.chunkSeq() != blocks.size()
                    || chunk.adpcm().length != ImaAdpcm.blockBytes(count)) return false;
            blocks.add(chunk.adpcm());
            received += count;
            return true;
        }

        PcmAudio decode() {
            byte[] pcm = new byte[received * 2];
            int offset = 0;
            for (byte[] block : blocks) {
                int count = Math.min(BLOCK_SAMPLES, received - offset);
                ImaAdpcm.decode(block, count, pcm, offset * 2);
                offset += count;
            }
            return new PcmAudio(SAMPLE_RATE, pcm);
        }
    }

    private static final class Track {
        final UUID id;
        final Deque<Sentence> queue = new ArrayDeque<>();
        int generation, sequence;
        Assembly incoming;
        SharedEntityVoiceSound current;
        long nextAt;

        Track(UUID id) { this.id = id; }

        int buffered() {
            return queue.size() + (incoming == null ? 0 : 1) + (current == null ? 0 : 1);
        }

        void stop(SoundManager sounds) {
            if (current != null) {
                sounds.stop(current);
                current = null;
                NativeClientBridge.speaking(id, false);
            }
            nextAt = 0;
            incoming = null;
            for (var sentence : queue) sentence.audio.cancel(true);
            queue.clear();
        }

        void tick(SoundManager sounds, long now) {
            if (current != null) {
                if (!current.isStopped() && sounds.isActive(current)) return;
                current = null;
                NativeClientBridge.speaking(id, false);
                nextAt = now + SENTENCE_GAP_MS;
            }
            if (queue.isEmpty() || now < nextAt || !queue.getFirst().audio.isDone()) return;
            Sentence sentence = queue.removeFirst();
            PcmAudio audio;
            try {
                audio = sentence.audio.join();
            } catch (CompletionException failure) {
                // Invalid network audio discards this sentence, without blocking its successors.
                LOG.warn("ADPCM decode failed: {}", failure.getCause().getClass().getSimpleName());
                TalkHint.flash(I18n.get("numen_shared.voice.decode_failed"), 3000);
                return;
            }
            var sound = ClientPlatform.createVoiceSound(id, audio, sentence.volume);
            if (sound.isStopped()) return;
            sounds.play(sound);
            if (sounds.isActive(sound)) {
                current = sound;
                NativeClientBridge.speaking(id, true);
            }
        }
    }

    private void syncWorld(Minecraft game) {
        if (level != game.level) {
            clear();
            level = game.level;
        }
    }

    void clear() {
        var sounds = Minecraft.getInstance().getSoundManager();
        tracks.values().forEach(track -> track.stop(sounds));
        tracks.clear();
        decoder.getQueue().clear();
        level = null;
    }

    void tick(Minecraft game) {
        syncWorld(game);
        var sounds = game.getSoundManager();
        long now = Util.getMillis();
        tracks.values().removeIf(track -> {
            var body = ClientNumenLookup.resolve(track.id);
            if (body == null || body.isRemoved() || !body.isAlive()) {
                track.stop(sounds);
                return true;
            }
            track.tick(sounds, now);
            return false;
        });
    }

    void stop(UUID id, int generation) {
        syncWorld(Minecraft.getInstance());
        Track track = tracks.get(id);
        if (track == null) {
            if (ClientNumenLookup.resolve(id) == null) return;
            track = new Track(id);
            tracks.put(id, track);
        }
        if (generation < track.generation) return;
        track.stop(Minecraft.getInstance().getSoundManager());
        if (generation > track.generation) track.sequence = 0;
        track.generation = generation;
    }

    private Track begin(UUID id, int generation, int seq) {
        syncWorld(Minecraft.getInstance());
        if (ClientNumenLookup.resolve(id) == null) return null;
        Track track = tracks.computeIfAbsent(id, Track::new);
        if (generation < track.generation) return null;
        if (generation > track.generation) stop(id, generation);
        if (seq <= track.sequence) return null;
        track.sequence = seq;
        track.incoming = null;
        if (track.buffered() >= MAX_SENTENCES
                || tracks.values().stream().mapToInt(Track::buffered).sum() >= MAX_BUFFERED) {
            LOG.warn("Shared playback queue full, sentence rejected");
            return null;
        }
        return track;
    }

    void local(UUID id, int generation, int seq, PcmAudio pcm) {
        Track track = begin(id, generation, seq);
        if (track != null) track.queue.addLast(new Sentence(CompletableFuture.completedFuture(pcm), 1.0f));
    }

    void receive(Audio packet) {
        UUID id = packet.companionId();
        int generation = packet.generation();
        if (packet instanceof AudioStopS2C) {
            stop(id, generation);
        } else if (packet instanceof AudioStartS2C start) {
            Track track = begin(id, generation, start.clipSeq());
            if (track != null) track.incoming = new Assembly(start);
        } else {
            Track track = tracks.get(id);
            if (track == null || track.generation != generation || track.incoming == null) return;
            Assembly assembly = track.incoming;
            if (packet instanceof AudioChunkS2C chunk && chunk.clipSeq() == track.sequence) {
                if (!assembly.append(chunk)) {
                    track.incoming = null;
                    LOG.warn("Invalid shared audio block, sentence discarded");
                }
            } else if (packet instanceof AudioEndS2C end && end.clipSeq() == track.sequence) {
                track.incoming = null;
                if (assembly.received != assembly.start.totalSamples() || decoder.getQueue().remainingCapacity() == 0) {
                    LOG.warn("Incomplete audio or decoder busy, sentence discarded");
                    return;
                }
                track.queue.addLast(new Sentence(CompletableFuture.supplyAsync(assembly::decode, decoder),
                        assembly.start.volume()));
            }
        }
    }
}

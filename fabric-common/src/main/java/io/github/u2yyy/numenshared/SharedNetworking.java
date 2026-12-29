package io.github.u2yyy.numenshared;

import com.dwinovo.numen.api.entity.NumenPlayer;
import io.github.u2yyy.numenshared.SharedPackets.*;
import io.github.u2yyy.numenshared.core.AudioDownlink;
import io.github.u2yyy.numenshared.core.AudioDownlink.Clip;
import io.github.u2yyy.numenshared.core.Config;
import io.github.u2yyy.numenshared.core.SerialTtsEngine;
import io.github.u2yyy.numenshared.core.VoiceUplinkManager;
import io.github.u2yyy.numenshared.core.VoiceUplinkManager.Result;
import net.fabricmc.fabric.api.networking.v1.S2CPlayChannelEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;

/** One server thread. The play handler survives respawns, but never a reconnect. */
final class SharedNetworking implements AutoCloseable {
    interface Host {
        boolean allowsVoice(ServerPlayer player);
        CompletableFuture<String> transcribe(byte[] pcm);
        VoiceRoute captureRoute(ServerPlayer player);
        boolean playbackEnabled();
        double audioDistance();
    }

    interface VoiceRoute {
        void deliver(ServerPlayer player, String text, Receipt receipt);
    }

    interface Receipt {
        void send(String name, byte status, String note);
    }

    private static final String DISABLED = "共享语音权限已变更或同伴离线";
    private final VoiceUplinkManager uplink = new VoiceUplinkManager(() -> System.nanoTime() / 1_000_000);
    private final Map<UUID, Peer> peers = new HashMap<>();
    private Host host;
    private int generation;

    /** Epochs never reset on seat changes, respawn or configuration reload. */
    final class Speaker {
        final SerialTtsEngine tts;
        private final UUID id;
        private final Optional<HostServices> local;
        private int epoch = ++generation;
        private int sequence;

        Speaker(UUID id, String name, Config.Tts config, Function<String, CompletableFuture<byte[]>> synth,
                Optional<HostServices> local) {
            this.id = id;
            this.local = local;
            tts = new SerialTtsEngine(name, config, synth, this::silence);
        }

        private void silence() {
            epoch = ++generation;
            local.ifPresent(client -> client.stopPlayback(id, epoch));
            for (Peer peer : peers.values()) peer.downlink.stop(id, epoch);
        }

        void tick() {
            tts.tick(pcm -> {
                int seq = ++sequence;
                local.ifPresent(client -> client.play(id, epoch, seq, pcm));
                Clip clip = null;
                for (Peer peer : peers.values()) {
                    if (!peer.audible(id)) continue;
                    if (clip == null) clip = new Clip(id, epoch, seq, pcm);
                    if (!peer.downlink.offer(clip)) NumenShared.LOG.warn("Shared audio queue full, playback stopped");
                }
            });
        }
    }

    void register() {
        FabricNetwork.register(this::receive);
        S2CPlayChannelEvents.REGISTER.register((handler, sender, server, ids) -> {
            Peer peer = peers.get(handler.getPlayer().getUUID());
            if (peer != null && peer.handler == handler && !peer.mismatch) peer.advertise();
        });
        S2CPlayChannelEvents.UNREGISTER.register((handler, sender, server, ids) -> {
            Peer peer = peers.get(handler.getPlayer().getUUID());
            if (peer == null || peer.handler != handler) return;
            if (ids.contains(Channel.HELLO_S2C.id) || ids.contains(Channel.TRANSCRIPT.id) || ids.contains(Channel.REPLY.id)) {
                peer.cancel(DISABLED);
                peer.downlink.disconnect();
                peer.hello = null;
                peer.capabilities = null;
                peer.session = uplink.connect(peer.id);
            } else {
                peer.advertise();
            }
        });
    }

    void join(ServerGamePacketListenerImpl handler) {
        ServerPlayer player = handler.getPlayer();
        if (!NativePartyHost.realPlayer(player)) return;
        Peer peer = new Peer(handler);
        peers.put(player.getUUID(), peer);
        peer.advertise();
    }

    boolean disconnect(ServerGamePacketListenerImpl handler) {
        UUID id = handler.getPlayer().getUUID();
        Peer peer = peers.get(id);
        if (peer == null || peer.handler != handler) return false;
        peers.remove(id);
        peer.downlink.disconnect();
        uplink.disconnect(id);
        return true;
    }

    void setHost(Host next) {
        if (host != null) cancelAll("共享配置已重载，请重新录音");
        host = next;
        refresh();
    }

    void refresh() {
        for (Peer peer : peers.values()) {
            if (peer.capabilities != null && peer.handler.isAcceptingMessages()) peer.advertise();
        }
    }

    void cancelAll(String reason) {
        for (Peer peer : peers.values()) peer.cancel(reason);
    }

    void tick() {
        for (Peer peer : peers.values()) {
            if (peer.capabilities == null || !peer.handler.isAcceptingMessages()) continue;
            peer.advertise();
            uplink.poll(peer.id, peer.session).ifPresent(peer::complete);
            peer.downlink.tick(peer::audible, peer::sendBlock);
        }
    }

    private void receive(ServerGamePacketListenerImpl handler, Packet packet) {
        Peer peer = peers.get(handler.getPlayer().getUUID());
        if (peer == null || peer.handler != handler || peer.hello == null || peer.mismatch
                || !handler.isAcceptingMessages()) return;
        if (packet instanceof HelloC2S hello) {
            if (hello.protocolVersion() != PROTOCOL_VERSION) {
                peer.mismatch = true;
                peer.downlink.disconnect();
                peer.capabilities = null;
                peer.cancel(DISABLED);
                handler.getPlayer().sendSystemMessage(Component.literal("Numen Shared 协议版本不匹配，已切换为公屏文字共享。"));
            } else {
                peer.capabilities = hello;
                if (!hello.canPlay()) peer.downlink.disconnect();
                if (!hello.canRecord()) peer.cancel(DISABLED);
                peer.advertise();
            }
        } else if (peer.capabilities != null && packet instanceof Voice voice) {
            peer.voice(voice);
        }
    }

    void reply(ServerPlayer player, UUID companion, String name, String text) {
        if (!NativePartyHost.realPlayer(player)) return;
        Peer peer = peers.get(player.getUUID());
        if (peer != null && peer.handler == player.connection && peer.capabilities != null
                && ServerPlayNetworking.canSend(player, Channel.REPLY.id)) {
            FabricNetwork.send(peer.handler, new CompanionReplyS2C(companion, name, bounded(text)));
        } else {
            player.sendSystemMessage(Component.literal("<" + name + "> " + text));
        }
    }

    private static String bounded(String text) {
        int bytes = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            bytes += cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
            if (bytes > MAX_TEXT_UTF8_BYTES) return text.substring(0, i);
            i += Character.charCount(cp);
        }
        return text;
    }

    @Override public void close() {
        uplink.close();
        peers.values().forEach(peer -> peer.downlink.disconnect());
        peers.clear();
        host = null;
    }

    private final class Peer {
        final ServerGamePacketListenerImpl handler;
        final UUID id;
        final AudioDownlink downlink = new AudioDownlink(this::sendStop);
        int session;
        VoiceRoute pendingRoute;
        HelloS2C hello;
        HelloC2S capabilities;
        boolean mismatch;

        Peer(ServerGamePacketListenerImpl handler) {
            this.handler = handler;
            id = handler.getPlayer().getUUID();
            session = uplink.connect(id);
        }

        boolean allowed() {
            return host != null && ServerPlayNetworking.canSend(handler, Channel.TRANSCRIPT.id)
                    && host.allowsVoice(handler.getPlayer());
        }

        boolean remote() {
            var player = handler.getPlayer();
            return !player.server.isSingleplayerOwner(player.getGameProfile());
        }

        boolean audible(UUID companion) {
            if (capabilities == null || !capabilities.canPlay() || !hello.voicePlaybackEnabled()
                    || !handler.isAcceptingMessages() || !remote()) return false;
            var player = handler.getPlayer();
            var players = player.server.getPlayerList();
            return players.getPlayer(id) == player && NativePartyHost.realPlayer(player)
                    && players.getPlayer(companion) instanceof NumenPlayer npc && npc.isAlive()
                    && player.level() == npc.level() && player.distanceTo(npc) <= host.audioDistance();
        }

        void sendBlock(Clip clip, int index) {
            if (index == 0) {
                // Provider gain was applied once during WAV conversion, including for local playback.
                FabricNetwork.send(handler, new AudioStartS2C(clip.id(), clip.generation(), clip.seq(),
                        SAMPLE_RATE, clip.samples(), 1.0f));
            }
            FabricNetwork.send(handler, new AudioChunkS2C(clip.id(), clip.generation(), clip.seq(),
                    index, clip.block(index)));
            if (index + 1 == clip.blockCount()) {
                FabricNetwork.send(handler, new AudioEndS2C(clip.id(), clip.generation(), clip.seq()));
            }
        }

        void sendStop(UUID companion, int generation) {
            if (capabilities != null && capabilities.canPlay() && handler.isAcceptingMessages()
                    && remote() && ServerPlayNetworking.canSend(handler, Channel.AUDIO_STOP.id)) {
                FabricNetwork.send(handler, new AudioStopS2C(companion, generation));
            }
        }

        void advertise() {
            if (!ServerPlayNetworking.canSend(handler, Channel.HELLO_S2C.id)) return;
            boolean input = allowed();
            boolean playback = host != null && host.playbackEnabled() && remote()
                    && ServerPlayNetworking.canSend(handler, Channel.AUDIO_START.id)
                    && ServerPlayNetworking.canSend(handler, Channel.AUDIO_CHUNK.id)
                    && ServerPlayNetworking.canSend(handler, Channel.AUDIO_END.id)
                    && ServerPlayNetworking.canSend(handler, Channel.AUDIO_STOP.id);
            if (hello != null && hello.voiceInputAllowed() == input && hello.voicePlaybackEnabled() == playback) return;
            if (!playback) downlink.disconnect();
            if (!input) cancel(DISABLED);
            hello = new HelloS2C(PROTOCOL_VERSION, session, input, playback);
            FabricNetwork.send(handler, hello);
        }

        void cancel(String reason) {
            pendingRoute = null;
            for (int utterance : uplink.cancel(id)) {
                transcript(new TranscriptS2C(utterance, "", "", NOT_DELIVERED, reason));
            }
        }

        void transcript(TranscriptS2C packet) {
            if (capabilities != null && ServerPlayNetworking.canSend(handler, Channel.TRANSCRIPT.id)) {
                FabricNetwork.send(handler, packet);
            }
        }

        void voice(Voice voice) {
            int utterance = voice.utteranceId();
            if (voice.sessionId() != session) return; // No session field in S2C transcripts: never echo a replay.
            if (!capabilities.canRecord() || !allowed()) {
                cancel(DISABLED);
                if (voice instanceof VoiceStartC2S) {
                    transcript(new TranscriptS2C(utterance, "", "", NOT_DELIVERED, DISABLED));
                }
                return;
            }
            Result result;
            if (voice instanceof VoiceStartC2S) {
                result = uplink.start(id, session, utterance);
            } else if (voice instanceof VoiceChunkC2S chunk) {
                result = uplink.chunk(id, session, utterance, chunk.seq(), chunk.pcm16k());
            } else {
                var end = (VoiceEndC2S) voice;
                result = uplink.end(id, session, utterance, end.cancelled(), pcm -> {
                    pendingRoute = host.captureRoute(handler.getPlayer());
                    return host.transcribe(pcm);
                });
            }
            if (result != Result.OK && result != Result.CANCELLED) {
                transcript(new TranscriptS2C(utterance, "", "", NOT_DELIVERED, result.note));
            }
        }

        void complete(VoiceUplinkManager.Completion completion) {
            if (completion.sessionId() != session || peers.get(id) != this) return;
            int utterance = completion.utteranceId();
            // A second recording can expire while the submitted take is still pending.
            VoiceRoute route = pendingRoute;
            if (completion.result() != Result.IDLE) pendingRoute = null;
            String text = bounded(completion.text());
            if (completion.result() != Result.OK) {
                transcript(new TranscriptS2C(utterance, "", "", FAILED, completion.result().note));
            } else if (text.length() < completion.text().length()) {
                transcript(new TranscriptS2C(utterance, "", text, NOT_DELIVERED, "转写过长，已截断，请缩短录音"));
            } else if (!allowed()) {
                transcript(new TranscriptS2C(utterance, "", text, NOT_DELIVERED, DISABLED));
            } else {
                route.deliver(handler.getPlayer(), text, (name, status, note) ->
                        transcript(new TranscriptS2C(utterance, bounded(name), text, status, note)));
            }
        }
    }
}

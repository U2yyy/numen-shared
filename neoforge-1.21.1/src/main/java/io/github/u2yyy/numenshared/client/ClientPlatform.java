package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.client.voice.PcmAudio;
import io.github.u2yyy.numenshared.NumenShared;
import io.github.u2yyy.numenshared.ServerNetwork;
import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class ClientPlatform {
    private ClientPlatform() {}

    public static void register(IEventBus modBus) {
        if (!SharedVoiceClient.install()) return;
        var voice = new SharedVoiceClient();
        ServerNetwork.bindClient((connection, packet) -> {
            var listener = Minecraft.getInstance().getConnection();
            if (listener != null && listener.getConnection() == connection) voice.receive(packet);
        });
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(voice.key()));
        modBus.addListener((RegisterGuiLayersEvent event) ->
                event.registerAboveAll(ResourceLocation.fromNamespaceAndPath(NumenShared.ID, "shared_voice"),
                        (graphics, tickCounter) -> voice.render(graphics)));
        var bus = NeoForge.EVENT_BUS;
        bus.addListener((ClientTickEvent.Post event) -> voice.tick(Minecraft.getInstance()));
        bus.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            var listener = Minecraft.getInstance().getConnection();
            if (listener == null || listener.getConnection() == event.getConnection()) voice.disconnect();
        });
    }

    static boolean canSend(Channel channel) {
        var listener = Minecraft.getInstance().getConnection();
        return listener != null && listener.hasChannel(ServerNetwork.type(channel));
    }

    static void send(Packet packet) { PacketDistributor.sendToServer(new ServerNetwork.Payload(packet)); }

    static SharedEntityVoiceSound createVoiceSound(UUID companion, PcmAudio audio, float volume) {
        return new SharedEntityVoiceSound(companion, audio, volume) {
            @Override public CompletableFuture<AudioStream> getStream(SoundBufferLibrary loader, Sound sound, boolean looping) {
                return openStream();
            }
        };
    }
}

package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.client.voice.PcmAudio;
import io.github.u2yyy.numenshared.ServerNetwork;
import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;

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
        modBus.addListener((RegisterGuiOverlaysEvent event) ->
                event.registerAboveAll("shared_voice", (gui, graphics, delta, width, height) -> voice.render(graphics)));
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) voice.tick(Minecraft.getInstance());
        });
        bus.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            var listener = Minecraft.getInstance().getConnection();
            if (listener == null || listener.getConnection() == event.getConnection()) voice.disconnect();
        });
    }

    static boolean canSend(Channel channel) {
        var listener = Minecraft.getInstance().getConnection();
        return listener != null && ServerNetwork.isRemotePresent(listener.getConnection());
    }

    static void send(Packet packet) { ServerNetwork.sendToServer(packet); }

    static SharedEntityVoiceSound createVoiceSound(UUID companion, PcmAudio audio, float volume) {
        return new SharedEntityVoiceSound(companion, audio, volume) {
            @Override public CompletableFuture<AudioStream> getStream(SoundBufferLibrary loader, Sound sound, boolean looping) {
                return openStream();
            }
        };
    }
}

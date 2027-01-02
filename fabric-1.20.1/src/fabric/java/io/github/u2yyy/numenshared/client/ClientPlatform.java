package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.client.voice.PcmAudio;
import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import java.util.UUID;

public final class ClientPlatform implements ClientModInitializer {
    @Override public void onInitializeClient() {
        if (!SharedVoiceClient.install()) return;
        var voice = new SharedVoiceClient();
        KeyBindingHelper.registerKeyBinding(voice.key());
        ClientNetwork.register(voice);
        ClientTickEvents.END_CLIENT_TICK.register(voice::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, game) -> game.execute(() -> {
            if (game.getConnection() == null || game.getConnection() == handler) voice.disconnect();
        }));
    }

    static boolean canSend(Channel channel) { return ClientPlayNetworking.canSend(channel.id); }

    static void send(Packet packet) { ClientNetwork.send(packet); }

    static SharedEntityVoiceSound createVoiceSound(UUID companion, PcmAudio audio, float volume) {
        return new SharedEntityVoiceSound(companion, audio, volume);
    }
}

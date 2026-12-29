package io.github.u2yyy.numenshared.client;

import io.github.u2yyy.numenshared.FabricNetwork;
import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;

final class ClientNetwork {
    private ClientNetwork() {}

    static void register(SharedVoiceClient voice) {
        for (Channel channel : Channel.values()) {
            if (!channel.clientbound) continue;
            boolean registered = ClientPlayNetworking.registerGlobalReceiver(channel.id, (client, handler, buf, sender) -> {
                Packet packet = channel.decode(buf);
                client.execute(() -> {
                    if (client.getConnection() == handler) voice.receive(packet);
                });
            });
            if (!registered) throw new IllegalStateException("Duplicate S2C receiver: " + channel.id);
        }
        HudRenderCallback.EVENT.register((graphics, tickDelta) -> voice.render(graphics));
    }

    static void send(Packet packet) {
        ClientPlayNetworking.send(packet.channel().id, FabricNetwork.encode(packet));
    }
}

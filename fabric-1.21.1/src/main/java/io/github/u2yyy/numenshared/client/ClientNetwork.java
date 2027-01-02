package io.github.u2yyy.numenshared.client;

import io.github.u2yyy.numenshared.ServerNetwork;
import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;

final class ClientNetwork {
    private ClientNetwork() {}

    static void register(SharedVoiceClient voice) {
        for (Channel channel : Channel.values()) {
            if (!channel.clientbound) continue;
            boolean registered = ClientPlayNetworking.registerGlobalReceiver(ServerNetwork.type(channel), (payload, context) -> {
                if (context.client().getConnection() != null && ClientPlayNetworking.getSender() == context.responseSender()) {
                    voice.receive(payload.packet());
                }
            });
            if (!registered) throw new IllegalStateException("Duplicate S2C receiver: " + channel.id);
        }
        HudRenderCallback.EVENT.register((graphics, tickCounter) -> voice.render(graphics));
    }

    static void send(Packet packet) {
        ClientPlayNetworking.send(new ServerNetwork.Payload(packet));
    }
}

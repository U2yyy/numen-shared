package io.github.u2yyy.numenshared;

import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.util.function.BiConsumer;

public final class ServerNetwork {
    private ServerNetwork() {}

    static void register(BiConsumer<ServerGamePacketListenerImpl, Packet> receive) {
        for (Channel channel : Channel.values()) {
            if (channel.clientbound) continue;
            boolean registered = ServerPlayNetworking.registerGlobalReceiver(channel.id, (server, player, handler, buf, sender) -> {
                Packet packet = channel.decode(buf);
                server.execute(() -> receive.accept(handler, packet));
            });
            if (!registered) throw new IllegalStateException("Duplicate C2S receiver: " + channel.id);
        }
    }

    public static FriendlyByteBuf encode(Packet packet) {
        FriendlyByteBuf buf = PacketByteBufs.create();
        packet.write(buf);
        return buf;
    }

    static boolean canSend(ServerGamePacketListenerImpl handler, Channel channel) {
        return ServerPlayNetworking.canSend(handler, channel.id);
    }

    static void send(ServerGamePacketListenerImpl handler, Packet packet) {
        ServerPlayNetworking.send(handler.getPlayer(), packet.channel().id, encode(packet));
    }
}

package io.github.u2yyy.numenshared;

import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;
import java.util.function.BiConsumer;

public final class ServerNetwork {
    private static final String VERSION = "1";
    private static final Channel[] CHANNELS = Channel.values();
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(NumenShared.ID, "main"), () -> VERSION,
            ServerNetwork::accepts, ServerNetwork::accepts);
    private static BiConsumer<Connection, Packet> clientReceiver;

    private ServerNetwork() {}

    private record Serverbound(Packet packet) {}
    private record Clientbound(Packet packet) {}

    private static boolean accepts(String version) {
        return VERSION.equals(version) || NetworkRegistry.ABSENT.version().equals(version)
                || NetworkRegistry.ACCEPTVANILLA.equals(version);
    }

    static void register(BiConsumer<ServerGamePacketListenerImpl, Packet> receive) {
        CHANNEL.registerMessage(0, Serverbound.class,
                (msg, buf) -> encode(buf, msg.packet()), buf -> new Serverbound(decode(buf, false)),
                (msg, context) -> {
                    var ctx = context.get();
                    ctx.enqueueWork(() -> {
                        var player = ctx.getSender();
                        if (player != null) receive.accept(player.connection, msg.packet());
                    });
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(1, Clientbound.class,
                (msg, buf) -> encode(buf, msg.packet()), buf -> new Clientbound(decode(buf, true)),
                (msg, context) -> {
                    var ctx = context.get();
                    ctx.enqueueWork(() -> clientReceiver.accept(ctx.getNetworkManager(), msg.packet()));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    public static void bindClient(BiConsumer<Connection, Packet> receive) { clientReceiver = receive; }

    private static void encode(FriendlyByteBuf buf, Packet packet) {
        buf.writeEnum(packet.channel());
        packet.write(buf);
    }

    private static Packet decode(FriendlyByteBuf buf, boolean clientbound) {
        int id = buf.readVarInt();
        if (id < 0 || id >= CHANNELS.length || CHANNELS[id].clientbound != clientbound) {
            throw new DecoderException("Invalid Shared channel: " + id);
        }
        return CHANNELS[id].decode(buf);
    }

    static boolean canSend(ServerGamePacketListenerImpl handler, Channel channel) {
        return isRemotePresent(handler.connection);
    }

    public static boolean isRemotePresent(Connection connection) {
        return CHANNEL.isRemotePresent(connection);
    }

    static void send(ServerGamePacketListenerImpl handler, Packet packet) {
        CHANNEL.sendTo(new Clientbound(packet), handler.connection, NetworkDirection.PLAY_TO_CLIENT);
    }

    public static void sendToServer(Packet packet) { CHANNEL.sendToServer(new Serverbound(packet)); }
}

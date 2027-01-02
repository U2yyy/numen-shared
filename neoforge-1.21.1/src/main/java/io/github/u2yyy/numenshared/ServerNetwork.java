package io.github.u2yyy.numenshared;

import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.EnumMap;
import java.util.function.BiConsumer;

public final class ServerNetwork {
    private static final EnumMap<Channel, CustomPacketPayload.Type<Payload>> TYPES = new EnumMap<>(Channel.class);
    private static BiConsumer<Connection, Packet> clientReceiver;
    private static BiConsumer<ServerGamePacketListenerImpl, Packet> serverReceiver;

    private ServerNetwork() {}

    public record Payload(Packet packet) implements CustomPacketPayload {
        @Override public Type<Payload> type() { return ServerNetwork.type(packet.channel()); }
    }

    public static CustomPacketPayload.Type<Payload> type(Channel channel) { return TYPES.get(channel); }

    static void bindServer(BiConsumer<ServerGamePacketListenerImpl, Packet> receive) { serverReceiver = receive; }

    public static void bindClient(BiConsumer<Connection, Packet> receive) { clientReceiver = receive; }

    static void registerPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
        for (Channel channel : Channel.values()) {
            var type = new CustomPacketPayload.Type<Payload>(channel.id);
            TYPES.put(channel, type);
            var codec = new StreamCodec<FriendlyByteBuf, Payload>() {
                @Override public Payload decode(FriendlyByteBuf buf) { return new Payload(channel.decode(buf)); }
                @Override public void encode(FriendlyByteBuf buf, Payload payload) { payload.packet().write(buf); }
            };
            // The registrar runs play handlers on the game thread by default.
            if (channel.clientbound) {
                registrar.playToClient(type, codec, (payload, ctx) -> clientReceiver.accept(ctx.connection(), payload.packet()));
            } else {
                registrar.playToServer(type, codec, (payload, ctx) -> {
                    if (ctx.player() instanceof ServerPlayer player && player.connection == ctx.listener()) {
                        serverReceiver.accept(player.connection, payload.packet());
                    }
                });
            }
        }
    }

    static boolean canSend(ServerGamePacketListenerImpl handler, Channel channel) {
        return handler.hasChannel(type(channel));
    }

    static void send(ServerGamePacketListenerImpl handler, Packet packet) {
        PacketDistributor.sendToPlayer(handler.getPlayer(), new Payload(packet));
    }
}

package io.github.u2yyy.numenshared;

import io.github.u2yyy.numenshared.SharedPackets.Channel;
import io.github.u2yyy.numenshared.SharedPackets.Packet;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.util.EnumMap;
import java.util.function.BiConsumer;

public final class ServerNetwork {
    private static final EnumMap<Channel, CustomPacketPayload.Type<Payload>> TYPES = new EnumMap<>(Channel.class);

    private ServerNetwork() {}

    public record Payload(Packet packet) implements CustomPacketPayload {
        @Override public Type<Payload> type() { return TYPES.get(packet.channel()); }
    }

    public static CustomPacketPayload.Type<Payload> type(Channel channel) { return TYPES.get(channel); }

    static void register(BiConsumer<ServerGamePacketListenerImpl, Packet> receive) {
        for (Channel channel : Channel.values()) {
            var type = new CustomPacketPayload.Type<Payload>(channel.id);
            TYPES.put(channel, type);
            var registry = channel.clientbound ? PayloadTypeRegistry.playS2C() : PayloadTypeRegistry.playC2S();
            registry.register(type, new StreamCodec<FriendlyByteBuf, Payload>() {
                @Override public Payload decode(FriendlyByteBuf buf) { return new Payload(channel.decode(buf)); }
                @Override public void encode(FriendlyByteBuf buf, Payload payload) { payload.packet.write(buf); }
            });
            if (!channel.clientbound) {
                boolean registered = ServerPlayNetworking.registerGlobalReceiver(type,
                        (payload, context) -> receive.accept(context.player().connection, payload.packet));
                if (!registered) throw new IllegalStateException("Duplicate C2S receiver: " + channel.id);
            }
        }
    }

    static boolean canSend(ServerGamePacketListenerImpl handler, Channel channel) {
        return ServerPlayNetworking.canSend(handler, channel.id);
    }

    static void send(ServerGamePacketListenerImpl handler, Packet packet) {
        ServerPlayNetworking.send(handler.getPlayer(), new Payload(packet));
    }
}

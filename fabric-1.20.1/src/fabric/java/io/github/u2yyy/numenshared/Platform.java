package io.github.u2yyy.numenshared;

import io.github.u2yyy.numenshared.SharedPackets.Channel;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.S2CPlayChannelEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;

public final class Platform implements ModInitializer {
    @Override public void onInitialize() {
        new NumenShared().initialize();
    }

    static Path configDir() { return FabricLoader.getInstance().getConfigDir(); }

    static boolean isFakePlayer(ServerPlayer player) { return player instanceof FakePlayer; }

    static void register(NumenShared mod, SharedNetworking network) {
        ServerNetwork.register(network::receive);
        S2CPlayChannelEvents.REGISTER.register((handler, sender, server, ids) -> network.channelsRegistered(handler));
        S2CPlayChannelEvents.UNREGISTER.register((handler, sender, server, ids) ->
                network.channelsUnregistered(handler,
                        ids.contains(Channel.HELLO_S2C.id) || ids.contains(Channel.TRANSCRIPT.id)
                                || ids.contains(Channel.REPLY.id)));
        ServerTickEvents.START_SERVER_TICK.register(mod::startTick);
        ServerTickEvents.END_SERVER_TICK.register(mod::endTick);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> mod.join(handler, server));
        // Fabric 1.20.1 can report channelInactive on Netty before onDisconnected.
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                server.execute(() -> mod.disconnect(handler, server)));
        ServerMessageEvents.CHAT_MESSAGE.register((message, player, params) -> mod.chat(player, message.signedContent()));
        ServerLifecycleEvents.SERVER_STOPPING.register(mod::stop);
    }
}

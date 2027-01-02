package io.github.u2yyy.numenshared;

import io.github.u2yyy.numenshared.client.ClientPlatform;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Path;

@Mod(NumenShared.ID)
public final class Platform {
    public Platform(IEventBus modBus) {
        if (new NumenShared().initialize()) {
            modBus.addListener(ServerNetwork::registerPayloads);
            if (FMLEnvironment.dist == Dist.CLIENT) ClientPlatform.register(modBus);
        }
    }

    static Path configDir() { return FMLPaths.CONFIGDIR.get(); }

    static boolean isFakePlayer(ServerPlayer player) { return player instanceof FakePlayer; }

    static void register(NumenShared mod, SharedNetworking network) {
        ServerNetwork.bindServer(network::receive);
        var bus = NeoForge.EVENT_BUS;
        bus.addListener((ServerTickEvent.Pre event) -> mod.startTick(event.getServer()));
        bus.addListener((ServerTickEvent.Post event) -> mod.endTick(event.getServer()));
        bus.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) mod.join(player.connection, player.server);
        });
        bus.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) mod.disconnect(player.connection, player.server);
        });
        bus.addListener(EventPriority.LOWEST, (ServerChatEvent event) ->
                mod.chat(event.getPlayer(), event.getRawText()));
        bus.addListener((ServerStoppingEvent event) -> mod.stop(event.getServer()));
    }
}

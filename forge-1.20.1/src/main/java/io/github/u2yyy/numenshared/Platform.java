package io.github.u2yyy.numenshared;

import io.github.u2yyy.numenshared.client.ClientPlatform;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;

@Mod(NumenShared.ID)
public final class Platform {
    public Platform() {
        ModLoadingContext.get().registerDisplayTest(IExtensionPoint.DisplayTest.IGNORE_SERVER_VERSION);
        new NumenShared().initialize();
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ClientPlatform.register(FMLJavaModLoadingContext.get().getModEventBus());
        }
    }

    static Path configDir() { return FMLPaths.CONFIGDIR.get(); }

    static boolean isFakePlayer(ServerPlayer player) { return player instanceof FakePlayer; }

    static void register(NumenShared mod, SharedNetworking network) {
        ServerNetwork.register(network::receive);
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener((TickEvent.ServerTickEvent event) -> {
            if (event.phase == TickEvent.Phase.START) mod.startTick(event.getServer());
            else if (event.phase == TickEvent.Phase.END) mod.endTick(event.getServer());
        });
        bus.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) mod.join(player.connection, player.server);
        });
        bus.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) mod.disconnect(player.connection, player.server);
        });
        bus.addListener(EventPriority.LOWEST, (ServerChatEvent event) -> {
            // Forge 1.20.1 posts this from its asynchronous chat decorator.
            var player = event.getPlayer();
            var text = event.getRawText();
            player.server.execute(() -> mod.chat(player, text));
        });
        bus.addListener((ServerStoppingEvent event) -> mod.stop(event.getServer()));
    }
}

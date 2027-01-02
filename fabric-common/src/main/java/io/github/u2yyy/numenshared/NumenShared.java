package io.github.u2yyy.numenshared;

import com.dwinovo.numen.api.CompanionEvent;
import com.dwinovo.numen.api.NumenPlugins;
import com.dwinovo.numen.api.agent.inbox.EventTypes;
import com.dwinovo.numen.api.event.NumenEvents;
import com.dwinovo.numen.api.platform.ServerLifecycle;
import com.dwinovo.numen.api.platform.Services;
import com.dwinovo.numen.api.plugin.PluginRoster;
import com.dwinovo.numen.api.skin.SkinProfile;
import com.dwinovo.numen.api.store.StoreException;
import com.google.gson.JsonParseException;
import io.github.u2yyy.numenshared.core.ConfigLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

public final class NumenShared {
    public static final String ID = "numen_shared";
    static final Logger LOG = LoggerFactory.getLogger(ID);
    private static boolean enabled;
    private static Function<MinecraftServer, HostServices> integratedServices;
    private final SharedNetworking network = new SharedNetworking();
    private MinecraftServer server;
    private Party party;
    private NativePartyHost nativeHost;
    private String configError;

    public static boolean installHostServices(Function<MinecraftServer, HostServices> factory) {
        if (!enabled) return false;
        integratedServices = factory;
        return true;
    }

    boolean initialize() {
        if (!NumenPlugins.admit(PluginRoster.Source.JAR, ID, "numen")) return false;
        // Loader callbacks live until process exit, so plugin changes require a restart.
        NumenPlugins.register(ID, PluginRoster.Unloading.NEEDS_RESTART, numen -> {
            numen.companionOption(ShareMode.OPTION);
            numen.registerEventType("teammate_hurt", false);
            Platform.register(this, network);
            enabled = true;
            var root = Commands.literal("shared");
            root.then(Commands.literal("status").executes(ctx -> command(ctx.getSource(), "status")));
            root.then(Commands.literal("nudge").requires(source -> Services.permissions().isAdmin(source))
                    .then(Commands.literal("on").executes(ctx -> nudge(ctx.getSource(), true)))
                    .then(Commands.literal("off").executes(ctx -> nudge(ctx.getSource(), false))));
            for (String action : List.of("reload", "stop", "mute", "unmute", "summon", "rest")) {
                root.then(Commands.literal(action).requires(source -> Services.permissions().isAdmin(source))
                        .executes(ctx -> command(ctx.getSource(), action)));
            }
            numen.command(root);
            numen.on(CompanionEvent.ABORT, this::interrupted);
            numen.on(CompanionEvent.DEATH, npc -> removed(npc.getUUID()));
            numen.on(CompanionEvent.REMOVE, npc -> removed(npc.getUUID()));
            NumenEvents.onDelivered((id, entry) -> {
                if (nativeHost != null && (EventTypes.OWNER_HURT.equals(entry.type()) || "teammate_hurt".equals(entry.type()))) {
                    nativeHost.hurt(id);
                }
            });

            ServerLifecycle.afterStarted(s -> {
                if (s.isDedicatedServer()) {
                    server = s;
                    load(true);
                } else {
                    nativeHost = new NativePartyHost(s, numen, integratedServices.apply(s), network);
                    network.setHost(nativeHost);
                    server = s;
                }
            });
        });
        return enabled;
    }

    void startTick(MinecraftServer s) {
        if (s == server && party != null) party.startTick();
    }

    void endTick(MinecraftServer s) {
        if (s != server) return;
        if (nativeHost != null) nativeHost.tick();
        else if (party != null) party.tick();
        network.tick();
    }

    void join(ServerGamePacketListenerImpl handler, MinecraftServer s) {
        if (s != server) return;
        network.join(handler);
        if (party != null) party.join(handler.getPlayer());
    }

    void disconnect(ServerGamePacketListenerImpl handler, MinecraftServer s) {
        if (s != server || !network.disconnect(handler)) return;
        if (nativeHost != null) nativeHost.leave(handler.getPlayer());
        else if (party != null) party.leave(handler.getPlayer());
    }

    void chat(ServerPlayer player, String text) {
        if (nativeHost != null) nativeHost.chat(player, text);
        else if (party != null) party.receive(player, text);
    }

    void stop(MinecraftServer s) {
        if (s != server) return;
        if (nativeHost != null) nativeHost.close();
        nativeHost = null;
        if (party != null) party.close();
        network.close();
        party = null;
        server = null;
    }

    private void interrupted(UUID id) {
        if (nativeHost != null) nativeHost.interrupted(id);
        else if (party != null && id.equals(party.companionId())) party.interrupted();
    }

    private void removed(UUID id) {
        if (nativeHost != null) nativeHost.remove(id);
        else interrupted(id);
    }

    private void load(boolean initialize) {
        Path dir = Platform.configDir().resolve(ID);
        Party next;
        try {
            var loaded = initialize ? ConfigLoader.initialize(dir) : ConfigLoader.load(dir, System.getenv());
            Path file = dir.resolve("skin.json");
            Optional<SkinProfile> skin = Optional.empty();
            if (Files.exists(file)) {
                var profile = SkinProfile.read(Files.readString(file));
                var textures = SkinProfile.texturesOf(profile.value());
                if (textures == null || !textures.variant().equals(profile.variant())
                        || profile.signature().isBlank() || profile.png().length == 0) {
                    throw new IllegalArgumentException("Invalid skin.json");
                }
                skin = Optional.of(profile);
            }
            next = new Party(server, dir, loaded, skin, network);
        } catch (IOException | UncheckedIOException | SecurityException | JsonParseException
                 | IllegalArgumentException | IllegalStateException failure) {
            String reason = failure instanceof IllegalArgumentException && failure.getMessage() != null
                    && failure.getMessage().startsWith("Invalid ") ? failure.getMessage() : failure.getClass().getSimpleName();
            configError = (party == null ? "配置加载失败" : "重载失败，仍使用原配置")
                    + "，请检查 config.json、persona.md 和可选 skin.json（" + reason + "）";
            LOG.error("Numen Shared configuration rejected: {}", configError);
            return;
        }
        // Config, persona, skin and model settings have all been validated before switching.
        Party previous = party;
        network.setHost(null);
        party = null;
        try {
            if (previous != null) previous.close();
            next.activate();
            party = next;
            configError = null;
        } catch (StoreException | UncheckedIOException | SecurityException | IllegalArgumentException | IllegalStateException failure) {
            configError = "初始化失败（切换运行配置，" + failure.getClass().getSimpleName() + "）";
            LOG.error(configError, failure);
            next.close();
            return;
        }
        network.setHost(next);
    }

    private int nudge(CommandSourceStack source, boolean enabled) {
        if (server != source.getServer()) {
            source.sendFailure(Component.literal("Numen Shared 尚未启动"));
            return 0;
        }
        if (nativeHost == null) {
            source.sendFailure(Component.literal("独立服请修改 config.json 的 companion.idle_nudge_seconds（0 关闭），再执行 /numen shared reload。"));
            return 0;
        }
        nativeHost.setIdleNudgeEnabled(enabled);
        source.sendSuccess(() -> Component.literal(enabled ? "空闲提醒：开" : "空闲提醒：关"), false);
        return 1;
    }

    private int command(CommandSourceStack source, String action) {
        if (server != source.getServer()) {
            source.sendFailure(Component.literal("Numen Shared 尚未启动"));
            return 0;
        }
        if (action.equals("stop")) network.cancelAll("共享语音已停止");
        if (nativeHost != null) {
            String status = nativeHost.command(action);
            source.sendSuccess(() -> Component.literal(status), false);
            return 1;
        }
        if (action.equals("reload")) load(false);
        if (party == null || action.equals("reload") && configError != null) {
            source.sendFailure(Component.literal(configError));
            return 0;
        }
        switch (action) {
            case "stop" -> party.stop();
            case "mute", "unmute" -> party.mute(action.equals("mute"));
            case "summon" -> party.requestSummon();
            case "rest" -> {
                party.rest(true);
                network.refresh();
            }
            case "status", "reload" -> { }
            default -> throw new IllegalArgumentException(action);
        }
        String status = party.status() + (configError == null ? "" : " | " + configError);
        source.sendSuccess(() -> Component.literal(status), false);
        return 1;
    }
}

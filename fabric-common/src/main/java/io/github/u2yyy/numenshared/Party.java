package io.github.u2yyy.numenshared;

import com.dwinovo.numen.api.agent.inbox.EventTypes;
import com.dwinovo.numen.api.entity.CompanionRegistry;
import com.dwinovo.numen.api.entity.Companions;
import com.dwinovo.numen.api.entity.NumenPlayer;
import com.dwinovo.numen.api.entity.OwnerHurtWatch;
import com.dwinovo.numen.api.event.NumenEvents;
import com.dwinovo.numen.api.sdk.EntityLabel;
import com.dwinovo.numen.api.skin.SkinDresser;
import com.dwinovo.numen.api.skin.SkinProfile;
import com.dwinovo.numen.api.skin.SkinError;
import com.dwinovo.numen.api.skin.SkinRef;
import com.dwinovo.numen.api.store.StoreException;
import com.dwinovo.numen.api.task.CompanionTickDispatcher;
import com.google.gson.JsonParseException;
import io.github.u2yyy.numenshared.bridge.NumenBrainBridge;
import io.github.u2yyy.numenshared.bridge.SharedLlmMind;
import io.github.u2yyy.numenshared.core.Config;
import io.github.u2yyy.numenshared.core.ConfigLoader;
import io.github.u2yyy.numenshared.core.FishAudioTtsClient;
import io.github.u2yyy.numenshared.core.IdleNudgeScheduler;
import io.github.u2yyy.numenshared.core.InputCoalescer;
import io.github.u2yyy.numenshared.core.OpenAiSttClient;
import io.github.u2yyy.numenshared.core.OpenAiTtsClient;
import io.github.u2yyy.numenshared.core.PartyPrompts;
import io.github.u2yyy.numenshared.core.SentenceSplitter;
import io.github.u2yyy.numenshared.core.SerialTtsEngine.Priority;
import io.github.u2yyy.numenshared.core.WakeKeywordFilter;
import net.minecraft.ReportedException;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Collectors;

import static io.github.u2yyy.numenshared.NumenShared.LOG;
import static io.github.u2yyy.numenshared.core.SharedProtocol.DELIVERED;
import static io.github.u2yyy.numenshared.core.SharedProtocol.NOT_DELIVERED;

final class Party implements AutoCloseable, SharedNetworking.Host {
    private static final String WAITING = "配置已加载，等待召唤";
    private final MinecraftServer server;
    private final Path dir;
    private final Config config;
    private final SharedNetworking network;
    private final OpenAiSttClient stt;
    private final boolean sttEnabled;
    private final Config.Companion settings;
    private final Optional<SkinProfile> skin;
    private final UUID owner;
    private final InputCoalescer input;
    private final WakeKeywordFilter wake;
    private final SharedLlmMind mind;
    private final Map<UUID, OwnerHurtWatch> watches = new HashMap<>();
    private final Set<UUID> arrivals = new HashSet<>();
    private final IdleNudgeScheduler nudges;
    private UUID companionId;
    private NumenBrainBridge brain;
    private final boolean ttsEnabled;
    private SharedNetworking.Speaker voice;
    private long routeGeneration;
    private boolean muted, manualRest;
    private boolean urgentReplyPending;
    private boolean scheduled = true;
    private String skinProblem = "";
    private String offline = WAITING;
    private CompletableFuture<Integer> closingQueries;
    private String cleanupProblem = "";
    private int idle;

    Party(MinecraftServer server, Path dir, ConfigLoader.Loaded loaded, Optional<SkinProfile> skin, SharedNetworking network) {
        this.server = server;
        this.dir = dir;
        this.skin = skin;
        config = loaded.config();
        this.network = network;
        var speech = config.voice().stt();
        var playback = config.voice().tts();
        ttsEnabled = config.voice().enabled() && playback.enabled()
                && (!playback.apiKey().isEmpty() || ConfigLoader.isLoopback(playback.baseUrl()));
        sttEnabled = config.voice().enabled() && speech.enabled() && (!speech.apiKey().isEmpty() || ConfigLoader.isLoopback(speech.baseUrl()));
        stt = new OpenAiSttClient(speech);
        settings = config.companion();
        owner = UUID.nameUUIDFromBytes(settings.ownerNamespace().getBytes(StandardCharsets.UTF_8));
        mind = new SharedLlmMind(loaded);
        input = new InputCoalescer(config.dialogue(), Party::millis, LOG::warn);
        wake = new WakeKeywordFilter(config.voice().wakeKeywords(), config.voice().micWakeWindowMs());
        long base = settings.idleNudgeSeconds() * 1000L;
        nudges = new IdleNudgeScheduler(base, Math.max(base, 180_000L), Party::millis);
    }

    private static long millis() { return System.nanoTime() / 1_000_000; }

    void activate() {
        if (settings.allowedPlayers().isEmpty() && settings.permissionPreset().equals("bypass")) {
            LOG.warn("Every real player can direct {} with bypass permissions. Use allowed_players on public servers.", settings.name());
        }
        if (mind.missingApiKey()) LOG.warn("Shared model is blocked until llm.api_key is set and reloaded.");
        server.getPlayerList().getPlayers().forEach(this::join);
    }

    UUID companionId() { return companionId; }

    private boolean teammate(ServerPlayer p) {
        return NativePartyHost.realPlayer(p)
                && settings.allows(p.getUUID(), p.getGameProfile().getName());
    }

    void join(ServerPlayer p) {
        if (!teammate(p)) return;
        var watch = new OwnerHurtWatch();
        watch.poll(p.getUUID(), p.getHealth(), false, server.getTickCount());
        watches.put(p.getUUID(), watch);
        arrivals.add(p.getUUID());
        if (!manualRest && brain == null) requestSummon();
    }

    void leave(ServerPlayer p) {
        UUID id = p.getUUID();
        input.removeSpeaker(label(p));
        watches.remove(id);
        arrivals.remove(id);
        wake.forget(id);
    }

    void requestSummon() {
        manualRest = false;
        if (brain == null) {
            scheduled = true;
            offline = WAITING;
        }
    }

    // The only summon site. SERVER_STARTED still runs inside other mods' initialization.
    void startTick() {
        if (!scheduled) return;
        scheduled = false;
        try {
            summon();
        } catch (StoreException | UncheckedIOException | SecurityException | JsonParseException | ReportedException
                 | IllegalArgumentException | IllegalStateException | CompletionException | RejectedExecutionException failure) {
            initializationFailed("召唤或存储", failure);
        }
    }

    private void summon() {
        String name = settings.name();
        var existing = server.getPlayerList().getPlayerByName(name);
        if (existing != null && !(existing instanceof NumenPlayer n && n.isOwnedByPlayer(owner))) {
            offline = "初始化失败（名称已占用）";
            LOG.error("Cannot summon {}: name in use", name);
            return;
        }
        boolean kit = settings.giveStarterKit() && CompanionRegistry.get(server).ownedBy(owner).stream()
                .noneMatch(row -> row.getValue().name().equalsIgnoreCase(name));
        var level = server.overworld();
        var spawn = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, level.getSharedSpawnPos());
        var npc = Companions.summon(server, owner, name, level, Vec3.atBottomCenterOf(spawn));
        if (npc.getRemovalReason() == Entity.RemovalReason.UNLOADED_WITH_PLAYER) {
            throw new IllegalStateException("Companion disconnected during summon");
        }
        companionId = npc.getUUID();
        skin.ifPresent(profile -> {
            String ref = SkinRef.of(profile.png(), profile.variant()).toString();
            try {
                SkinDresser.of(server).wear(companionId, ref, profile.value(), profile.signature());
                skinProblem = "";
            } catch (SkinError failure) {
                skinProblem = " | skin.json " + failure.code();
                LOG.error("Shared companion skin rejected by Numen: {}", failure.code());
            }
        });
        if (kit) {
            for (var item : List.of(Items.IRON_SWORD, Items.IRON_PICKAXE, Items.IRON_AXE, Items.IRON_SHOVEL)) {
                npc.addItem(new ItemStack(item));
            }
            npc.addItem(new ItemStack(Items.BREAD, 20));
        }
        if (ttsEnabled) {
            var tts = config.voice().tts();
            double volume = config.voice().volume();
            voice = network.new Speaker(companionId, name, tts, tts.provider().equals("fish_audio")
                    ? new FishAudioTtsClient(tts, volume)::synthesize
                    : new OpenAiTtsClient(tts, volume)::synthesize, Optional.empty());
        }
        brain = new NumenBrainBridge(server, owner, companionId, dir.resolve("numen"), settings, mind,
                this::onTurnStarted, this::onTurnEnded, this::onModelDelta, this::onAssistantReply,
                this::sayQuestion, this::resetSeat);
        idle = 0;
        nudges.reset();
    }

    private void initializationFailed(String stage, RuntimeException failure) {
        LOG.error("Shared companion {} failed during {}", settings.name(), stage, failure);
        // summon() can throw after placeNewPlayer, before returning the NPC's UUID.
        if (companionId == null && server.getPlayerList().getPlayerByName(settings.name()) instanceof NumenPlayer npc
                && owner.equals(npc.getOwnerUuid())) {
            companionId = npc.getUUID();
        }
        rest(false);
        Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
        String reason = cause instanceof StoreException || cause instanceof UncheckedIOException ? "存储读写失败"
                : cause instanceof SecurityException ? "权限不足" : cause.getClass().getSimpleName();
        offline = "初始化失败（" + stage + "，" + reason + "，请查看服务端日志）";
    }

    private void onTurnStarted() {
        input.onTurnStarted();
        if (voice == null) return;
        voice.tts.beginTurn();
        if (!playbackEnabled()) voice.tts.discardTurn();
    }

    private void onTurnEnded() {
        if (voice != null) voice.tts.endTurn();
        urgentReplyPending = false;
        input.onTurnEnded();
    }

    private void resetSeat() {
        interrupted();
        if (voice != null) voice.tts.endTurn();
    }

    void interrupted() {
        routeGeneration++;
        urgentReplyPending = false;
        input.reset();
        if (voice != null) voice.tts.stop();
    }

    void stop() {
        interrupted();
        if (brain != null) brain.abort();
    }

    void mute(boolean value) {
        muted = value;
        if (muted && voice != null) voice.tts.stop();
    }

    void rest(boolean manual) {
        manualRest = manual;
        scheduled = false;
        offline = manual ? "手动休眠" : "休眠";
        arrivals.clear();
        cleanupProblem = "";
        try {
            release();
        } catch (StoreException | UncheckedIOException | SecurityException | ReportedException
                 | IllegalStateException | CompletionException | RejectedExecutionException failure) {
            cleanupProblem = " | 回收失败（" + failure.getClass().getSimpleName() + "）";
            LOG.error("Failed to release shared companion {}", settings.name(), failure);
        }
    }

    private void release() {
        var old = brain;
        brain = null;
        try {
            try {
                interrupted();
                voice = null;
            } finally {
                if (old != null) {
                    closingQueries = old.close();
                    closingQueries.whenComplete((count, failure) -> {
                        if (failure != null) LOG.error("Failed to clear pending shared queries", failure);
                    });
                }
            }
        } finally {
            if (companionId != null) {
                var npc = NumenPlayer.findByUuid(server, companionId);
                if (npc != null && owner.equals(npc.getOwnerUuid())) Companions.dormant(server, npc);
                companionId = null;
            }
        }
    }

    @Override public void close() { rest(true); }

    @Override public boolean playbackEnabled() {
        if (muted || voice == null || brain == null || !brain.ready() || brain.blocked() || mind.missingApiKey()) {
            return false;
        }
        var npc = NumenPlayer.findByUuid(server, companionId);
        return npc != null && npc.isAlive();
    }

    @Override public double audioDistance() { return config.voice().audioDistance(); }

    @Override public boolean allowsVoice(ServerPlayer player) {
        if (!sttEnabled || manualRest || !teammate(player) || mind.missingApiKey()
                || brain == null || !brain.ready() || brain.blocked()) return false;
        var npc = NumenPlayer.findByUuid(server, companionId);
        return npc != null && npc.isAlive();
    }

    @Override public CompletableFuture<String> transcribe(byte[] pcm) {
        return stt.transcribe(pcm);
    }

    @Override public SharedNetworking.VoiceRoute captureRoute(ServerPlayer player) {
        UUID id = companionId;
        long version = routeGeneration;
        return (speaker, text, receipt) -> {
            if (version != routeGeneration || !id.equals(companionId)) {
                receipt.send("", NOT_DELIVERED, "同伴座席已变更，请重新录音");
                return;
            }
            deliver(speaker, text, true, Optional.of(receipt));
        };
    }

    void receive(ServerPlayer p, String raw) {
        String text = raw.strip();
        if (manualRest || text.isEmpty() || !teammate(p) || server.getPlayerList().getPlayer(p.getUUID()) != p) return;
        if (mind.missingApiKey() || brain != null && brain.blocked()) {
            p.sendSystemMessage(Component.literal(settings.name() + " 的模型不可用，指令未接收。请管理员检查模型配置并重载。"));
            return;
        }
        if (brain == null || !brain.ready()) {
            if (brain == null) requestSummon();
            p.sendSystemMessage(Component.literal(settings.name() + " 的座席尚未就绪，指令未接收，请稍后重试。"));
            return;
        }
        deliver(p, text, false, Optional.empty());
    }

    private void deliver(ServerPlayer p, String text, boolean mic, Optional<SharedNetworking.Receipt> receipt) {
        String name = settings.name();
        Runnable accepted = () -> receipt.ifPresent(r -> r.send(name, DELIVERED, ""));
        if (input.interrupt(text, halt -> {
            accepted.run();
            nudges.reset();
            urgentReplyPending = false;
            routeGeneration++;
            if (voice != null) voice.tts.stop();
            if (halt) brain.abort();
        })) return;
        if (!mic && brain.answer(text)) {
            nudges.reset();
            return;
        }
        if (mic && !wake.accept(p.getUUID(), text, watches.size() > 1, millis())) {
            receipt.ifPresent(r -> r.send(name, NOT_DELIVERED, "未说唤醒词，语音未送达"));
            return;
        }
        if (input.add(label(p), text, mic ? InputCoalescer.Source.VOICE : InputCoalescer.Source.CHAT, accepted)) {
            nudges.reset();
        } else {
            String note = "指令过长或待处理队列已满，请缩短内容或稍后重试。";
            receipt.ifPresentOrElse(r -> r.send(name, NOT_DELIVERED, note), () -> p.sendSystemMessage(Component.literal(note)));
        }
    }

    static String label(ServerPlayer p) {
        return EntityLabel.shown(p.getUUID(), p.getGameProfile().getName());
    }

    void tick() {
        var npc = brain == null ? null : NumenPlayer.findByUuid(server, companionId);
        if (brain == null) return;
        if (npc == null || npc.getRemovalReason() == Entity.RemovalReason.UNLOADED_WITH_PLAYER) {
            rest(false);
            offline = "离线，等待队友加入或发言";
            return;
        }
        try {
            brain.tick();
        } catch (StoreException | UncheckedIOException | SecurityException | JsonParseException
                 | IllegalArgumentException | IllegalStateException | CompletionException | RejectedExecutionException failure) {
            initializationFailed("Numen 座席", failure);
            return;
        }
        if (voice != null && npc.isAlive()) voice.tick();
        boolean activeTask = CompanionTickDispatcher.currentTaskFor(companionId) != null || brain.hasBackgroundWork();
        if (watches.isEmpty()) {
            nudges.poll(true, activeTask, false);
            if (settings.dormantAfterTicks() > 0 && ++idle >= settings.dormantAfterTicks()) rest(false);
            return;
        }
        idle = 0;
        if (mind.missingApiKey() || !brain.ready() || brain.blocked()) {
            input.clearPending();
            return;
        }
        if (!npc.isAlive()) {
            nudges.poll(true, activeTask, false);
            return;
        }
        List<ServerPlayer> party = server.getPlayerList().getPlayers().stream()
                .filter(p -> watches.containsKey(p.getUUID())).toList();
        for (var p : party) watch(npc, p);
        input.poll(brain.idle(true)).ifPresent(brain::hear);
        prompt(npc, party, activeTask);
    }

    private void prompt(NumenPlayer npc, List<ServerPlayer> party, boolean activeTask) {
        boolean available = !activeTask && input.state() == InputCoalescer.State.IDLE
                && input.pendingCount() == 0 && brain.idle(false);
        if (available && !arrivals.isEmpty()) {
            String joined = party.stream().filter(p -> arrivals.contains(p.getUUID())).map(Party::label)
                    .collect(Collectors.joining("、"));
            arrivals.clear();
            nudges.reset();
            NumenEvents.emit(npc, EventTypes.WOKE, Map.of(), joined + " 刚上线。适当打个招呼，留守时只回 PASS。", false);
            return;
        }
        var nearby = party.stream().filter(p -> p.isAlive() && p.level() == npc.level()).toList();
        if (nudges.poll(true, activeTask, available && !nearby.isEmpty())) {
            emitIdleNudge(npc, nearby);
        }
    }

    static void emitIdleNudge(NumenPlayer npc, List<ServerPlayer> teammates) {
        String nearby = teammates.stream().map(p -> label(p) + " 距离 " + Math.round(npc.distanceTo(p)) + " 格")
                .collect(Collectors.joining("、"));
        NumenEvents.emit(npc, EventTypes.TIMER, Map.of(), PartyPrompts.idleNudgeBody(nearby), false);
    }

    private void watch(NumenPlayer npc, ServerPlayer p) {
        var watch = watches.get(p.getUUID());
        float hp = p.getHealth();
        var source = p.getLastDamageSource();
        var attacker = source == null ? null : source.getEntity();
        boolean friendly = attacker != null && (attacker == npc || p.isAlliedTo(attacker)
                || attacker instanceof ServerPlayer other && teammate(other));
        boolean inRange = p.isAlive() && p.level() == npc.level() && npc.distanceTo(p) <= settings.teammateAlertRadius();
        boolean alert = inRange && !friendly && (attacker != null || hp <= OwnerHurtWatch.DANGER_HP);
        var verdict = watch.poll(p.getUUID(), hp, alert, server.getTickCount());
        if (verdict == OwnerHurtWatch.Verdict.NONE) return;
        boolean attacked = attacker instanceof LivingEntity;
        boolean urgent = verdict == OwnerHurtWatch.Verdict.DANGER || attacked;
        if (urgent) {
            if (voice != null) voice.tts.stop();
            urgentReplyPending = true;
        }
        if (attacked) npc.vigil().follow(attacker);
        String who = EntityLabel.of(p);
        String by = attacker == null ? "environment" : EntityLabel.of(attacker);
        String health = hp + "/" + p.getMaxHealth();
        var attrs = Map.of("who", who, "by", by, "owner_hp", health, "distance", Float.toString(npc.distanceTo(p)));
        String body = p.getGameProfile().getName() + " (" + who + ") needs help, HP " + health
                + (attacked ? ". Protect them now from " + by + "." : ". Check their safety now.");
        nudges.reset();
        NumenEvents.emit(npc, EventTypes.OWNER_HURT, attrs, body, urgent);
    }

    private Priority replyPriority() {
        return urgentReplyPending ? Priority.URGENT : Priority.NORMAL;
    }

    private void onModelDelta(String delta) {
        if (playbackEnabled() && voice.tts.appendDelta(delta, replyPriority())) urgentReplyPending = false;
    }

    private void onAssistantReply(String raw) {
        broadcastReply(raw);
        if (playbackEnabled()) {
            if (voice.tts.finishTurn(raw, replyPriority())) urgentReplyPending = false;
        } else if (voice != null) {
            voice.tts.endTurn();
        }
    }

    private void sayQuestion(String raw) {
        String text = broadcastReply(raw);
        if (!text.isEmpty() && playbackEnabled()) {
            voice.tts.say(text, replyPriority());
            urgentReplyPending = false;
        }
    }

    private String broadcastReply(String raw) {
        String text = SentenceSplitter.clean(raw, settings.name());
        if (text.isEmpty()) return text;
        int count = Math.min(settings.maxChatReplyChars(), text.codePointCount(0, text.length()));
        String line = text.substring(0, text.offsetByCodePoints(0, count));
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            network.reply(player, companionId, settings.name(), line);
        }
        return text;
    }

    String status() {
        String presence = brain == null ? offline : brain.ready() ? "座席已就绪" : "正在连接座席";
        if (closingQueries != null && closingQueries.isCompletedExceptionally()) presence += " | 上次指令清理失败";
        String mode = playbackEnabled() ? "3D 语音" : sttEnabled ? "TCP 语音输入" : "纯文字";
        String problem = voice == null ? "" : voice.tts.problem();
        return settings.name() + " " + presence + " | " + input.state() + " | 缓冲 " + input.pendingCount()
                + " | " + mode + (muted ? "（静音）" : "")
                + (voice == null ? "" : " | TTS " + voice.tts.pending() + " 句待合成")
                + (problem.isEmpty() ? "" : " | " + problem)
                + (config.voice().enabled() && config.voice().stt().enabled() && !sttEnabled ? " | 缺少 stt.api_key" : "")
                + (config.voice().enabled() && config.voice().tts().enabled() && !ttsEnabled ? " | 缺少 tts.api_key" : "")
                + (mind.missingApiKey() ? " | 模型不可用，缺少 llm.api_key" : brain != null && brain.blocked() ? " | 模型不可用" : "")
                + skinProblem + cleanupProblem;
    }
}

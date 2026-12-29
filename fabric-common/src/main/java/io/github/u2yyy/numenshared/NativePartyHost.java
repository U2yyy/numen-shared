package io.github.u2yyy.numenshared;

import com.dwinovo.numen.api.NumenApi;
import com.dwinovo.numen.api.agent.inbox.EventQueue;
import com.dwinovo.numen.api.agent.llm.QueryMarkup;
import com.dwinovo.numen.api.entity.NumenPlayer;
import com.dwinovo.numen.api.entity.OwnerHurtWatch;
import com.dwinovo.numen.api.sdk.EntityLabel;
import com.dwinovo.numen.api.seat.ServerSeats;
import com.dwinovo.numen.api.task.CompanionTickDispatcher;
import io.github.u2yyy.numenshared.core.CompanionRouter;
import io.github.u2yyy.numenshared.core.Config;
import io.github.u2yyy.numenshared.core.HostDiagnostics;
import io.github.u2yyy.numenshared.core.HostDiagnostics.CompanionInfo;
import io.github.u2yyy.numenshared.core.HostDiagnostics.Snapshot;
import io.github.u2yyy.numenshared.core.IdleNudgeScheduler;
import io.github.u2yyy.numenshared.core.InputCoalescer;
import io.github.u2yyy.numenshared.core.InputCoalescer.Source;
import io.github.u2yyy.numenshared.core.PartyPrompts;
import io.github.u2yyy.numenshared.core.SentenceSplitter;
import io.github.u2yyy.numenshared.core.SerialTtsEngine.Priority;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import static io.github.u2yyy.numenshared.core.SharedProtocol.DELIVERED;
import static io.github.u2yyy.numenshared.core.SharedProtocol.NOT_DELIVERED;

/** Server-thread state for existing R-screen companions. Never owns a body or a seat. */
final class NativePartyHost implements AutoCloseable, SharedNetworking.Host {
    private static final Config DEFAULTS = Config.defaults();
    private static final int STARTUP_REPORT_DELAY_TICKS = 80;
    static final String PARTY_HINT = PartyPrompts.PARTY_HINT;

    private final MinecraftServer server;
    private final NumenApi numen;
    private final HostServices client;
    private final SharedNetworking network;
    private final Map<UUID, CompanionSlot> slots = new LinkedHashMap<>();
    private long routeGeneration;
    private boolean muted;
    private boolean idleNudgeEnabled = true;
    private int unsharedCount;
    private int startupReportAt = -1;
    private boolean startupReported;

    NativePartyHost(MinecraftServer server, NumenApi numen, HostServices client, SharedNetworking network) {
        this.server = server;
        this.numen = numen;
        this.client = client;
        this.network = network;
    }

    void tick() {
        var players = server.getPlayerList();
        for (UUID id : List.copyOf(slots.keySet())) {
            if (players.getPlayer(id) != slots.get(id).npc) remove(id);
        }
        UUID ownerId = server.getSingleplayerProfile().getId();
        unsharedCount = 0;
        for (ServerPlayer player : players.getPlayers()) {
            if (!(player instanceof NumenPlayer npc)) continue;
            UUID id = npc.getUUID();
            if (!ownerId.equals(npc.getOwnerUuid())) {
                remove(id);
                continue;
            }
            ShareMode mode = ShareMode.of(npc);
            if (mode == ShareMode.OFF) unsharedCount++;
            if (mode == ShareMode.OFF || !npc.isAlive()) {
                remove(id);
                continue;
            }
            CompanionSlot slot = slots.computeIfAbsent(id, key -> new CompanionSlot(npc));
            slot.setMode(mode);
        }
        for (CompanionSlot slot : slots.values()) slot.tick();
        if (!startupReported) reportStartup(ownerId);
    }

    private void reportStartup(UUID ownerId) {
        ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
        if (owner == null || (unsharedCount == 0 && slots.values().stream().noneMatch(slot -> ownerId.equals(slot.ownerUuid)))) {
            startupReportAt = -1;
            return;
        }
        int now = server.getTickCount();
        if (startupReportAt == -1) startupReportAt = now + STARTUP_REPORT_DELAY_TICKS;
        if (now < startupReportAt) return;

        var companions = slots.values().stream().filter(slot -> ownerId.equals(slot.ownerUuid))
                .map(CompanionSlot::diagnostics).toList();
        startupReported = true;
        for (String line : HostDiagnostics.startupReport(snapshot(companions))) {
            owner.sendSystemMessage(Component.literal(line));
        }
    }

    private Snapshot snapshot(List<CompanionInfo> companions) {
        return new Snapshot(companions, unsharedCount, client.isSttConfigured(), muted, idleNudgeEnabled);
    }

    void setIdleNudgeEnabled(boolean enabled) {
        idleNudgeEnabled = enabled;
    }

    static boolean realPlayer(ServerPlayer player) {
        return !(player instanceof NumenPlayer) && !(player instanceof FakePlayer);
    }

    void chat(ServerPlayer player, String text) {
        if (!realPlayer(player) || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        String words = text.strip();
        if (words.isEmpty() || slots.isEmpty()) return;
        for (UUID id : CompanionRouter.route(candidates(player, Source.CHAT), words)) {
            deliver(slots.get(id), player, words, Source.CHAT);
        }
    }

    private boolean voiceTarget(CompanionSlot slot) {
        return slot.mode == ShareMode.PARTY_VOICE && slot.npc.isAlive() && client.attached(slot.id)
                && ShareMode.of(slot.npc) == ShareMode.PARTY_VOICE;
    }

    @Override public boolean allowsVoice(ServerPlayer player) {
        return !server.getSingleplayerProfile().getId().equals(player.getUUID())
                && client.isSttConfigured() && slots.values().stream().anyMatch(this::voiceTarget);
    }

    @Override public CompletableFuture<String> transcribe(byte[] pcm) {
        return client.transcribe(pcm);
    }

    @Override public boolean playbackEnabled() {
        return !muted && slots.values().stream().anyMatch(slot -> voiceTarget(slot) && client.voiceBound(slot.id));
    }

    @Override public double audioDistance() { return DEFAULTS.voice().audioDistance(); }

    @Override public SharedNetworking.VoiceRoute captureRoute(ServerPlayer player) {
        var candidates = candidates(player, Source.VOICE);
        var versions = new HashMap<UUID, Long>();
        for (var candidate : candidates) versions.put(candidate.id(), slots.get(candidate.id()).revision);
        return (speaker, text, receipt) -> {
            // Resolve names and distance against the original list BEFORE removing stale seats.
            var targets = CompanionRouter.route(candidates, text);
            var delivered = new ArrayList<String>();
            boolean stale = false;
            for (UUID id : targets) {
                CompanionSlot slot = slots.get(id);
                if (slot == null || slot.revision != versions.get(id) || !voiceTarget(slot)
                        || server.getPlayerList().getPlayer(id) != slot.npc) {
                    stale = true;
                    continue;
                }
                if (deliver(slot, speaker, text, Source.VOICE)) delivered.add(slot.name);
            }
            if (delivered.isEmpty()) {
                receipt.send("", NOT_DELIVERED, stale ? "同伴共享或座席已变更，请重新录音" : "指令过长或同伴队列已满");
            } else {
                receipt.send(String.join("、", delivered), DELIVERED, "");
            }
        };
    }

    private List<CompanionRouter.Companion> candidates(ServerPlayer player, Source source) {
        // R toggles change slot insertion order. Ties follow the online player list.
        var candidates = new ArrayList<CompanionRouter.Companion>();
        UUID ownerId = server.getSingleplayerProfile().getId();
        for (ServerPlayer online : server.getPlayerList().getPlayers()) {
            if (!(online instanceof NumenPlayer npc) || !ownerId.equals(npc.getOwnerUuid())) continue;
            CompanionSlot slot = slots.get(npc.getUUID());
            if (slot == null || slot.npc != npc) continue;
            if (source == Source.VOICE ? !voiceTarget(slot) : !client.attached(slot.id)) continue;
            candidates.add(new CompanionRouter.Companion(slot.id, slot.name,
                    player.level() == npc.level(), player.distanceTo(npc)));
        }
        return candidates;
    }

    private boolean deliver(CompanionSlot slot, ServerPlayer player, String text, Source source) {
        slot.nudge.reset();
        // Match "@Aria stop" too, but preserve the original words for the model.
        String command = slot.address.matcher(text).replaceFirst("");
        return slot.input.interrupt(command, slot::stop) || slot.input.add(Party.label(player), text, source);
    }

    void leave(ServerPlayer player) {
        UUID id = player.getUUID();
        String label = Party.label(player);
        for (CompanionSlot slot : slots.values()) {
            slot.watches.remove(id);
            slot.input.removeSpeaker(label);
        }
    }

    void hurt(UUID id) {
        CompanionSlot slot = slots.get(id);
        if (slot != null) slot.nudge.reset();
    }

    void interrupted(UUID id) {
        CompanionSlot slot = slots.get(id);
        if (slot != null) slot.stop(false);
    }

    void remove(UUID id) {
        CompanionSlot slot = slots.remove(id);
        if (slot == null) return;
        slot.stop(false);
        client.detach(id);
    }

    String command(String action) {
        switch (action) {
            case "reload", "summon", "rest" -> {
                return "当前为局域网原生 R 键模式，请在 R 键面板直接管理伴侣与配置";
            }
            case "stop" -> {
                slots.values().forEach(slot -> slot.stop(true));
            }
            case "mute", "unmute" -> {
                muted = action.equals("mute");
                if (muted) slots.values().forEach(CompanionSlot::stopPlayback);
            }
            case "status" -> { }
            default -> throw new IllegalArgumentException(action);
        }
        var companions = slots.values().stream().map(CompanionSlot::diagnostics).toList();
        return HostDiagnostics.formatStatus(snapshot(companions));
    }

    @Override public void close() {
        for (UUID id : List.copyOf(slots.keySet())) remove(id);
        client.close();
    }

    private final class CompanionSlot {
        private final NumenPlayer npc;
        private final UUID id, ownerUuid;
        private final String name, ownerEntityId;
        private final Pattern address;
        private final InputCoalescer input = new InputCoalescer(DEFAULTS.dialogue(),
                () -> System.nanoTime() / 1_000_000, NumenShared.LOG::warn);
        private final IdleNudgeScheduler nudge = new IdleNudgeScheduler(18_000L, 180_000L,
                () -> System.nanoTime() / 1_000_000);
        private final Map<UUID, OwnerHurtWatch> watches = new HashMap<>();
        private ShareMode mode = ShareMode.OFF;
        private final SharedNetworking.Speaker playback;
        private long revision;
        private boolean urgentReplyPending;
        private boolean nudgePending;

        CompanionSlot(NumenPlayer npc) {
            this.npc = npc;
            id = npc.getUUID();
            ownerUuid = npc.getOwnerUuid();
            name = npc.getGameProfile().getName();
            ownerEntityId = EntityLabel.shown(ownerUuid, "");
            address = Pattern.compile("(?iu)^@?" + Pattern.quote(name) + "[\\p{P}\\p{Z}\\s]+");
            playback = network.new Speaker(id, name, DEFAULTS.voice().tts(),
                    sentence -> client.synthesize(id, sentence), Optional.of(client));
            client.ensureAttached(id, this::onTurnStarted, this::onTurnEnded, this::onModelDelta, this::onAssistantReply,
                    this::resetSeat, this::onOwnerQuery);
        }

        private void resetConversation() {
            revision = ++routeGeneration;
            input.reset();
            urgentReplyPending = false;
            nudgePending = false;
            nudge.reset();
        }

        private void onOwnerQuery(String query) {
            if (input.consumeDelivered(query)) return;
            ServerPlayer owner = server.getPlayerList().getPlayer(ownerUuid);
            if (owner == null) return;
            nudge.reset();
            for (String words : QueryMarkup.queries(query)) input.nativeQuery(Party.label(owner), words);
        }

        private void onTurnStarted() {
            input.onTurnStarted();
            playback.tts.beginTurn();
            if (muted || !voiceTarget(this)) playback.tts.discardTurn();
            // A timer itself starts a turn. Keep its doubled delay if the model just passes.
            if (!nudgePending) nudge.reset();
            nudgePending = false;
        }

        private void onTurnEnded() {
            playback.tts.endTurn();
            urgentReplyPending = false;
            input.onTurnEnded();
        }

        private void resetSeat() {
            stop(false);
            playback.tts.endTurn();
        }

        void setMode(ShareMode next) {
            if (mode == next) return;
            input.clearPending();
            revision = ++routeGeneration;
            stopPlayback();
            mode = next;
            client.manageVoice(id, mode == ShareMode.PARTY_VOICE);
        }

        void stopPlayback() {
            if (mode == ShareMode.PARTY_VOICE) playback.tts.stop();
            else playback.tts.discardTurn();
        }

        void stop(boolean abort) {
            resetConversation();
            stopPlayback();
            if (abort) client.abort(id);
        }

        void tick() {
            if (voiceTarget(this)) playback.tick();
            var sameDimTeammates = new ArrayList<ServerPlayer>();
            var watchedTeammates = new ArrayList<ServerPlayer>();
            int realPlayers = 0;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!realPlayer(player)) continue;
                realPlayers++;
                boolean nearby = player.isAlive() && player.level() == npc.level();
                if (nearby) sameDimTeammates.add(player);
                if (player.getUUID().equals(ownerUuid)) continue;
                if (nearby && npc.distanceTo(player) <= DEFAULTS.companion().teammateAlertRadius()) {
                    watchedTeammates.add(player);
                } else {
                    watches.remove(player.getUUID());
                }
            }
            String partyHint = PartyPrompts.partyHint(realPlayers);
            for (ServerPlayer teammate : watchedTeammates) watch(teammate, partyHint);
            input.poll(client.acceptsInput(id)).ifPresent(batch -> {
                var entry = EventQueue.said(batch.text(), ServerSeats.dayTime(), batch.speakerLabel(), partyHint,
                        System.currentTimeMillis());
                if (ownerEntityId.equals(entry.speakerId())) input.recordDelivered(entry.text());
                ServerSeats.hear(id, entry);
            });
            boolean activeTask = CompanionTickDispatcher.currentTaskFor(id) != null || client.hasBackgroundWork(id);
            boolean available = !activeTask && client.attached(id) && client.isCompletelyIdle(id)
                    && input.state() == InputCoalescer.State.IDLE && input.pendingCount() == 0 && !sameDimTeammates.isEmpty();
            if (nudge.poll(idleNudgeEnabled, activeTask, available)) {
                nudgePending = true;
                Party.emitIdleNudge(npc, sameDimTeammates);
            }
        }

        private void watch(ServerPlayer player, String partyHint) {
            UUID playerId = player.getUUID();
            float hp = player.getHealth();
            var source = player.getLastDamageSource();
            var attacker = source == null ? null : source.getEntity();
            boolean friendly = attacker != null && (attacker == npc || player.isAlliedTo(attacker)
                    || attacker instanceof ServerPlayer other && realPlayer(other));
            boolean alert = !friendly && (attacker != null || hp <= OwnerHurtWatch.DANGER_HP);
            var watch = watches.computeIfAbsent(playerId, key -> new OwnerHurtWatch());
            var verdict = watch.poll(playerId, hp, alert, server.getTickCount());
            if (verdict == OwnerHurtWatch.Verdict.NONE) return;
            boolean attacked = attacker instanceof LivingEntity;
            if (attacked) npc.vigil().follow(attacker);
            boolean urgent = verdict == OwnerHurtWatch.Verdict.DANGER || attacked;
            if (urgent) {
                stopPlayback();
                urgentReplyPending = true;
            }
            String who = EntityLabel.of(player);
            String by = attacker == null ? "environment" : EntityLabel.of(attacker);
            var attrs = Map.of("who", who, "by", by, "teammate_hp", hp + "/" + player.getMaxHealth(),
                    "distance", Float.toString(npc.distanceTo(player)));
            String body = PartyPrompts.teammateHurtBody(Party.label(player), by, attacked, partyHint);
            numen.emit(npc, "teammate_hurt", attrs, body, urgent);
        }

        private Priority replyPriority() {
            return urgentReplyPending ? Priority.URGENT : Priority.NORMAL;
        }

        private void onModelDelta(String delta) {
            if (!muted && voiceTarget(this) && playback.tts.appendDelta(delta, replyPriority())) {
                urgentReplyPending = false;
            }
        }

        private void onAssistantReply(String raw) {
            // Numen omits AssistantMessage for a silent PASS, but a real reply or tool starts fresh.
            nudge.reset();
            // A profile edit can arrive between the last slot scan and this queued reply.
            ShareMode current = ShareMode.of(npc);
            if (current != ShareMode.OFF) {
                String text = SentenceSplitter.clean(raw, name);
                if (!text.isEmpty()) {
                    int count = Math.min(DEFAULTS.companion().maxChatReplyChars(), text.codePointCount(0, text.length()));
                    String line = text.substring(0, text.offsetByCodePoints(0, count));
                    for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                        if (!player.getUUID().equals(ownerUuid)) network.reply(player, id, name, line);
                    }
                }
            }
            if (!muted && voiceTarget(this)) {
                if (playback.tts.finishTurn(raw, replyPriority())) urgentReplyPending = false;
            } else {
                playback.tts.endTurn();
            }
        }

        CompanionInfo diagnostics() {
            return new CompanionInfo(name, mode == ShareMode.PARTY_VOICE, client.attached(id), client.voiceBound(id),
                    input.state(), input.pendingCount(), playback.tts.state(),
                    mode == ShareMode.PARTY_VOICE ? playback.tts.problem() : "");
        }
    }
}

package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.agent.inbox.EventTypes;
import com.dwinovo.numen.api.agent.llm.QueryMarkup;
import com.dwinovo.numen.api.agent.loop.HaltReason;
import com.dwinovo.numen.api.agent.loop.Hold;
import com.dwinovo.numen.api.agent.loop.LoopEvent;
import com.dwinovo.numen.api.client.ClientMachines;
import com.dwinovo.numen.api.client.agent.ClientCompanions;
import com.dwinovo.numen.api.client.agent.ClientLibraries;
import com.dwinovo.numen.api.client.platform.ClientServices;
import com.dwinovo.numen.api.client.seat.ClientSeats;
import com.dwinovo.numen.api.client.stt.SttListener;
import com.dwinovo.numen.api.client.stt.SttProviders;
import com.dwinovo.numen.api.client.voice.SpokenVoice;
import com.dwinovo.numen.api.client.voice.PcmAudio;
import com.dwinovo.numen.api.entity.CompanionSpeech;
import com.dwinovo.numen.api.mind.LibraryDesk;
import com.dwinovo.numen.api.mind.LoopHost;
import com.dwinovo.numen.api.sdk.EntityLabel;
import io.github.u2yyy.numenshared.HostServices;
import io.github.u2yyy.numenshared.core.PcmAudioOps;
import io.github.u2yyy.numenshared.core.SharedProtocol;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One integrated world. Only the client thread touches seats, bindings and the keychain. */
public final class NativeClientBridge implements HostServices {
    private static volatile NativeClientBridge active;
    private final MinecraftServer server;
    private final String ownerId;
    private final Map<UUID, Watch> watches = new ConcurrentHashMap<>();
    private final IdentityHashMap<LoopHost, Boolean> subscribed = new IdentityHashMap<>();
    private UUID voiceLibraryViewer; // client thread only
    private volatile boolean sttConfigured;

    private static final class Watch {
        final Runnable started, ended, seatReset;
        final Consumer<String> delta, reply;
        final Consumer<String> ownerQuery;
        LoopHost host; // client thread only
        volatile boolean acceptsInput, completelyIdle, backgroundWork, attached, voiceBound, managed;
        volatile int generation;
        int readyGeneration; // server thread only
        boolean stopping; // server thread only

        Watch(Runnable started, Runnable ended, Consumer<String> delta, Consumer<String> reply, Runnable seatReset,
              Consumer<String> ownerQuery) {
            this.started = started;
            this.ended = ended;
            this.delta = delta;
            this.reply = reply;
            this.seatReset = seatReset;
            this.ownerQuery = ownerQuery;
        }

        boolean attached() { return attached && generation == readyGeneration; }
    }

    public NativeClientBridge(MinecraftServer server) {
        this.server = server;
        ownerId = EntityLabel.shown(server.getSingleplayerProfile().getId(), "");
        active = this;
    }

    public static void registerTicks() {
        ClientTickEvents.END_CLIENT_TICK.register(game -> {
            NativeClientBridge bridge = active;
            if (bridge != null && game.getSingleplayerServer() == bridge.server) bridge.tick();
        });
    }

    public void ensureAttached(UUID id, Runnable started, Runnable ended, Consumer<String> delta, Consumer<String> reply,
                               Runnable seatReset, Consumer<String> ownerQuery) {
        watches.put(id, new Watch(started, ended, delta, reply, seatReset, ownerQuery));
    }

    public void detach(UUID id) { watches.remove(id); }

    private void tick() {
        UUID viewer = ClientCompanions.viewer();
        if (viewer == null || !ClientCompanions.served()) {
            voiceLibraryViewer = null;
        } else if (!viewer.equals(voiceLibraryViewer)) {
            voiceLibraryViewer = viewer;
            ClientCompanions.library().ask(LibraryDesk.VOICE);
        }
        var opt = SttProviders.byId(ClientServices.STT.getSttProvider());
        String key = ClientMachines.get().keychain().get(opt.keyService());
        sttConfigured = !opt.backend().needsKey() || (key != null && !key.isBlank());
        watches.forEach((id, watch) -> {
            LoopHost host = ClientSeats.brain(id);
            if (host != watch.host) {
                watch.attached = false;
                int generation = ++watch.generation;
                watch.host = host;
                // Do not publish a usable replacement until the server has dropped the old batch.
                server.execute(() -> {
                    if (watches.get(id) != watch || watch.generation != generation) return;
                    watch.seatReset.run();
                    watch.readyGeneration = generation;
                });
                if (host != null && subscribed.put(host, Boolean.TRUE) == null) {
                    host.subscribe(event -> event(id, host, event));
                    host.inbox().addWakeListener(() -> incoming(id, host));
                }
            }
            watch.acceptsInput = host != null && acceptsInput(host);
            watch.completelyIdle = host != null && completelyIdle(host);
            watch.backgroundWork = host != null && host.status().backgroundWork();
            watch.voiceBound = host != null && resolveVoice(id) != null;
            watch.attached = host != null;
        });
    }

    private static boolean acceptsInput(LoopHost host) {
        var status = host.status();
        Hold hold = status.hold();
        return status.phase() == null && host.settled() && host.questions().pending() == null
                && (hold == null || hold.releasedBy(Hold.Release.OWNER_SPOKE));
    }

    private static boolean completelyIdle(LoopHost host) {
        var status = host.status();
        return !status.busy() && host.settled() && host.questions().pending() == null && status.hold() == null;
    }

    // accept() appends before notifying. A query can leave queuedPreview before the next client tick.
    private void incoming(UUID id, LoopHost host) {
        Watch watch = watches.get(id);
        if (watch == null || watch.host != host || ClientSeats.brain(id) != host) return;
        var entries = host.inbox().entries();
        if (entries.isEmpty()) return; // An external driver can drain the queue on wake.
        var entry = entries.get(entries.size() - 1);
        if (EventTypes.QUERY.equals(entry.type())
                && ownerId.equals(entry.speakerId()) && !QueryMarkup.scheduled(entry.text())) {
            forward(id, watch, () -> watch.ownerQuery.accept(entry.text()));
        }
    }

    private void event(UUID id, LoopHost host, LoopEvent event) {
        // OFF and respawn can reuse a host. Only dispose() retires its subscription.
        if (event instanceof LoopEvent.Halted halted && halted.reason() == HaltReason.DISPOSE) {
            subscribed.remove(host);
        }
        Watch watch = watches.get(id);
        if (watch == null || watch.host != host || ClientSeats.brain(id) != host) return;
        if (event instanceof LoopEvent.TurnStarted) {
            watch.acceptsInput = false;
            watch.completelyIdle = false;
            forward(id, watch, watch.started);
        } else if (event instanceof LoopEvent.AssistantMessage message) {
            String raw = message.turn().content();
            forward(id, watch, () -> watch.reply.accept(raw));
        } else if (event instanceof LoopEvent.ModelDelta delta && !delta.content().isEmpty()) {
            forward(id, watch, () -> watch.delta.accept(delta.content()));
        } else if (event instanceof LoopEvent.Halted) {
            forward(id, watch, watch.seatReset);
        } else if (event instanceof LoopEvent.RunEnded || event instanceof LoopEvent.TurnFailed
                || event instanceof LoopEvent.HoldChanged change && change.hold() == Hold.BLOCKED) {
            forward(id, watch, watch.ended);
        }
    }

    private void forward(UUID id, Watch watch, Runnable task) {
        int generation = watch.generation;
        server.execute(() -> {
            if (watches.get(id) == watch && watch.generation == generation && !watch.stopping) task.run();
        });
    }

    public boolean acceptsInput(UUID id) {
        Watch watch = watches.get(id);
        return watch.attached() && watch.acceptsInput && !watch.stopping;
    }

    public boolean isCompletelyIdle(UUID id) {
        Watch watch = watches.get(id);
        return watch.attached() && watch.completelyIdle && !watch.stopping;
    }

    public boolean hasBackgroundWork(UUID id) { return watches.get(id).backgroundWork; }
    public boolean attached(UUID id) { return watches.get(id).attached(); }
    public boolean voiceBound(UUID id) { return watches.get(id).voiceBound; }
    public boolean isSttConfigured() { return sttConfigured; }

    public void manageVoice(UUID id, boolean managed) { watches.get(id).managed = managed; }

    public static boolean managesVoice(UUID id) {
        var bridge = active;
        if (bridge == null || Minecraft.getInstance().getSingleplayerServer() != bridge.server) return false;
        Watch watch = bridge.watches.get(id);
        return watch != null && watch.managed && watch.host != null && watch.host == ClientSeats.brain(id);
    }

    public void play(UUID id, int generation, int clipSeq, byte[] pcm) {
        Watch watch = watches.get(id);
        int seat = watch.generation;
        Minecraft.getInstance().execute(() -> {
            if (active == this && watches.get(id) == watch && watch.generation == seat && managesVoice(id)) {
                SharedVoicePlayer.INSTANCE.local(id, generation, clipSeq, new PcmAudio(SharedProtocol.SAMPLE_RATE, pcm));
            }
        });
    }

    public void stopPlayback(UUID id, int generation) {
        Minecraft.getInstance().execute(() -> {
            if (active == this) SharedVoicePlayer.INSTANCE.stop(id, generation);
        });
    }

    static void speaking(UUID id, boolean speaking) {
        var bridge = active;
        if (bridge == null || Minecraft.getInstance().getSingleplayerServer() != bridge.server) return;
        bridge.server.execute(() -> {
            if (active != bridge) return;
            Watch watch = bridge.watches.get(id);
            if (!speaking || watch != null && watch.managed && watch.attached()) {
                CompanionSpeech.setSpeaking(id, speaking);
            }
        });
    }

    public void abort(UUID id) {
        Watch watch = watches.get(id);
        if (watch.stopping) return;
        watch.stopping = true;
        Minecraft.getInstance().execute(() -> {
            if (watches.get(id) != watch) return;
            LoopHost host = ClientSeats.brain(id);
            if (host != null) host.abort();
            server.execute(() -> watch.stopping = false);
        });
    }

    public CompletableFuture<String> transcribe(byte[] pcm16k) {
        var result = new CompletableFuture<String>();
        CompletableFuture.supplyAsync(() -> {
            if (active != this) throw new IllegalStateException("world closed");
            var backend = SttProviders.fromConfig(ClientServices.STT);
            if (backend == null) throw new IllegalStateException("未在 R 键配置语音输入");
            return backend;
        }, Minecraft.getInstance()).thenAcceptAsync(backend -> {
            if (result.isDone()) return;
            var session = backend.open(new SttListener() {
                @Override public void onFinal(String text) { result.complete(text); }
                @Override public void onError(Throwable error) { result.completeExceptionally(error); }
            });
            result.whenComplete((text, error) -> {
                if (error != null) session.cancel();
            });
            session.feed(pcm16k);
            session.finish();
        }).whenComplete((done, error) -> {
            if (error != null) result.completeExceptionally(error);
        });
        return result.orTimeout(20, TimeUnit.SECONDS);
    }

    private static SpokenVoice resolveVoice(UUID id) {
        if (ClientCompanions.served() && ClientLibraries.voices().isEmpty()) {
            ClientCompanions.library().ask(LibraryDesk.VOICE);
        }
        return SpokenVoice.of(id);
    }

    public CompletableFuture<byte[]> synthesize(UUID id, String sentence) {
        Watch watch = watches.get(id);
        int generation = watch.generation;
        var result = new CompletableFuture<byte[]>();
        CompletableFuture.supplyAsync(() -> {
            if (active != this || watches.get(id) != watch || watch.generation != generation || !managesVoice(id)) {
                throw new IllegalStateException("Shared seat changed");
            }
            SpokenVoice voice = resolveVoice(id);
            if (voice == null) throw new IllegalStateException("Voice unavailable");
            return voice;
        }, Minecraft.getInstance()).thenComposeAsync(voice -> {
            if (result.isCancelled()) return CompletableFuture.<byte[]>failedFuture(new java.util.concurrent.CancellationException());
            var request = voice.createBackend().synthesize(sentence);
            result.whenComplete((pcm, failure) -> {
                if (failure != null) request.cancel(true);
            });
            return request.thenApplyAsync(wav -> PcmAudioOps.decode24k(wav, voice.volume()));
        }).whenComplete((pcm, failure) -> {
            if (failure != null) result.completeExceptionally(failure);
            else result.complete(pcm);
        });
        return result;
    }

    @Override public void close() {
        active = null;
        watches.clear();
        Minecraft.getInstance().execute(() -> voiceLibraryViewer = null);
    }
}

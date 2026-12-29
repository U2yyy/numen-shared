package io.github.u2yyy.numenshared.bridge;

import com.dwinovo.numen.api.NumenIo;
import com.dwinovo.numen.api.agent.inbox.EventQueue;
import com.dwinovo.numen.api.agent.inbox.EventTypes;
import com.dwinovo.numen.api.agent.loop.Hold;
import com.dwinovo.numen.api.agent.loop.LoopEvent;
import com.dwinovo.numen.api.agent.tool.Asking;
import com.dwinovo.numen.api.agent.tool.NumenTool;
import com.dwinovo.numen.api.agent.tool.Questions;
import com.dwinovo.numen.api.agent.tool.ToolBook;
import com.dwinovo.numen.api.agent.tool.ToolRegistry;
import com.dwinovo.numen.api.database.WorldDatabase;
import com.dwinovo.numen.api.db.Database;
import com.dwinovo.numen.api.entity.NumenPlayer;
import com.dwinovo.numen.api.home.Home;
import com.dwinovo.numen.api.library.Library;
import com.dwinovo.numen.api.library.Switches;
import com.dwinovo.numen.api.mind.ClientBrains;
import com.dwinovo.numen.api.mind.ClientMachine;
import com.dwinovo.numen.api.mind.LoopHost;
import com.dwinovo.numen.api.mind.Mount;
import com.dwinovo.numen.api.mind.Slot;
import com.dwinovo.numen.api.owner.Presence;
import com.dwinovo.numen.api.permission.PermissionStore;
import com.dwinovo.numen.api.platform.Services;
import com.dwinovo.numen.api.records.QueueBook;
import com.dwinovo.numen.api.seat.SeatPipe;
import com.dwinovo.numen.api.seat.ServerSeats;
import com.dwinovo.numen.api.store.Io;
import com.dwinovo.numen.api.store.StoreException;
import com.dwinovo.numen.permission.Preset;
import com.google.gson.JsonParseException;
import io.github.u2yyy.numenshared.core.Config;
import io.github.u2yyy.numenshared.core.InputCoalescer;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class NumenBrainBridge {
    private static final Logger LOG = LoggerFactory.getLogger("numen_shared");
    private static final ToolBook TOOLS = new ToolBook() {
        @Override public List<NumenTool> all() { return ToolRegistry.all(); }
        @Override public NumenTool resolve(String name) { return ToolRegistry.resolve(name); }
    };

    private final UUID owner;
    private final UUID companion;
    private final Consumer<String> delta, reply, question;
    private final Runnable onTurnStarted;
    private final Runnable onTurnEnded;
    private final Runnable seatReset;
    private final SeatPipe pipe;
    private final ClientBrains brains;
    private final Database database;
    private CompletableFuture<Integer> clearing;
    private RuntimeException seatFailure;
    private int seatGeneration;
    private boolean closed;

    public NumenBrainBridge(MinecraftServer server, UUID owner, UUID companion, Path root, Config.Companion config,
                            SharedLlmMind mind, Runnable onTurnStarted, Runnable onTurnEnded,
                            Consumer<String> delta, Consumer<String> reply, Consumer<String> question, Runnable seatReset) {
        this.owner = owner;
        this.companion = companion;
        this.delta = delta;
        this.reply = reply;
        this.question = question;
        this.onTurnStarted = onTurnStarted;
        this.onTurnEnded = onTurnEnded;
        this.seatReset = seatReset;
        Io io = Io.direct(error -> { throw error; });
        var libraries = ClientMachine.libraries(new Home(root, io), Switches.inMemory());
        var skills = libraries.library(Mount.SKILLS.kind()).active().stream().map(Library.Entry::id).toList();
        PermissionStore.of(server, owner).preset(companion, Preset.byWord(config.permissionPreset()));
        database = WorldDatabase.of(server);
        Executor main = task -> server.execute(() -> runSeatTask(task));
        boolean initialized = false;
        try {
            if (!Presence.reported(owner, Presence.PROTOCOL) || !Presence.ready(owner, Set.of())) {
                throw new IllegalStateException("Numen rejected virtual owner");
            }
            pipe = ServerSeats.pipe(owner, server::execute, NumenIo.executor());
            brains = new ClientBrains(pipe.client(), main, id -> {
                Home home = new Home(root.resolve("companions").resolve(id.toString()), io);
                return new LoopHost(new LoopHost.Parts(id, owner, home, main, pipe.client(), mind, TOOLS,
                        () -> false, config::initiative, mind::persona, libraries::library,
                        player -> NumenPlayer.playerName(server, player), Services.platform().modVersion("numen")));
            });
            brains.onBrainChanged((id, host) -> {
                if (closed) return;
                int generation = ++seatGeneration;
                seatReset.run();
                if (host == null) return;
                // ClientBrains now owns the host, even if persisting its bindings fails.
                host.mount(Mount.SKILLS, skills);
                host.bind(Slot.PERSONA, SharedLlmMind.PERSONA);
                host.bind(Slot.PROVIDER, SharedLlmMind.PROVIDER);
                host.questions().onAsked(asking -> {
                    if (!closed && brains.get(id) == host) announce(asking);
                });
                host.subscribe(event -> forward(server, generation, event));
            });
            clearing = discardQueries(database, companion);
            initialized = true;
        } finally {
            if (!initialized) disconnect();
        }
    }

    private void forward(MinecraftServer server, int generation, LoopEvent event) {
        Runnable delivery = () -> runSeatTask(() -> {
            if (generation == seatGeneration) event(event);
        });
        // LoopHost already marshals model callbacks to the server. Preserve their ordering with tick events.
        if (server.isSameThread()) delivery.run();
        else server.execute(delivery);
    }

    // hear() submits a database write before the event reaches the host's inbox. Use the same
    // serial lane to cover that gap, including a previous shutdown before the mirror caught up.
    static CompletableFuture<Integer> discardQueries(Database database, UUID companion) {
        String who = companion.toString();
        return database.write(tx -> {
            var queries = QueueBook.all(tx, who).stream().filter(row -> EventTypes.QUERY.equals(row.type()))
                    .map(QueueBook.Entry::seq).toList();
            return QueueBook.remove(tx, who, queries);
        });
    }

    private void runSeatTask(Runnable task) {
        if (closed || seatFailure != null) return;
        try {
            task.run();
        } catch (StoreException | UncheckedIOException | SecurityException | JsonParseException
                 | IllegalArgumentException | IllegalStateException | CompletionException | RejectedExecutionException failure) {
            seatFailure = failure;
        }
    }

    private void event(LoopEvent event) {
        if (event instanceof LoopEvent.TurnStarted) onTurnStarted.run();
        else if (event instanceof LoopEvent.RunEnded) onTurnEnded.run();
        else if (event instanceof LoopEvent.Halted) seatReset.run();
        else if (event instanceof LoopEvent.ModelDelta part && !part.content().isEmpty()) delta.accept(part.content());
        else if (event instanceof LoopEvent.AssistantMessage message) reply.accept(message.turn().content());
        else if (event instanceof LoopEvent.TurnFailed failure) {
            onTurnEnded.run();
            LOG.error("Numen turn failed: {}", failure.cause().code());
        } else if (event instanceof LoopEvent.HoldChanged hold && hold.hold() == Hold.BLOCKED) {
            LOG.error("Shared model blocked: {}", hold.cause().code());
            onTurnEnded.run();
        }
    }

    public void tick() {
        if (clearing != null) {
            if (!clearing.isDone()) return;
            clearing.join(); // Already completed. Never open the seat after a failed cleanup.
            clearing = null;
            brains.sit(Set.of(companion));
        }
        if (seatFailure != null) throw seatFailure;
        if (brains.get(companion) == null) throw new IllegalStateException("Numen seat open failed");
        brains.tick();
    }

    public boolean ready() {
        var host = brains.get(companion);
        return seatFailure == null && host != null && ServerSeats.occupied(companion)
                && host.status().hold() != Hold.AWAY;
    }

    public boolean blocked() {
        var host = brains.get(companion);
        return host != null && host.status().hold() == Hold.BLOCKED;
    }

    public boolean idle(boolean playerInput) {
        var host = brains.get(companion);
        if (host == null || host.questions().pending() != null) return false;
        var status = host.status();
        Hold hold = status.hold();
        return (playerInput ? status.phase() == null : !status.busy()) && host.settled()
                && (hold == null || playerInput && hold.releasedBy(Hold.Release.OWNER_SPOKE));
    }

    public boolean hasBackgroundWork() {
        var host = brains.get(companion);
        return host != null && host.status().backgroundWork();
    }

    public void hear(InputCoalescer.CoalescedBatch batch) {
        ServerSeats.hear(companion, EventQueue.said(batch.text(), ServerSeats.dayTime(), batch.speakerLabel(),
                null, System.currentTimeMillis()));
    }

    public void abort() {
        var host = brains.get(companion);
        if (host != null) host.abort();
    }

    public boolean answer(String text) {
        var host = brains.get(companion);
        if (host == null) return false;
        var question = host.questions().pending();
        if (question == null) return false;
        question.other(text);
        question.submit();
        if (question.open()) announce(question);
        return true;
    }

    private void announce(Asking asking) {
        var step = asking.current();
        String choices = step.options().stream().map(Questions.Option::label).collect(Collectors.joining(" / "));
        question.accept(step.question() + (choices.isEmpty() ? "" : "（" + choices + "）"));
    }

    /** Stops the seat synchronously. The returned future completes after the last queue write. */
    public CompletableFuture<Integer> close() {
        if (closed) return clearing;
        closed = true;
        try {
            // OWNER_STOP consumes interruptible entries. DISPOSE / DISCONNECT alone retain them.
            abort();
        } finally {
            try {
                disconnect();
            } finally {
                clearing = discardQueries(database, companion);
            }
        }
        return clearing;
    }

    private void disconnect() {
        closed = true;
        try {
            if (brains != null) brains.leave();
        } finally {
            try {
                if (pipe != null) pipe.disconnect();
            } finally {
                Presence.left(owner);
            }
        }
    }
}

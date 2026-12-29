package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.client.NumenKeys;
import com.dwinovo.numen.api.client.chat.ChatLines;
import com.dwinovo.numen.api.client.hud.SpeechBubbles;
import com.dwinovo.numen.api.client.hud.TalkHint;
import com.dwinovo.numen.api.client.platform.ClientServices;
import com.dwinovo.numen.api.client.stt.MicrophoneManager;
import com.dwinovo.numen.api.client.stt.VoiceInputController;
import com.mojang.blaze3d.platform.InputConstants;
import io.github.u2yyy.numenshared.NumenShared;
import io.github.u2yyy.numenshared.SharedPackets.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import org.lwjgl.glfw.GLFW;

import java.util.Arrays;

import static io.github.u2yyy.numenshared.core.SharedProtocol.*;

public final class SharedVoiceClient implements ClientModInitializer {
    private KeyMapping key;
    private HelloS2C hello;
    private boolean answered, wasDown, capturing;
    private int sequence;
    private Take active;
    private SharedVoiceHud hud;

    @Override public void onInitializeClient() {
        if (!NumenShared.installHostServices(NativeClientBridge::new)) return;
        NativeClientBridge.registerTicks();
        key = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.numen_shared.push_to_talk",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, "key.categories.numen_shared"));
        ClientNetwork.register(this);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, game) -> game.execute(() -> {
            if (game.getConnection() == null || game.getConnection() == handler) disconnect();
        }));
    }

    private void disconnect() {
        clear();
        SharedVoicePlayer.INSTANCE.clear();
        hello = null;
        answered = false;
        sequence = 0;
        wasDown = false;
        SpeechBubbles.clear();
        TalkHint.flash("", 0);
    }

    private void clear() {
        if (active != null) active.stop();
        active = null;
        hud = null;
        // MicrophoneManager.stop() resets isRecording immediately. The device is still
        // closing until the capture thread calls onDone/onFailed, even across a reconnect.
    }

    private static boolean uploadChannels() {
        return ClientPlayNetworking.canSend(Channel.START.id) && ClientPlayNetworking.canSend(Channel.CHUNK.id)
                && ClientPlayNetworking.canSend(Channel.END.id);
    }

    private void answer() {
        if (hello != null && !answered && ClientPlayNetworking.canSend(Channel.HELLO_C2S.id)) {
            ClientNetwork.send(new HelloC2S(PROTOCOL_VERSION, true, true));
            answered = true;
        }
    }

    void receive(Packet packet) {
        if (packet instanceof HelloS2C update) {
            if (hello != null && hello.sessionId() != update.sessionId()) {
                clear();
                sequence = 0;
                answered = false;
                SharedVoicePlayer.INSTANCE.clear();
            }
            if (hello != null && hello.voicePlaybackEnabled() && !update.voicePlaybackEnabled()) {
                SharedVoicePlayer.INSTANCE.clear();
            }
            hello = update;
            answer(); // REGISTER can arrive after Hello. tick() retries once the server advertises C2S.
            if (active != null && (!update.voiceInputAllowed() || update.protocolVersion() != PROTOCOL_VERSION)) {
                clear();
                hint("disabled");
            }
        } else if (answered && hello.protocolVersion() == PROTOCOL_VERSION) {
            if (packet instanceof Audio audio && hello.voicePlaybackEnabled()) {
                SharedVoicePlayer.INSTANCE.receive(audio);
            } else if (packet instanceof TranscriptS2C transcript) {
                if (active == null || transcript.utteranceId() != active.id) return;
                active.stop();
                active = null;
                if (transcript.status() == DELIVERED) {
                    hud.sent(transcript.text());
                    ChatLines.owner(transcript.companionName(), transcript.text(), true);
                } else {
                    hud = null;
                    if (transcript.status() == NOT_DELIVERED && !transcript.text().isEmpty()) {
                        String name = transcript.companionName();
                        ChatLines.owner(name.isEmpty() ? I18n.get("numen_shared.voice.shared") : name, transcript.text(), true);
                    }
                    TalkHint.flash(transcript.note(), 3000);
                }
            } else if (packet instanceof CompanionReplyS2C reply) {
                ChatLines.companion(reply.companionName(), reply.text());
                SpeechBubbles.say(reply.companionId(), reply.text());
            }
        }
    }

    private static void hint(String reason) {
        TalkHint.flash(I18n.get("numen_shared.voice." + reason), 3000);
    }

    private void tick(Minecraft game) {
        SharedVoicePlayer.INSTANCE.tick(game);
        if (game.player == null) return;
        answer();
        if (hud != null && hud.expired()) hud = null;
        boolean down = key.isDown() && game.screen == null;
        if (down && !wasDown) press(game);
        wasDown = down;
        if (active == null) return;
        if (!uploadChannels()) {
            clear();
            hint("unavailable");
        } else if (!down || Util.getMillis() >= active.deadline) {
            active.stop();
        }
    }

    private void press(Minecraft game) {
        if (game.getSingleplayerServer() != null) {
            TalkHint.flash(I18n.get("numen_shared.voice.host", NumenKeys.QUICK_VOICE.getTranslatedKeyMessage().getString()), 3000);
        } else if (!answered || hello.protocolVersion() != PROTOCOL_VERSION || !uploadChannels()) {
            hint("unavailable");
        } else if (!hello.voiceInputAllowed()) {
            hint("disabled");
        } else if (capturing || active != null || VoiceInputController.isActive()) {
            // Numen checks both its native STT session and MicrophoneManager.isRecording().
            hint("busy");
        } else {
            Take take = new Take(hello.sessionId(), ++sequence);
            if (!MicrophoneManager.start(ClientServices.STT.getSttMicrophone(),
                    pcm -> game.execute(() -> take.chunk(pcm)),
                    outcome -> game.execute(() -> take.finish(outcome == MicrophoneManager.Outcome.SILENT ? "silent" : "")),
                    () -> game.execute(() -> take.finish("failed")))) {
                hint("busy");
                return;
            }
            capturing = true;
            active = take;
            hud = new SharedVoiceHud(game.player.getUUID());
            ClientNetwork.send(new VoiceStartC2S(take.session, take.id));
        }
    }

    void render(GuiGraphics graphics) {
        if (hud != null) hud.render(graphics);
    }

    private final class Take {
        final int session, id;
        final long deadline = Util.getMillis() + 15_000;
        int seq, bytes;
        boolean stopped;

        Take(int session, int id) {
            this.session = session;
            this.id = id;
        }

        void stop() {
            if (stopped) return;
            stopped = true;
            if (capturing) MicrophoneManager.stop();
            hud.working();
        }

        void chunk(byte[] pcm) {
            // A read already in progress at release belongs to this take and precedes onDone.
            if (active != this || bytes == MAX_RECORDING_BYTES || !uploadChannels()) return;
            int n = Math.min(pcm.length, MAX_RECORDING_BYTES - bytes);
            ClientNetwork.send(new VoiceChunkC2S(session, id, seq++, n == pcm.length ? pcm : Arrays.copyOf(pcm, n)));
            bytes += n;
            if (bytes == MAX_RECORDING_BYTES) stop();
        }

        void finish(String problem) {
            capturing = false;
            if (active != this) return;
            stop();
            if (!uploadChannels()) {
                clear();
                hint("unavailable");
                return;
            }
            ClientNetwork.send(new VoiceEndC2S(session, id, !problem.isEmpty()));
            if (!problem.isEmpty()) {
                clear();
                hint(problem);
            }
        }
    }
}

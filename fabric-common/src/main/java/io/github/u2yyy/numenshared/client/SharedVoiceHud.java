package io.github.u2yyy.numenshared.client;

import com.dwinovo.numen.api.client.agent.KnownSkins;
import com.dwinovo.numen.api.client.data.ClientPrefs;
import com.dwinovo.numen.api.client.hud.WorldPlace;
import com.dwinovo.numen.api.client.screen.UiTheme;
import com.dwinovo.numen.api.client.skin.PlayerFace;
import com.dwinovo.numen.api.client.stt.MicrophoneManager;
import com.dwinovo.numen.api.client.ui.PanelPalette;
import com.dwinovo.numen.api.client.ui.frame.Frame;
import com.dwinovo.numen.api.client.ui.mc.McDrawSurface;
import com.dwinovo.numen.api.client.ui.mc.NumenSpace;
import com.dwinovo.numen.api.client.ui.part.Avatar;
import com.dwinovo.numen.api.client.ui.part.TalkPill;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.List;
import java.util.UUID;

final class SharedVoiceHud {
    private final Frame frame = new Frame(ClientPrefs::motion);
    private final TalkPill pill = new TalkPill();
    private final Avatar.Model avatar;
    private final long started = Util.getMillis();
    private TalkPill.Stage stage = TalkPill.Stage.LISTENING;
    private long duration, hideAt;
    private String heard = "";

    SharedVoiceHud(UUID speaker) {
        avatar = new Avatar.Model(List.of(PlayerFace.of(KnownSkins.of(speaker))), false, true, false, false,
                Avatar.Dot.NONE);
    }

    void working() {
        duration = Util.getMillis() - started;
        stage = TalkPill.Stage.WORKING;
    }

    void sent(String text) {
        heard = text;
        stage = TalkPill.Stage.SENT;
        hideAt = Util.getMillis() + 900;
    }

    boolean expired() { return stage == TalkPill.Stage.SENT && Util.getMillis() >= hideAt; }

    void render(GuiGraphics graphics) {
        Minecraft game = Minecraft.getInstance();
        if (game.options.hideGui || game.screen != null) return;
        boolean listening = stage == TalkPill.Stage.LISTENING;
        var model = new TalkPill.Model("numen_shared", avatar, stage, listening ? MicrophoneManager.level() : 0f,
                heard, listening ? Util.getMillis() - started : duration);
        NumenSpace space = NumenSpace.now();
        space.enter(graphics);
        try {
            frame.begin(new McDrawSurface(graphics, game.font),
                    PanelPalette.of(UiTheme.current().isDark(), PanelPalette.DEFAULT_ACCENT), System.currentTimeMillis());
            WorldPlace at = WorldPlace.in(space);
            pill.render(frame, model, at.cx(), at.bottom());
        } finally {
            space.exit(graphics);
        }
    }
}

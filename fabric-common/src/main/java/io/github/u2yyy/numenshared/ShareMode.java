package io.github.u2yyy.numenshared;

import com.dwinovo.numen.api.entity.CompanionOption;
import com.dwinovo.numen.api.entity.CompanionOptions;
import com.dwinovo.numen.api.entity.NumenPlayer;

import java.util.List;

enum ShareMode {
    OFF, PARTY_TEXT, PARTY_VOICE;

    static final String OPTION_ID = "numen_shared.share_mode";
    static final CompanionOption OPTION = new CompanionOption(
            OPTION_ID, "numen_shared.option.share_mode", "users",
            List.of(new CompanionOption.Choice("off", "numen_shared.option.share_mode.off"),
                    new CompanionOption.Choice("party_text", "numen_shared.option.share_mode.party_text"),
                    new CompanionOption.Choice("party_voice", "numen_shared.option.share_mode.party_voice")),
            "off");

    static ShareMode of(NumenPlayer npc) {
        String choice = CompanionOptions.choice(npc, OPTION_ID);
        return switch (choice) {
            case "off" -> OFF;
            case "party_text" -> PARTY_TEXT;
            case "party_voice" -> PARTY_VOICE;
            default -> throw new IllegalStateException("Unknown share mode: " + choice);
        };
    }
}

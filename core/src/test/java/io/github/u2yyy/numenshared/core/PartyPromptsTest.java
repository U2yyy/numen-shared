package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PartyPromptsTest {
    @Test void partyHintOnlyAppliesWhenAtLeastTwoRealPlayersAreOnline() {
        assertEquals("[Shared Party Mode] 按实际说话者区分队友，谁说话就接谁。"
                + "平时直接接话，只有需要叫人或区分对象时才用游戏昵称。"
                + "实体 ID 仅供 Lua 定位目标，聊天和语音中不要说出 player@ 标识或 UUID。", PartyPrompts.PARTY_HINT);
        assertNull(PartyPrompts.partyHint(0));
        assertNull(PartyPrompts.partyHint(1));
        assertEquals(PartyPrompts.PARTY_HINT, PartyPrompts.partyHint(2));
        assertEquals(PartyPrompts.PARTY_HINT, PartyPrompts.partyHint(3));
    }

    @Test void teammateHurtBodyAppendsPartyHintOnlyWhenProvided() {
        String solo = PartyPrompts.teammateHurtBody("player@111111 (Alice)", "zombie@222222", true, null);
        assertEquals("Teammate player@111111 (Alice) is hurt. Protect them from zombie@222222.", solo);
        assertFalse(solo.contains(PartyPrompts.PARTY_HINT));

        String party = PartyPrompts.teammateHurtBody("player@111111 (Alice)", "environment", false,
                PartyPrompts.PARTY_HINT);
        assertEquals("Teammate player@111111 (Alice) is hurt. Check their safety and help them.\n"
                + PartyPrompts.PARTY_HINT, party);
    }

    @Test void idleNudgeBodyOmitsRepeatedNicknameRule() {
        String body = PartyPrompts.idleNudgeBody("player@111111 (Alice) 距离 3 格");
        assertEquals("同维度在线队友有 player@111111 (Alice) 距离 3 格。可以主动跟上或顺手帮队友做事。若队友明确要求原地待命或无需行动，只回复 PASS。",
                body);
        assertFalse(body.contains("只用游戏昵称"));
        assertFalse(body.contains("UUID"));
    }
}

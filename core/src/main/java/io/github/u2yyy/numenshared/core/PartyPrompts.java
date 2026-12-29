package io.github.u2yyy.numenshared.core;

/** Prompt snippets shared by the Fabric hosts so wording and player-count gating stay testable in pure JVM. */
public final class PartyPrompts {
    public static final String PARTY_HINT = "[Shared Party Mode] 按实际说话者区分队友，谁说话就接谁。"
            + "平时直接接话，只有需要叫人或区分对象时才用游戏昵称。"
            + "实体 ID 仅供 Lua 定位目标，聊天和语音中不要说出 player@ 标识或 UUID。";

    private PartyPrompts() {}

    public static String partyHint(int realPlayersOnline) {
        return realPlayersOnline >= 2 ? PARTY_HINT : null;
    }

    public static String teammateHurtBody(String teammateLabel, String attackerLabel, boolean attacked, String partyHint) {
        String body = "Teammate " + teammateLabel + " is hurt. "
                + (attacked ? "Protect them from " + attackerLabel + "." : "Check their safety and help them.");
        return partyHint == null ? body : body + "\n" + partyHint;
    }

    public static String idleNudgeBody(String nearby) {
        return "同维度在线队友有 " + nearby + "。可以主动跟上或顺手帮队友做事。若队友明确要求原地待命或无需行动，只回复 PASS。";
    }
}

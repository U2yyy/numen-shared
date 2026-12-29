package io.github.u2yyy.numenshared.bridge;

import com.dwinovo.numen.api.agent.catalog.ThinkingLevel;
import com.dwinovo.numen.api.agent.catalog.ThinkingTable;
import com.dwinovo.numen.api.agent.http.CancelToken;
import com.dwinovo.numen.api.agent.llm.EndpointResolver;
import com.dwinovo.numen.api.agent.llm.LlmEndpoint;
import com.dwinovo.numen.api.agent.llm.NumenLlmClient;
import com.dwinovo.numen.api.agent.loop.Cause;
import com.dwinovo.numen.api.agent.loop.ModelOutcome;
import com.dwinovo.numen.api.agent.loop.ModelPort;
import com.dwinovo.numen.api.agent.loop.ModelRequest;
import com.dwinovo.numen.api.agent.provider.ChatCompat;
import com.dwinovo.numen.api.agent.provider.ModelSpec;
import com.dwinovo.numen.api.agent.provider.RequestOptions;
import com.dwinovo.numen.api.library.EntryId;
import com.dwinovo.numen.api.mind.Mind;
import io.github.u2yyy.numenshared.core.ConfigLoader;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public final class SharedLlmMind implements Mind {
    static final EntryId PROVIDER = EntryId.mine("shared");
    static final EntryId PERSONA = EntryId.mine("party");
    private static final String GUIDE = """

            ## 多人联机 Lua 速查
            虚拟 owner 没有玩家实体，不要调用 minecraft.owner() 或无参跟随。
            从 query 的 from、多人正文的 [player@abcdef (名字)] 或 owner_hurt 的 who 取出真实的 player@六位短码。
            聊天和语音回复中只用队友的游戏昵称称呼，绝不念出或写出 player@xxxxxx 或 UUID。实体 ID 只用于 Lua 工具参数。
            名字、括号和 party 都不是实体 ID。多人请求按发言者分别处理，下面的 id 请替换为实际字符串。
            用 minecraft.entities("player") 看附近队友，用 minecraft.entity(id) 查看同维度实体。
            跟随用 minecraft.follow(id, {distance=3, seconds=60})。队友要求留守时停止跟随。
            受伤时先看 who 和 by，只对明确的敌人用 minecraft.attack(id)，不要攻击队友或 environment。
            可用 minecraft.entities("hostile", {radius=16}) 检查附近敌人，必要时 minecraft.clear_hostiles(16)。
            用 minecraft.self() 确认自身状况。空闲且无需行动时只回复 PASS。
            """;
    private final String persona;
    private final LlmEndpoint endpoint;
    private final boolean missingApiKey;

    public SharedLlmMind(ConfigLoader.Loaded settings) {
        var llm = settings.config().llm();
        missingApiKey = llm.missingApiKey();
        persona = settings.persona() + (settings.config().companion().includePartyGuide() ? GUIDE : "");
        ThinkingLevel level = switch (llm.reasoningEffort()) {
            case "auto" -> ThinkingLevel.AUTO;
            case "none" -> ThinkingLevel.OFF;
            case "minimal", "low" -> ThinkingLevel.LOW;
            case "medium" -> ThinkingLevel.MEDIUM;
            case "high" -> ThinkingLevel.HIGH;
            case "xhigh", "max" -> ThinkingLevel.MAX;
            default -> throw new IllegalArgumentException("Invalid llm.reasoning_effort");
        };
        var table = level == ThinkingLevel.AUTO ? ThinkingTable.AUTO_ONLY
                : new ThinkingTable(List.of(ThinkingLevel.AUTO, level), Map.of(level, llm.reasoningEffort()), false, false, 0, 0);
        var chat = new ChatCompat(ChatCompat.ThinkingFormat.OPENAI, ChatCompat.MaxTokensField.MAX_TOKENS,
                false, true, false);
        var options = new RequestOptions(null, llm.maxTokens() == null ? 0 : llm.maxTokens(), level);
        int window = llm.contextWindow();
        endpoint = new LlmEndpoint(PROVIDER.toString(), llm.baseUrl().replaceFirst("/+$", ""), Map.of(),
                llm.apiKey(), "", new ModelSpec(llm.model(), table, true, false), window, chat, options,
                Math.min(EndpointResolver.DEFAULT_RESERVE_TOKENS, window / 3),
                Math.min(EndpointResolver.DEFAULT_KEEP_RECENT_TOKENS, window / 3));
    }

    String persona(EntryId id) { return persona; }

    public boolean missingApiKey() {
        return missingApiKey;
    }

    @Override public Cause unavailable(EntryId provider) {
        return missingApiKey() ? Cause.of(Cause.NO_KEY, "llm.api_key") : null;
    }

    @Override public LlmEndpoint endpoint(EntryId provider) { return endpoint; }

    @Override public void ask(EntryId provider, UUID companion, ModelRequest request, CancelToken cancel,
                              Consumer<ModelPort.Delta> delta, Consumer<ModelOutcome> done) {
        if (cancel.isCancelled()) return;
        CompletableFuture<NumenLlmClient.ChatResult> response;
        try {
            response = NumenLlmClient.forEndpoint(endpoint).chatStreaming(request.messages(), request.pictures(),
                    request.tools(), request.systemPrompt(), companion.toString(), cancel, part -> {
                        if (!cancel.isCancelled()) delta.accept(new ModelPort.Delta(part.content(), part.reasoning()));
                    });
        } catch (RuntimeException failure) {
            done.accept(new ModelOutcome.Failed(Cause.fromError(failure)));
            return;
        }
        response.whenComplete((answer, error) -> {
            if (cancel.isCancelled()) return;
            if (error != null) done.accept(new ModelOutcome.Failed(Cause.fromError(error)));
            else done.accept(new ModelOutcome.Answered(answer.turn(), answer.usage()));
        });
    }
}

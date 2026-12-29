package io.github.u2yyy.numenshared.client.mixin;

import com.dwinovo.numen.api.client.voice.SpokenVoice;
import io.github.u2yyy.numenshared.client.NativeClientBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.UUID;

@Mixin(targets = "com.dwinovo.numen.api.client.agent.TurnPresenter", remap = false)
abstract class TurnPresenterMixin {
    // A silent streaming turn also takes the unprompted readAloud path on commit.
    @Redirect(method = {"beginTurn(Z)V", "readAloud(Ljava/lang/String;)V"},
            at = @At(value = "INVOKE", target = "Lcom/dwinovo/numen/api/client/voice/SpokenVoice;of(Ljava/util/UUID;)Lcom/dwinovo/numen/api/client/voice/SpokenVoice;"),
            require = 2, allow = 2)
    private SpokenVoice numenShared$selectVoice(UUID companion) {
        return NativeClientBridge.managesVoice(companion) ? null : SpokenVoice.of(companion);
    }
}

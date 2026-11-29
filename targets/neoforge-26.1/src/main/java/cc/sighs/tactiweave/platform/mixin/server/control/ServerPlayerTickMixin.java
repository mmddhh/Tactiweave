package cc.sighs.tactiweave.platform.mixin.server.control;

import cc.sighs.tactiweave.platform.server.runtime.ActorLifecycleHooks;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** ServerPlayer#doTick runs from the connection, outside EntityTickEvent.Pre. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerTickMixin {
    @Inject(method = "doTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Player;tick()V", shift = At.Shift.AFTER))
    private void tactiweave$observeActorStep(CallbackInfo callback) {
        var player = (ServerPlayer) (Object) this;
        ActorLifecycleHooks.simulated(player);
    }
}

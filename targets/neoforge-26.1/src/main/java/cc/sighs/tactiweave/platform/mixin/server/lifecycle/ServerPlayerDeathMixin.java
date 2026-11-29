package cc.sighs.tactiweave.platform.mixin.server.lifecycle;

import cc.sighs.tactiweave.platform.server.runtime.ActorLifecycleHooks;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The loader's cancellable death event precedes this confirmed ServerPlayer death boundary. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerDeathMixin {
    @Inject(method = "die", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;markClientUnloadedAfterDeath()V",
        shift = At.Shift.AFTER))
    private void tactiweave$confirmPlayerDeath(DamageSource source, CallbackInfo callback) {
        var player = (ServerPlayer) (Object) this;
        ActorLifecycleHooks.playerDeathCompleted(player);
    }
}

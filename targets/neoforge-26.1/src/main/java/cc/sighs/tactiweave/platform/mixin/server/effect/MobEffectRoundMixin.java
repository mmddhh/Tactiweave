package cc.sighs.tactiweave.platform.mixin.server.effect;

import cc.sighs.tactiweave.platform.server.effect.vanilla.EffectTimerAccess;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MobEffectInstance.class)
public abstract class MobEffectRoundMixin implements EffectTimerAccess {
    @Shadow private int duration;
    @Shadow private MobEffectInstance hiddenEffect;
    @Unique private boolean tactiweave$suppressLifecycle;
    public void tactiweave$suppressLifecycle(boolean value) { tactiweave$suppressLifecycle=value; }
    @Unique private final UUID tactiweave$instance = UUID.randomUUID();
    public UUID tactiweave$timerInstance() { return tactiweave$instance; }
    public MobEffectInstance tactiweave$hiddenEffect() { return hiddenEffect; }
    public void tactiweave$duration(int ticks) { duration = ticks; }
    @Invoker("downgradeToHiddenEffect") public abstract boolean tactiweave$promoteHidden();
    @Inject(method="onMobHurt", at=@At("HEAD"), cancellable=true)
    private void tactiweave$hurt(ServerLevel level, LivingEntity owner, net.minecraft.world.damagesource.DamageSource source,
            float damage, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (tactiweave$suppressLifecycle || cc.sighs.tactiweave.platform.server.runtime.VanillaEffectHooks.suppressSpecial(owner, (MobEffectInstance)(Object)this)) {
            tactiweave$suppressLifecycle=true; ci.cancel();
        }
    }
    @Inject(method="onMobRemoved", at=@At("HEAD"), cancellable=true)
    private void tactiweave$removed(ServerLevel level, LivingEntity owner, net.minecraft.world.entity.Entity.RemovalReason reason,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (tactiweave$suppressLifecycle || cc.sighs.tactiweave.platform.server.runtime.VanillaEffectHooks.suppressSpecial(owner, (MobEffectInstance)(Object)this)) {
            tactiweave$suppressLifecycle=true; ci.cancel();
        }
    }
    @Inject(method={"onEffectStarted", "onEffectAdded"}, at=@At("HEAD"), cancellable=true)
    private void tactiweave$started(LivingEntity owner, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (tactiweave$suppressLifecycle || cc.sighs.tactiweave.platform.server.runtime.VanillaEffectHooks.suppressSpecial(owner, (MobEffectInstance)(Object)this)) {
            tactiweave$suppressLifecycle=true; ci.cancel();
        }
    }
    @Inject(method="tickServer", at=@At("HEAD"), cancellable=true)
    private void tactiweave$ownerClock(ServerLevel level, LivingEntity owner, Runnable update, CallbackInfoReturnable<Boolean> ci) {
        if (cc.sighs.tactiweave.platform.server.runtime.VanillaEffectHooks.holdEffect(owner, (MobEffectInstance)(Object)this)) ci.setReturnValue(true);
    }
}

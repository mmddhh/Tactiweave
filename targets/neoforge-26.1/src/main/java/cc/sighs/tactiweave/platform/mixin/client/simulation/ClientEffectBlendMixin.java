package cc.sighs.tactiweave.platform.mixin.client.simulation;

import cc.sighs.tactiweave.platform.client.presentation.HeldEffectPresentation;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MobEffectInstance.class)
public abstract class ClientEffectBlendMixin implements HeldEffectPresentation {
    @Shadow public abstract void tickClient();
    @Unique private boolean tactiweave$holdDuration;
    public void tactiweave$tickBlend() {
        tactiweave$holdDuration = true;
        try { tickClient(); } finally { tactiweave$holdDuration = false; }
    }
    @ModifyExpressionValue(method = "tickClient", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/effect/MobEffectInstance;hasRemainingDuration()Z"))
    private boolean tactiweave$duration(boolean active) { return active && !tactiweave$holdDuration; }
}

package cc.sighs.tactiweave.platform.mixin.server.effect;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(targets={"net.minecraft.world.effect.RegenerationMobEffect", "net.minecraft.world.effect.HealOrHarmMobEffect"})
public abstract class RegenerationRoundMixin {
    @Redirect(method="applyEffectTick", at=@At(value="INVOKE", target="Lnet/minecraft/world/entity/LivingEntity;heal(F)V"))
    private void tactiweave$periodicHeal(LivingEntity target, float amount) { cc.sighs.tactiweave.platform.server.runtime.VanillaEffectHooks.heal(target, amount); }
}

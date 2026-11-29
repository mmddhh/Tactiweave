package cc.sighs.tactiweave.platform.mixin.server.effect;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.PoisonMobEffect;
import net.minecraft.world.effect.WitherMobEffect;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(targets={"net.minecraft.world.effect.PoisonMobEffect", "net.minecraft.world.effect.WitherMobEffect", "net.minecraft.world.effect.HealOrHarmMobEffect"})
public abstract class PeriodicDamageRoundMixin {
    @Redirect(method="applyEffectTick", at=@At(value="INVOKE", target="Lnet/minecraft/world/entity/LivingEntity;hurtServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean tactiweave$periodicDamage(LivingEntity target, ServerLevel level, DamageSource source, float amount) {
        return cc.sighs.tactiweave.platform.server.runtime.VanillaEffectHooks.hurt(level, target, source, amount);
    }
}

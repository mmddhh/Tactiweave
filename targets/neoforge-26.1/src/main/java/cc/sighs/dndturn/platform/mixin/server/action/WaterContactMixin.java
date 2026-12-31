package cc.sighs.dndturn.platform.mixin.server.action;

import cc.sighs.dndturn.platform.server.runtime.ProjectileImpactHooks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(AbstractThrownPotion.class)
public abstract class WaterContactMixin {
    @Redirect(method = "onHitAsWater", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;hurtServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean dndturn$water(LivingEntity victim, ServerLevel level, DamageSource source, float amount) {
        return ProjectileImpactHooks.waterContact(level, victim, source, amount);
    }
}

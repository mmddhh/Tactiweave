package cc.sighs.tactiweave.platform.server.entity;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;

public final class MinecraftProjectiles {
    public static boolean supported(Entity entity) {
        return entity instanceof ThrownEgg || entity instanceof ThrownExperienceBottle
            || entity instanceof ThrownSplashPotion || entity instanceof net.minecraft.world.entity.projectile.FishingHook;
    }
    private static final java.util.Map<String, Class<? extends Entity>> abilities = new java.util.HashMap<>();
    private static boolean frozen;
    public static synchronized void register(String ability, Class<? extends Entity> type) {
        cc.sighs.tactiweave.domain.fact.FactKey.requireId(ability);
        if (frozen || abilities.size() >= 128 || abilities.putIfAbsent(ability, type) != null)
            throw new IllegalStateException("projectile ability registration closed or duplicate");
    }
    public static synchronized void freeze() { frozen = true; }

    public static boolean matches(Entity entity, ActionIntent invocation) {
        var type = invocation == null ? null : abilities.get(invocation.behaviorId());
        return type != null && supported(entity) && type.isInstance(entity);
    }
    public static boolean inert(BlockState state) {
        return state.getFluidState().isEmpty();
    }
    public static double arrowBaseDamage(net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow) {
        return ((cc.sighs.tactiweave.platform.mixin.server.damage.ArrowDamageAccessor) arrow).tactiweave$getBaseDamage();
    }

}

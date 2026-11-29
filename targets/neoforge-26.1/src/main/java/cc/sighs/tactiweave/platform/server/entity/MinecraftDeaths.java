package cc.sighs.tactiweave.platform.server.entity;
import net.minecraft.world.entity.LivingEntity;
/** Fixed-version committed-death observation. */
public final class MinecraftDeaths {
    private MinecraftDeaths() {}

    public static boolean deathCommitted(LivingEntity actor) {
        return ((cc.sighs.tactiweave.platform.mixin.server.lifecycle.LivingEntityDeathAccessor) actor).tactiweave$isDead();
    }
}

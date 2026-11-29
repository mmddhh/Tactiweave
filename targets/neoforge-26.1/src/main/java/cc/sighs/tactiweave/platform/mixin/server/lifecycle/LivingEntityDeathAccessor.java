package cc.sighs.tactiweave.platform.mixin.server.lifecycle;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LivingEntity.class)
public interface LivingEntityDeathAccessor {
    @Accessor("dead") boolean tactiweave$isDead();
}

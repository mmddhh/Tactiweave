package cc.sighs.tactiweave.platform.mixin.server.action;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntity.class)
public interface TacticalUseTickAccessor {
    @Invoker("updatingUsingItem") void tactiweave$tickUsingItem();
}

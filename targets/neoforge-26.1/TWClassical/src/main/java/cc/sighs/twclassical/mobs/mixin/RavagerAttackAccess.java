package cc.sighs.twclassical.mobs.mixin;

import net.minecraft.world.entity.monster.Ravager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Presentation-only access to the vanilla ravager attack animation tick. */
@Mixin(Ravager.class)
public interface RavagerAttackAccess {
    @Accessor("attackTick")
    void tactiweave$attackTick(int value);
}

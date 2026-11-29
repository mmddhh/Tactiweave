package cc.sighs.twclassical.mobs.mixin;

import net.minecraft.world.entity.monster.Creeper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Fixed .84 bridge; execution and field ownership remain in the Creeper adapter. */
@Mixin(Creeper.class)
public interface CreeperEffectAccess {
    @Accessor("swell") int tactiweave$swell();
    @Accessor("swell") void tactiweave$swell(int value);
    @Accessor("oldSwell") void tactiweave$oldSwell(int value);
    @Accessor("maxSwell") int tactiweave$maxSwell();
    @Accessor("explosionRadius") int tactiweave$explosionRadius();
    @Invoker("explodeCreeper") void tactiweave$explode();
}

package cc.sighs.twclassical.mobs.mixin;

import net.minecraft.world.entity.monster.illager.SpellcasterIllager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Presentation-only access to the vanilla illager spell casting tick. */
@Mixin(SpellcasterIllager.class)
public interface SpellcasterCastingAccess {
    @Accessor("spellCastingTickCount")
    void tactiweave$spellCastingTick(int value);
}

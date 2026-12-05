package cc.sighs.tactiweave.platform.mixin.client.presentation;

import cc.sighs.tactiweave.platform.client.presentation.PrimedCreeperState;
import net.minecraft.client.renderer.entity.state.CreeperRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Carries the "tactical fuse is primed" flag from the entity to the creeper renderer. */
@Mixin(CreeperRenderState.class)
public abstract class CreeperRenderStateMixin implements PrimedCreeperState {
    @Unique private boolean tactiweave$primed;

    public void tactiweave$primed(boolean value) { tactiweave$primed = value; }
    public boolean tactiweave$primed() { return tactiweave$primed; }
}

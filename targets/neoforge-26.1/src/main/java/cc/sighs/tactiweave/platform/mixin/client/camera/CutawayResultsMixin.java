package cc.sighs.tactiweave.platform.mixin.client.camera;

import cc.sighs.tactiweave.platform.client.camera.CutawayStampAccess;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SectionCompiler.Results.class)
public abstract class CutawayResultsMixin implements CutawayStampAccess {
    @Unique private Stamp tactiweave$stamp;
    @Override public Stamp tactiweave$cutawayStamp() { return tactiweave$stamp; }
    @Override public void tactiweave$cutawayStamp(Stamp stamp) { tactiweave$stamp = stamp; }
}

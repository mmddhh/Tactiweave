package cc.sighs.tactiweave.platform.mixin.client.camera;

import cc.sighs.tactiweave.platform.client.camera.CutawayStampAccess;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
public abstract class CutawayMeshMixin implements CutawayStampAccess {
    @Unique private Stamp tactiweave$stamp;
    @Override public Stamp tactiweave$cutawayStamp() { return tactiweave$stamp; }
    @Override public void tactiweave$cutawayStamp(Stamp stamp) { tactiweave$stamp = stamp; }
    @Inject(method = "<init>", at = @At("RETURN"))
    private void tactiweave$stamp(TranslucencyPointOfView view, SectionCompiler.Results results, CallbackInfo ci) {
        tactiweave$stamp = ((CutawayStampAccess)(Object)results).tactiweave$cutawayStamp();
    }
}

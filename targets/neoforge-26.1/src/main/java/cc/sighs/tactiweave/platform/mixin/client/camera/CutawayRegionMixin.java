package cc.sighs.tactiweave.platform.mixin.client.camera;

import cc.sighs.tactiweave.platform.client.camera.CutawayStampAccess;
import cc.sighs.tactiweave.platform.client.camera.TerrainCutaway;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only the renderer's captured region sees air; ClientLevel and section copies stay intact. */
@Mixin(RenderSectionRegion.class)
public abstract class CutawayRegionMixin implements CutawayStampAccess {
    @Shadow @Final private int minSectionX;
    @Shadow @Final private int minSectionY;
    @Shadow @Final private int minSectionZ;
    @Unique private Stamp tactiweave$stamp;
    @Override public Stamp tactiweave$cutawayStamp() { return tactiweave$stamp; }
    @Override public void tactiweave$cutawayStamp(Stamp stamp) { tactiweave$stamp = stamp; }
    @Inject(method = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;III[Lnet/minecraft/client/renderer/chunk/SectionCopy;Lit/unimi/dsi/fastutil/longs/Long2ObjectFunction;)V", at = @At("RETURN"))
    private void tactiweave$capture(CallbackInfo ci) {
        tactiweave$stamp = TerrainCutaway.capture(minSectionX + 1, minSectionY + 1, minSectionZ + 1);
    }
    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void tactiweave$block(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        if (tactiweave$stamp.mask().hides(pos)) cir.setReturnValue(Blocks.AIR.defaultBlockState());
    }
    @Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
    private void tactiweave$fluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        if (tactiweave$stamp.mask().hides(pos)) cir.setReturnValue(Blocks.AIR.defaultBlockState().getFluidState());
    }
    @Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true)
    private void tactiweave$blockEntity(BlockPos pos, CallbackInfoReturnable<BlockEntity> cir) {
        if (tactiweave$stamp.mask().hides(pos)) cir.setReturnValue(null);
    }
}

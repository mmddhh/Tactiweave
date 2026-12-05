package cc.sighs.tactiweave.platform.mixin.client.presentation;

import cc.sighs.tactiweave.platform.client.presentation.PrimedCreeperState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.CreeperRenderer;
import net.minecraft.client.renderer.entity.state.CreeperRenderState;
import net.minecraft.world.entity.monster.Creeper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Tactical fuses last several rounds, but the vanilla white flash follows a single native swell ramp.
 * While the synced swell direction says "primed", flash on the world clock instead of the frozen
 * client body clock, so the warning keeps playing between rounds.
 */
@Mixin(CreeperRenderer.class)
public abstract class CreeperRendererMixin {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void tactiweave$primed(Creeper entity, CreeperRenderState state, float partialTicks, CallbackInfo ci) {
        ((PrimedCreeperState) state).tactiweave$primed(entity.getSwellDir() > 0 && !entity.isRemoved());
    }

    @Inject(method = "getWhiteOverlayProgress", at = @At("RETURN"), cancellable = true)
    private void tactiweave$flash(CreeperRenderState state, CallbackInfoReturnable<Float> cir) {
        if (!((PrimedCreeperState) state).tactiweave$primed()) return;
        var level = Minecraft.getInstance().level;
        long tick = level == null ? 0L : level.getGameTime();
        cir.setReturnValue((tick / 5L) % 2L == 0L ? 1.0F : 0.0F);
    }
}

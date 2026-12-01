package cc.sighs.tactiweave.platform.mixin.client.camera;

import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import cc.sighs.tactiweave.platform.client.input.ClientControl;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Minecraft.class)
public abstract class ClientAmbientSamplingMixin {
    @Redirect(method = "tick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/multiplayer/ClientLevel;animateTick(III)V"))
    private void tactiweave$sampleCamera(ClientLevel level, int x, int y, int z) {
        if (ClientControl.active() && ClientControl.position() != null) {
            BlockPos center = BlockPos.containing(ClientControl.position());
            if (LoadedChunks.contains(level, center)) { x = center.getX(); y = center.getY(); z = center.getZ(); }
        }
        // Replace the center of the existing call, never add a second sampling pass.
        level.animateTick(x, y, z);
    }
}

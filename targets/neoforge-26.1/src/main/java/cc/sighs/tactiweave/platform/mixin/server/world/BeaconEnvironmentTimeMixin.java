package cc.sighs.tactiweave.platform.mixin.server.world;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(BeaconBlockEntity.class)
public abstract class BeaconEnvironmentTimeMixin {
    @Redirect(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getGameTime()J"))
    private static long tactiweave$period(Level receiver, Level level, BlockPos pos, BlockState state, BeaconBlockEntity beacon) {
        return cc.sighs.tactiweave.platform.server.runtime.WorldSimulationHooks.environmentTimeAt(level, pos);
    }
}

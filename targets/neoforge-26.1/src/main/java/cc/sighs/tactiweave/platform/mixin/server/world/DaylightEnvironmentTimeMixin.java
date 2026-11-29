package cc.sighs.tactiweave.platform.mixin.server.world;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.entity.DaylightDetectorBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Only the sampling cadence is local. .84 sky brightness and sun angle remain live world facts. */
@Mixin(DaylightDetectorBlock.class)
public abstract class DaylightEnvironmentTimeMixin {
    @Redirect(method = "tickEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getGameTime()J"))
    private static long tactiweave$cadence(Level receiver, Level level, BlockPos pos, BlockState state,
                                       DaylightDetectorBlockEntity detector) {
        return cc.sighs.tactiweave.platform.server.runtime.WorldSimulationHooks.environmentTimeAt(level, pos);
    }
}

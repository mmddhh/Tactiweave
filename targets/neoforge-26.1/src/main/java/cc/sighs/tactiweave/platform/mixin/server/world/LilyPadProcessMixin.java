package cc.sighs.tactiweave.platform.mixin.server.world;

import cc.sighs.tactiweave.platform.server.control.SimulationPolicy;
import cc.sighs.tactiweave.platform.server.runtime.AuthorityProjection;
import cc.sighs.tactiweave.platform.server.control.EnvironmentProcesses;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LilyPadBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Re-evaluate live boat contact on vanilla body updates; never replay a historical collision. */
@Mixin(LilyPadBlock.class)
public abstract class LilyPadProcessMixin {
    @Redirect(method = "entityInside", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;)Z"))
    private boolean tactiweave$currentContact(Level level, BlockPos pos, boolean drops, Entity boat) {
        return (!(level instanceof ServerLevel serverLevel)
            || SimulationPolicy.process(EnvironmentProcesses.policy(false, EnvironmentProcesses.Channel.LILY_PAD_CONTACT), AuthorityProjection.block(serverLevel, pos)).allowed())
            && level.destroyBlock(pos, drops, boat);
    }
}

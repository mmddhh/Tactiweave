package cc.sighs.tactiweave.platform.mixin.server.world;

import cc.sighs.tactiweave.platform.server.world.ConduitTimeAccess;
import cc.sighs.tactiweave.platform.server.runtime.WorldSimulationHooks;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ConduitBlockEntity.class)
public abstract class ConduitEnvironmentTimeMixin implements ConduitTimeAccess {
    @Shadow private long nextAmbientSoundActivation;
    @Unique private UUID tactiweave$domain;
    @Unique private long tactiweave$lastTime;

    @Override public void tactiweave$rebaseAmbient(long worldTime, long projectedTime, UUID domain) {
        if (!Objects.equals(domain, tactiweave$domain)) {
            long priorTime = tactiweave$domain == null ? worldTime : tactiweave$lastTime;
            nextAmbientSoundActivation = projectedTime + Math.max(0, nextAmbientSoundActivation - priorTime);
        }
        tactiweave$domain = domain;
        tactiweave$lastTime = projectedTime;
    }
    @Redirect(method = "serverTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getGameTime()J"))
    private static long tactiweave$period(Level receiver, Level level, BlockPos pos, BlockState state, ConduitBlockEntity conduit) {
        long projected = cc.sighs.tactiweave.platform.server.runtime.WorldSimulationHooks.environmentTimeAt(level, pos);
        UUID domain = WorldSimulationHooks.domainAt(level, pos);
        ((ConduitTimeAccess) conduit).tactiweave$rebaseAmbient(level.getGameTime(), projected, domain);
        return projected;
    }
}

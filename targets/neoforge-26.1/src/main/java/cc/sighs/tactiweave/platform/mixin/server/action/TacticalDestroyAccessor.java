package cc.sighs.tactiweave.platform.mixin.server.action;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ServerPlayerGameMode.class)
public interface TacticalDestroyAccessor {
    @Accessor("isDestroyingBlock") boolean tactiweave$destroying();
    @Accessor("destroyPos") BlockPos tactiweave$destroyPos();
    @Accessor("gameTicks") int tactiweave$gameTicks();
    @Accessor("destroyProgressStart") int tactiweave$destroyStart();
    @Accessor("hasDelayedDestroy") void tactiweave$clearDelayed(boolean value);
}

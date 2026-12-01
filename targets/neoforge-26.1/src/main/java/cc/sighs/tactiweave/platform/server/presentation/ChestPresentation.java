package cc.sighs.tactiweave.platform.server.presentation;

import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import cc.sighs.tactiweave.platform.server.control.SimulationPolicy;
import cc.sighs.tactiweave.platform.server.runtime.AuthorityProjection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

/** Audited normal chest lid signal; trapped/modded chests and simulation events stay queued. */
public final class ChestPresentation {
    private ChestPresentation() {}
    public static boolean accepts(ServerLevel level, BlockPos pos, Block block, int event) {
        return event == 1 && block == Blocks.CHEST && LoadedChunks.contains(level, pos)
            && level.getBlockState(pos).is(Blocks.CHEST)
            && level.getBlockEntity(pos) != null && level.getBlockEntity(pos) instanceof ChestBlockEntity
            && SimulationPolicy.needsMaintenanceSignal(AuthorityProjection.block(level, pos));
    }
    public static void send(ServerLevel level, BlockPos pos, Block block, int count) {
        level.getServer().getPlayerList().broadcast(null, pos.getX(), pos.getY(), pos.getZ(), 64,
            level.dimension(), new ClientboundBlockEventPacket(pos, block, 1, count));
    }
}

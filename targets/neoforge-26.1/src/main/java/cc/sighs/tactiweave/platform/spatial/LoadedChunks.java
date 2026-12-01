package cc.sighs.tactiweave.platform.spatial;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;

/** Chunk presence checks that never request a chunk load. */
public final class LoadedChunks {
    private LoadedChunks() {}

    public static boolean contains(Level level, BlockPos pos) {
        return level.getChunkSource().hasChunk(SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getZ()));
    }

    public static boolean covers(Level level, BlockPos min, BlockPos max) {
        if (max.getY() < level.getMinY() || min.getY() > level.getMaxY()) return false;
        int maxX = SectionPos.blockToSectionCoord(max.getX());
        int maxZ = SectionPos.blockToSectionCoord(max.getZ());
        int minZ = SectionPos.blockToSectionCoord(min.getZ());
        for (int x = SectionPos.blockToSectionCoord(min.getX()); x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (!level.getChunkSource().hasChunk(x, z)) return false;
            }
        }
        return true;
    }
}

package cc.sighs.twclassical.dice;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

public final class DicePedestalEntity extends BlockEntity {
    public DicePedestalEntity(BlockPos pos, BlockState state) {
        super(DicePedestal.ENTITY.get(), pos, state);
    }
}

package cc.sighs.dndturn.platform.mixin.server.control;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.monster.Shulker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Shulker.class)
public interface ShulkerAccess extends cc.sighs.dndturn.platform.server.damage.TacticalDamageContext.Shell {
    @Invoker("getRawPeekAmount") int dndturn$peek();
    @Invoker("setRawPeekAmount") void dndturn$peek(int amount);
    @Invoker("canStayAt") boolean dndturn$canStayAt(BlockPos pos, Direction face);
    @Invoker("setAttachFace") void dndturn$attach(Direction face);
}

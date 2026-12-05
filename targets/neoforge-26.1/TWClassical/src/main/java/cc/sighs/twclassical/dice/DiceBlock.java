package cc.sighs.twclassical.dice;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import cc.sighs.tactiweave.platform.server.character.CharacterOptions;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.minecraft.world.item.BlockItem;
import com.mojang.serialization.MapCodec;

public final class DiceBlock extends BaseEntityBlock {
    private static final String ID = "dice_pedestal";
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("twclassical");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("twclassical");
    private static final DeferredRegister<CreativeModeTab> TABS =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, "twclassical");
    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
        DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, "twclassical");
    private static final DeferredBlock<DiceBlock> BLOCK = BLOCKS.registerBlock(ID, DiceBlock::new,
        () -> Properties.of().strength(1.5F).noOcclusion());
    private static final DeferredItem<BlockItem> ITEM = ITEMS.registerSimpleBlockItem(BLOCK);
    private static final DeferredHolder<CreativeModeTab, CreativeModeTab> TACTIWEAVE_TAB =
        TABS.register("tactiweave", () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.twclassical.tactiweave"))
            .icon(() -> new ItemStack(ITEM.get()))
            .displayItems((parameters, output) -> output.accept(ITEM.get()))
            .build());
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<DicePedestalEntity>> ENTITY =
        BLOCK_ENTITIES.register(ID, () -> new BlockEntityType<>(DicePedestalEntity::new, BLOCK.get()));

    private static final MapCodec<DiceBlock> CODEC = simpleCodec(DiceBlock::new);
    private static final VoxelShape BASE = Block.box(0, 0, 0, 16, 2, 16);
    private static final VoxelShape OUTLINE = Shapes.or(BASE, Block.box(0.5, 2, 0.5, 15.5, 16, 15.5));

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        TABS.register(modBus);
    }

    private DiceBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<DiceBlock> codec() {
        return CODEC;
    }

    @Override
    public DicePedestalEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new DicePedestalEntity(pos, state);
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return OUTLINE;
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return BASE;
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state) {
        return BASE;
    }

    @Override
    protected boolean isPathfindable(BlockState state, PathComputationType type) {
        return false;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof DicePedestalEntity station) {
            CharacterOptions.openAt(serverPlayer, station);
        }
        return InteractionResult.SUCCESS;
    }
}

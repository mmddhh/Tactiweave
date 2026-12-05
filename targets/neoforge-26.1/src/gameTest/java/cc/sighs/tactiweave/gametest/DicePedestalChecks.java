package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.platform.network.CharacterProtocol;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;

final class DicePedestalChecks {
    static void run(GameTestHelper helper) {
        var level = helper.getLevel();
        var block = BuiltInRegistries.BLOCK.getValue(Identifier.fromNamespaceAndPath("twclassical", "dice_pedestal"));
        var tab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(Identifier.fromNamespaceAndPath("twclassical", "tactiweave"));
        helper.assertTrue(tab != null, "The Tactiweave creative tab should be registered");
        tab.buildContents(new CreativeModeTab.ItemDisplayParameters(level.enabledFeatures(), true, level.registryAccess()));
        helper.assertTrue(tab.contains(new ItemStack(block.asItem())), "The Tactiweave tab should contain the dice pedestal");
        var relative = new BlockPos(2, 2, 2);
        var pos = helper.absolutePos(relative);
        helper.setBlock(relative, block);
        var state = level.getBlockState(pos);
        helper.assertTrue(state.getCollisionShape(level, pos).max(Direction.Axis.Y) == 2.0 / 16.0,
            "Only the two-pixel base should collide");
        helper.assertTrue(state.getShape(level, pos).max(Direction.Axis.Y) > 2.0 / 16.0,
            "The floating die should be targetable");
        var player = TestPlayers.survival(helper);
        var channel = (EmbeddedChannel) player.connection.getConnection().channel();
        helper.runAfterDelay(2, () -> {
            try {
                channel.flushOutbound();
                helper.assertTrue(!receivedCreation(channel), "Joining should not open the character creator");
                helper.useBlock(relative, player);
                channel.flushOutbound();
                helper.assertTrue(receivedCreation(channel), "Right-click should open the existing character creator");
                helper.succeed();
            } finally {
                level.getServer().getPlayerList().remove(player);
            }
        });
    }

    private static boolean receivedCreation(EmbeddedChannel channel) {
        channel.runPendingTasks();
        boolean opened = false;
        Object packet;
        while ((packet = channel.readOutbound()) != null) {
            if (packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof CharacterProtocol.Open) {
                opened = true;
            }
            ReferenceCountUtil.release(packet);
        }
        return opened;
    }
}

package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.domain.character.AbilityScores;
import cc.sighs.tactiweave.platform.network.CharacterProtocol;
import cc.sighs.tactiweave.platform.server.character.PlayerCharacterService;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import com.google.gson.JsonParser;
import java.util.function.Predicate;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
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
        player.snapTo(pos.getX() + 0.5, pos.getY() + 1, pos.getZ() + 0.5);
        var channel = (EmbeddedChannel) player.connection.getConnection().channel();
        helper.runAfterDelay(2, () -> {
            try {
                var content = ServerRuntime.content(level.getServer());
                helper.assertTrue(!content.canUseStation(player), "Joining near a station should not grant access");
                channel.flushOutbound();
                helper.assertTrue(!received(channel, CharacterProtocol.Open.class::isInstance), "Joining should not open the character creator");
                helper.useBlock(relative, player);
                channel.flushOutbound();
                helper.assertTrue(received(channel, CharacterProtocol.Open.class::isInstance), "Right-click should open the existing character creator");
                PlayerCharacterService.create(player, "fighter", "human",
                    new AbilityScores(15, 15, 14, 10, 8, 8));
                player.giveExperiencePoints(1000);
                helper.useBlock(relative, player);
                channel.flushOutbound();
                helper.assertTrue(received(channel, payload -> payload instanceof CharacterProtocol.Sheet sheet
                    && JsonParser.parseString(sheet.json()).getAsJsonObject().has("levelUp")), "An existing character should open the sheet with a level-up action");
                player.snapTo(pos.getX() + 20, pos.getY() + 1, pos.getZ());
                helper.assertTrue(!content.canUseStation(player), "Moving out of reach should block station actions");
                player.snapTo(pos.getX() + 0.5, pos.getY() + 1, pos.getZ() + 0.5);
                level.removeBlock(pos, false);
                helper.assertTrue(!content.canUseStation(player), "Removing the station should block station actions");
                helper.succeed();
            } finally {
                level.getServer().getPlayerList().remove(player);
            }
        });
    }

    private static boolean received(EmbeddedChannel channel, Predicate<CustomPacketPayload> matches) {
        channel.runPendingTasks();
        boolean opened = false;
        Object packet;
        while ((packet = channel.readOutbound()) != null) {
            if (packet instanceof ClientboundCustomPayloadPacket custom) {
                opened |= matches.test(custom.payload());
            }
            ReferenceCountUtil.release(packet);
        }
        return opened;
    }
}

package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.domain.character.AbilityScores;
import cc.sighs.tactiweave.platform.server.character.CharacterResources;
import cc.sighs.tactiweave.platform.server.character.PlayerCharacterService;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;

final class ClassicalSleepChecks {
    private static final String WIND = "twclassical:second_wind";
    private ClassicalSleepChecks() {}
    static void camp(GameTestHelper h) {
        var player = TestPlayers.survival(h);
        var level = h.getLevel();
        var floor = h.absolutePos(new BlockPos(2, 6, 2));
        level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
        player.setPos(floor.getX() + .5, floor.getY() + 1, floor.getZ() + .5);
        player.connection.resetPosition();
        PlayerCharacterService.create(player, "fighter", "human", new AbilityScores(15, 15, 14, 10, 8, 8));
        var account = new CharacterResources(player);
        account.settle(account.reserve(Map.of(WIND, 2)), true);
        // Drive the player tick that an embedded connection otherwise receives from client movement.
        h.onEachTick(player::doTick);
        h.runAtTickTime(990, () -> h.assertTrue(account.pools().get(WIND).available() == 0, "short rest settled early"));
        h.runAtTickTime(1020, () -> h.assertTrue(account.pools().get(WIND).available() == 1, "continuous short rest failed"));
        h.runAtTickTime(7990, () -> {
            player.setHealth(1);
            account.settle(account.reserve(Map.of(WIND, 2)), true);
        });
        h.runAtTickTime(8020, () -> {
            try {
                h.assertTrue(account.pools().get(WIND).available() == 2 && player.getHealth() == player.getMaxHealth(),
                    "continuous long rest did not settle resources and healing");
                h.succeed();
            } finally { level.getServer().getPlayerList().remove(player); }
        });
    }
    static void run(GameTestHelper h) {
        var level = h.getLevel();
        var clock = level.dimensionType().defaultClock().orElseThrow();
        long before = level.getDefaultClockTime();
        var rules = level.getGameRules();
        boolean advancing = rules.get(GameRules.ADVANCE_TIME);
        int percentage = rules.get(GameRules.PLAYERS_SLEEPING_PERCENTAGE);
        var first = TestPlayers.survival(h);
        var second = TestPlayers.survival(h);
        Runnable cleanup = () -> {
            level.getServer().getPlayerList().remove(first);
            level.getServer().getPlayerList().remove(second);
            rules.set(GameRules.PLAYERS_SLEEPING_PERCENTAGE, percentage, level.getServer());
            rules.set(GameRules.ADVANCE_TIME, advancing, level.getServer());
            level.clockManager().setTotalTicks(clock, before);
        };
        try {
            rules.set(GameRules.ADVANCE_TIME, true, level.getServer());
            // Other GameTest connections can outlive their batch. Keep the quorum at two sleepers.
            int voters = (int) level.players().stream().filter(player -> !player.isSpectator()).count();
            rules.set(GameRules.PLAYERS_SLEEPING_PERCENTAGE, 100 / voters + 1, level.getServer());
            level.clockManager().setTotalTicks(clock, 14000);
            var a = bed(h, first, new BlockPos(2, 6, 2));
            var b = bed(h, second, new BlockPos(4, 6, 2));
            // Embedded connections have no client heartbeat to drive ServerPlayer.doTick().
            for (int tick = 1; tick < 235; tick++) h.runAtTickTime(tick, () -> { first.doTick(); second.doTick(); });
            h.runAtTickTime(5, () -> {
                var result = first.startSleepInBed(a);
                h.assertTrue(result.right().isPresent(), "first player could not use bed: " + result);
            });
            h.runAtTickTime(110, () -> {
                h.assertTrue(first.isSleeping() && new CharacterResources(first).pools().get(WIND).available() == 0,
                        "one sleeper bypassed the two-player vote");
                h.assertTrue(second.startSleepInBed(b).right().isPresent(), "second player could not use bed");
            });
            h.runAtTickTime(235, () -> {
                try {
                    h.assertTrue(level.getDefaultClockTime() >= 24000 && !first.isSleeping() && !second.isSleeping(),
                            "vanilla sleep did not advance the clock: " + level.getDefaultClockTime() + " sleepers=" + first.isSleeping() + "/" + second.isSleeping() + " deep=" + first.isSleepingLongEnough() + "/" + second.isSleepingLongEnough());
                    for (var player : java.util.List.of(first, second))
                        h.assertTrue(new CharacterResources(player).pools().get(WIND).available() == 2,
                                "sleep vote advanced time but did not restore the sleeper's resource");
                    h.succeed();
                } finally { cleanup.run(); }
            });
        } catch (RuntimeException failure) { cleanup.run(); throw failure; }
    }
    private static BlockPos bed(GameTestHelper h, ServerPlayer player, BlockPos relative) {
        var bed = h.absolutePos(relative);
        var level = h.getLevel();
        var head = bed.north();
        for (var pos : java.util.List.of(bed, head)) level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        for (var pos : BlockPos.betweenClosed(bed.offset(-1, 0, -2), bed.offset(1, 2, 1))) level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        var state = Blocks.RED_BED.defaultBlockState().setValue(net.minecraft.world.level.block.BedBlock.FACING, net.minecraft.core.Direction.NORTH);
        level.setBlock(bed, state, 2);
        level.setBlock(head, state.setValue(net.minecraft.world.level.block.BedBlock.PART, net.minecraft.world.level.block.state.properties.BedPart.HEAD), 2);
        player.setPos(bed.getX() + .5, bed.getY() + 1, bed.getZ() + .5);
        player.connection.resetPosition();
        PlayerCharacterService.create(player, "fighter", "human", new AbilityScores(15, 15, 14, 10, 8, 8));
        var account = new CharacterResources(player);
        account.settle(account.reserve(Map.of(WIND, 2)), true);
        return head;
    }
}

package cc.sighs.tactiweave.platform.server.encounter;

import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.gametest.TestPlayers;
import cc.sighs.tactiweave.platform.server.action.ActionTestAccess;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

/** A real navigation child is checkpointed and continues under its original operation ID. */
public final class RestartMovementChecks {
    public static void run(GameTestHelper h) {
        var level = h.getLevel();
        var service = ServerRuntime.encounters(level.getServer());
        var engine = ActionTestAccess.authority(service.actions());
        var base = new BlockPos(282001, 171, 1);
        var marker = level.getServer().getWorldPath(LevelResource.ROOT).resolve("movement-restart.txt");
        var chunks = new java.util.ArrayList<ChunkPos>();
        for (int x = (base.getX() - 32) >> 4; x <= (base.getX() + 32) >> 4; x++)
            for (int z = -2; z <= 2; z++) {
                level.getChunk(x, z);
                if (level.setChunkForced(x, z, true)) chunks.add(new ChunkPos(x, z));
            }
        Runnable release = () -> chunks.forEach(c -> level.setChunkForced(c.x(), c.z(), false));
        try {
            boolean persistent = "dndturn:restart_movement".equals(System.getenv("TACTIWEAVE_RESTART_TEST"));
            if (persistent && Files.exists(marker)) {
                var ids = Files.readAllLines(marker).stream().map(UUID::fromString).toList();
                h.assertTrue(engine.pendingOperation(ids.get(1), ids.get(3)) != null, "original movement child must still be pending on restart");
                var player = TestPlayers.survival(h, ids.get(0));
                player.setPos(base.getX() + .5, base.getY(), base.getZ() + .5);
                player.connection.resetPosition();
                h.startSequence().thenWaitUntil(() -> {
                    var result = engine.resultFor(ids.get(1), ids.get(2));
                    h.assertTrue(result != null, "waiting for restored navigation");
                    h.assertTrue(result.outcome() == OperationRecord.Outcome.COMPLETED, "restored movement: " + result.reason() + " child=" + engine.resultFor(ids.get(1), ids.get(3)));
                    h.assertTrue(engine.resultFor(ids.get(1), ids.get(3)).outcome() == OperationRecord.Outcome.COMPLETED,
                        "original movement child did not finish");
                }).thenExecute(() -> {
                    System.out.println("TACTIWEAVE_MOVEMENT_VERIFY_PASS " + ids.get(2));
                    service.lifecycle().stop(ids.get(1)); release.run();
                }).thenSucceed();
                return;
            }
            for (var cell : BlockPos.betweenClosed(base.offset(-8,-1,-3), base.offset(8,3,3)))
                level.setBlockAndUpdate(cell, (cell.getY() < base.getY() ? Blocks.STONE : Blocks.AIR).defaultBlockState());
            var player = TestPlayers.survival(h);
            player.setPos(base.getX() + .5, base.getY(), base.getZ() + .5);
            player.connection.resetPosition();
            var mob = EntityType.HUSK.create(level, EntitySpawnReason.COMMAND);
            mob.setPos(base.getX() - 3.5, base.getY(), base.getZ() + 2.5);
            mob.setPersistenceRequired();
            mob.setNoAi(true);
            level.addFreshEntity(mob);
            h.runAtTickTime(20, () -> {
                mob.setTarget(player);
                service.lifecycle().requestStart(player, UUID.randomUUID());
                var session = service.encounterOf(player.getUUID());
                RestartHistoryChecks.advanceTo(service, session, mob.getUUID());
                mob.setNoAi(false);
                mob.setOnGround(true);
                var target = new GridCell(base.getX() - 2, base.getY(), base.getZ() + 2);
                var intent = new ActionIntent("dndturn:move", ActionIntent.Capability.MOVE,
                        new ActionIntent.Target(ActionIntent.TargetKind.GROUND, level.dimension().identifier().toString(),
                                null, target, -1, 0, 0, 0), GrantEvidence.basic());
                var operation = UUID.randomUUID();
                service.actions().submit(service.actorStates().context(mob), service.generation(), session, operation,
                        engine.stateView(session).version(), intent, false);
                h.assertTrue(service.movement().hasMobMoveLease(mob.getUUID()), "native navigation did not start: " + engine.resultFor(session, operation));
                var child = service.movement().mobOperation(mob.getUUID());
                if (!persistent) {
                    service.lifecycle().stop(session);
                    release.run();
                    h.succeed();
                    return;
                }
                try { Files.write(marker, List.of(player.getUUID(), session, operation, child).stream().map(UUID::toString).toList()); }
                catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                System.out.println("TACTIWEAVE_MOVEMENT_WRITE_READY " + operation);
                release.run(); h.succeed();
            });
        } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }
}

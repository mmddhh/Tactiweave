package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.domain.encounter.EncounterPhase;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.function.ToIntFunction;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Observe world state independently of the gates being tested. */
final class VanillaAudit {

    static final int HOLD = 16, RELEASE = 10;
    record Sample(int fuse, int transferred, int powered, int piston, int water, int cloud, int height) {}

    private static final class Rig {
        final ServerLevel level;
        final BlockPos base;
        final List<ChunkPos> forced = new ArrayList<>();
        PrimedTnt tnt;
        AreaEffectCloud cloud;
        ItemEntity item;
        HopperBlockEntity hopper;

        Rig(ServerLevel level, int x) {
            this.level = level;
            base = new BlockPos(x, 151, 8);
            var center = ChunkPos.containing(base);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                int cx = center.x() + dx, cz = center.z() + dz;
                level.getChunk(cx, cz);
                if (level.setChunkForced(cx, cz, true)) forced.add(new ChunkPos(cx, cz));
            }
            level.waitForEntities(center, 1);
            for (var p : BlockPos.betweenClosed(base.offset(-4,-1,-4), base.offset(4,3,4)))
                level.setBlockAndUpdate(p, (p.getY() < base.getY() ? Blocks.STONE : Blocks.AIR).defaultBlockState());
        }

        void trigger() {
            var piston = base.offset(2, 0, 3);
            level.setBlockAndUpdate(piston, Blocks.PISTON.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.EAST));
            level.setBlockAndUpdate(piston.west(), Blocks.REDSTONE_BLOCK.defaultBlockState());
            var water = base.west(3);
            for (int z = -1; z <= 1; z++) for (int x = -1; x <= 2; x++)
                if (z != 0 || x < 0 || x > 1) level.setBlockAndUpdate(water.offset(x,0,z), Blocks.GLASS.defaultBlockState());
            level.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
            cloud = new AreaEffectCloud(level, base.getX() + .5, base.getY(), base.getZ() - 3.5);
            cloud.setWaitTime(0);
            cloud.setRadius(2);
            cloud.setRadiusPerTick(-.01f);
            if (!level.addFreshEntity(cloud)) throw new IllegalStateException("Cloud spawn failed");
            item = new ItemEntity(level, base.getX() - 2.5, base.getY() + 3, base.getZ() + 3.5, new ItemStack(Items.STONE));
            item.setNeverPickUp();
            item.setDeltaMovement(Vec3.ZERO);
            if (!level.addFreshEntity(item)) throw new IllegalStateException("Item spawn failed");
            var pos = base.east(2);
            level.setBlockAndUpdate(pos, Blocks.TNT.defaultBlockState());
            level.setBlockAndUpdate(pos.east(), Blocks.REDSTONE_BLOCK.defaultBlockState());
            tnt = level.getEntitiesOfClass(PrimedTnt.class, new AABB(pos).inflate(1)).getFirst();
            level.setBlockAndUpdate(base.south(2), Blocks.BARREL.defaultBlockState());
            level.setBlockAndUpdate(base.south(2).above(), Blocks.HOPPER.defaultBlockState());
            hopper = (HopperBlockEntity)level.getBlockEntity(base.south(2).above());
            hopper.setItem(0, new ItemStack(Items.STONE, 32));
            level.setBlockAndUpdate(base.north(2), Blocks.REPEATER.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST)
                .setValue(BlockStateProperties.DELAY, 4));
            level.setBlockAndUpdate(base.north(2).west(), Blocks.REDSTONE_BLOCK.defaultBlockState());
        }

        Sample sample() {
            return new Sample(tnt.isRemoved() ? -1 : tnt.getFuse(), 32 - hopper.getItem(0).getCount(),
                level.getBlockState(base.north(2)).getValue(BlockStateProperties.POWERED) ? 1 : 0,
                level.getBlockState(base.offset(2,0,3)).getValue(BlockStateProperties.EXTENDED) ? 1 : 0,
                level.getFluidState(base.west(2)).isEmpty() ? 0 : 1,
                cloud.isRemoved() ? -1 : Math.round(cloud.getRadius() * 100),
                item.isRemoved() ? -1 : (int)Math.round((item.getY() - base.getY()) * 100));
        }

        void disarm() {
            if (tnt != null) tnt.discard();
            if (cloud != null) cloud.discard();
            if (item != null) item.discard();
            if (hopper != null) hopper.clearContent();
            if (level.getBlockEntity(base.south(2)) instanceof net.minecraft.world.Container barrel) barrel.clearContent();
        }
        void clear() {
            disarm();
            for (var p : BlockPos.betweenClosed(base.offset(-4,-1,-4), base.offset(4,3,4)))
                level.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
            for (var chunk : forced) level.setChunkForced(chunk.x(), chunk.z(), false);
        }
    }

    record Frame(int tick, Sample outside, Sample inside) {}
    record Row(String name, int start, int control, int held, int environment, int released, String status) {}
    private enum Rule { CLOCK, OUTPUT, SWITCH, GRAVITY }
    private record Signal(String name, ToIntFunction<Sample> read, int initial, Rule rule) {
        Row evaluate(List<Frame> frames, int budget) {
            int start = read.applyAsInt(frames.getFirst().inside);
            int a = read.applyAsInt(frames.get(HOLD).outside);
            int b = read.applyAsInt(frames.get(HOLD).inside);
            int env = read.applyAsInt(frames.get(HOLD + budget + 2).inside);
            int end = read.applyAsInt(frames.getLast().inside);
            String status = "通过";
            if (start != initial || read.applyAsInt(frames.getFirst().outside) != initial) status = "初始异常";
            else if (rule == Rule.GRAVITY) {
                if (a != 0 || b != 0 || env != 0 || end != 0) status = "物理异常";
                for (var f : frames.subList(1, HOLD + 1)) if (read.applyAsInt(f.inside) != read.applyAsInt(f.outside)) {
                    status = "物理差异 t+" + f.tick;
                    break;
                }
            } else {
                for (var f : frames.subList(1, HOLD + 1)) if (read.applyAsInt(f.inside) != start) {
                    status = "思考期泄漏 t+" + f.tick;
                    break;
                }
                if (status.equals("通过")) {
                    if (rule == Rule.CLOCK ? a != start - HOLD : a <= start) status = "对照异常";
                    else if (rule == Rule.CLOCK ? env != b - budget : env <= b) status = "环境异常";
                    else if (switch (rule) {
                        case CLOCK -> end != env - RELEASE;
                        case OUTPUT -> end <= env;
                        case SWITCH -> end != 1;
                        default -> false;
                    }) status = "退出异常";
                }
            }
            return new Row(name, start, a, b, env, end, status);
        }
    }
    private static final List<Signal> SIGNALS = List.of(
        new Signal("TNT 引信", Sample::fuse, 80, Rule.CLOCK),
        new Signal("漏斗移出数", Sample::transferred, 0, Rule.OUTPUT),
        new Signal("中继器通电", Sample::powered, 0, Rule.SWITCH),
        new Signal("活塞伸出", Sample::piston, 0, Rule.SWITCH),
        new Signal("水流扩散", Sample::water, 0, Rule.SWITCH),
        new Signal("药水云半径 ×100", Sample::cloud, 200, Rule.CLOCK),
        new Signal("掉落物高度 ×100", Sample::height, 300, Rule.GRAVITY));

    static void run(GameTestHelper helper) {
        var level = helper.getLevel();
        var service = ServerRuntime.encounters(level.getServer());
        var control = new Rig(level, 160008);
        var field = new Rig(level, 160264);
        var player = TestPlayers.creative(helper);
        player.setPos(field.base.getX() + .5, field.base.getY(), field.base.getZ() + .5);
        class Audit {
            UUID id;
            int budget;
            boolean cleared, playerRemoved;
            final List<Frame> history = new ArrayList<>();
            void cleanup() {
                if (cleared) return;
                cleared = true;
                if (!playerRemoved) {
                    var current = service.encounterOf(player.getUUID());
                    if (current != null) service.lifecycle().stop(current);
                    level.getServer().getPlayerList().remove(player);
                }
                field.clear(); control.clear();
            }
            void finish(List<EntityAudit.Result> results) {
                var rows = SIGNALS.stream().map(s -> s.evaluate(history, budget)).toList();
                AuditReport.write(rows, budget, history, results);
                helper.assertTrue(rows.stream().allMatch(r -> r.status.equals("通过")), "Environment audit: " + rows);
                if (!results.isEmpty()) {
                    helper.assertTrue(results.stream().anyMatch(r -> r.status().equals("通过")), "No positive AI control");
                    helper.assertTrue(results.stream().noneMatch(r -> r.status().equals("AI 泄漏") || r.status().equals("恢复待查")), "AI scheduling or recovery failed, see vanilla-audit.html");
                }
                helper.succeed();
            }
            void step(int tick) {
                try {
                    if (tick == 0) {
                        service.lifecycle().requestStart(player, UUID.randomUUID());
                        id = service.encounterOf(player.getUUID());
                        helper.assertTrue(id != null, "Audit encounter failed to start");
                        control.trigger(); field.trigger();
                    }
                    history.add(new Frame(tick, control.sample(), field.sample()));
                    if (tick == HOLD) {
                        service.combat().endCurrentTurn(id, UUID.randomUUID(), service.state(id).version());
                        budget = service.state(id).environmentRemaining();
                        helper.assertTrue(service.state(id).phase() == EncounterPhase.ENVIRONMENT && budget > 0 && budget < 50,
                            "Expected an environment window shorter than the fixture fuse");
                    } else if (tick == HOLD + budget + 2) {
                        helper.assertTrue(service.state(id).phase() != EncounterPhase.ENVIRONMENT, "Environment did not finish");
                        service.lifecycle().stop(id);
                    } else if (tick == HOLD + budget + 2 + RELEASE) {
                        if (System.getProperty("tactiweave.audit.sources") != null) {
                            field.disarm(); control.disarm();
                            level.getServer().getPlayerList().remove(player);
                            playerRemoved = true;
                            new EntityAudit(helper, control.base, field.base, this::cleanup, this::finish).start();
                        } else {
                            cleanup();
                            finish(List.of());
                        }
                        return;
                    }
                    helper.runAfterDelay(1, () -> step(tick + 1));
                } catch (RuntimeException | Error failure) {
                    cleanup();
                    throw failure;
                }
            }
        }
        helper.runAtTickTime(30, () -> new Audit().step(0));
    }
}
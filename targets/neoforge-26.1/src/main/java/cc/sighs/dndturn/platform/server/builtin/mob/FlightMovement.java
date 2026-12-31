package cc.sighs.dndturn.platform.server.builtin.mob;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.server.ai.MovementPorts;
import cc.sighs.dndturn.platform.server.ai.NavigationMovementPort;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.spatial.MinecraftCellProbe;
import cc.sighs.dndturn.platform.spatial.MinecraftCoordinates;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;

/** Follow the admitted volume path without borrowing a ground navigator or ticking native attack AI. */
public final class FlightMovement extends NavigationMovementPort {
    @Override protected boolean controlledFlight() { return true; }

    @Override public boolean matches(Mob mob) {
        var type = mob.getType();
        return type == EntityType.GHAST || type == EntityType.PHANTOM || type == EntityType.VEX
                || type == EntityType.BLAZE || type == EntityType.WITHER || type == EntityType.ENDER_DRAGON;
    }

    @Override protected boolean canPhase(Mob mob, net.minecraft.world.phys.AABB box) {
        if (mob.getType() != EntityType.VEX || !(mob.level() instanceof net.minecraft.server.level.ServerLevel level)
                || !level.getWorldBorder().isWithinBounds(box) || box.getSize() > 4) return false;
        var min = net.minecraft.core.BlockPos.containing(box.minX, box.minY, box.minZ);
        var max = net.minecraft.core.BlockPos.containing(box.maxX, box.maxY, box.maxZ);
        if (!level.hasChunksAt(min, max) || level.isOutsideBuildHeight(min) || level.isOutsideBuildHeight(max)) return false;
        var spawn = level.getRespawnData();
        int radius = level.getServer() instanceof net.minecraft.server.dedicated.DedicatedServer server
                && level.dimension() == spawn.dimension() && !server.getPlayerList().getOps().isEmpty()
                ? server.spawnProtectionRadius() : 0;
        for (var pos : net.minecraft.core.BlockPos.betweenClosed(min, max)) {
            var state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty() || state.hasBlockEntity() || state.getDestroySpeed(level, pos) < 0
                    || radius > 0 && Math.max(Math.abs(pos.getX() - spawn.pos().getX()),
                            Math.abs(pos.getZ() - spawn.pos().getZ())) <= radius) return false;
        }
        return true;
    }

    // The committed MOVE destination and actual altitude determine the next leg. Replan after
    // interruption instead of reviving an old path or advancing an independent dragon clock.
    @Override public List<GridCell> plan(LiveActorContext actor, StateView state, ActionIntent intent,
                                         GridCell target, Runnable budget) {
        if (actor.body().getType() != EntityType.ENDER_DRAGON)
            return super.plan(actor, state, intent, target, budget);
        var start = MinecraftCoordinates.cell(actor.body().blockPosition());
        var probe = new MinecraftCellProbe(actor.level(), actor.body(), state.region());
        var path = new ArrayList<GridCell>();
        boolean circling = intent.capability() == ActionIntent.Capability.MOVE && !state.members().get(actor.id()).action();
        int steps = start.chebyshev(target);
        if (steps > 0 && steps <= 32) {
            var last = start;
            // Pull up before banking. On approach, stay aloft until the final descent.
            int climb = circling ? Math.max(0, target.y() - start.y()) : 0;
            int descend = Math.max(0, start.y() - target.y());
            for (int i = 1; i <= steps + climb; i++) {
                budget.run();
                double progress = Math.max(0, i - climb) / (double)steps;
                int y = descend > 0 ? Math.min(start.y(), target.y() + steps - i)
                        : Math.min(target.y(), start.y() + i);
                var next = new GridCell(start.x() + (int)Math.round((target.x() - start.x()) * progress),
                        y, start.z() + (int)Math.round((target.z() - start.z()) * progress));
                if (next.equals(last)) continue;
                if (probe.volumeTraversalCost(last, next, false) == 0) break;
                path.add(next);
                var feet = new Vec3(next.x() + .5, next.y(), next.z() + .5);
                if (AbilityAdapterRegistry.facts(intent).canPlanExecutionFrom(actor, intent, feet))
                    return List.copyOf(path);
                last = next;
            }
        }
        return super.plan(actor, state, intent, target, budget);
    }

    @Override public ActionIntent opportunity(LiveActorContext actor, StateView state, OperationRecord.Result previous) {
        if (previous == null || previous.outcome() != OperationRecord.Outcome.COMPLETED
                || previous.snapshot().kind() != OperationRecord.Kind.PLAN || previous.snapshot().intent() == null
                || previous.snapshot().intent().capability() == ActionIntent.Capability.MOVE
                || state.members().get(actor.id()).action()) return null;
        var type = actor.body().getType();
        if (type != EntityType.PHANTOM && type != EntityType.ENDER_DRAGON) return null;
        var origin = actor.body().blockPosition();
        int height = Math.min(3, state.members().get(actor.id()).movementTicks() / 3);
        var probe = new MinecraftCellProbe(actor.level(), actor.body(), state.region());
        GridCell goal = null;
        for (int i = 1; i <= height; i++) {
            var cell = new GridCell(origin.getX(), origin.getY() + i, origin.getZ());
            if (!state.region().containsPoint(cell.x() + .5, cell.y(), cell.z() + .5)
                    || !probe.canOccupyVolume(cell, false)) break;
            goal = cell;
        }
        var victim = previous.snapshot().intent().target().entity();
        if (type == EntityType.ENDER_DRAGON && goal != null && victim != null
                && actor.level().getEntity(victim) instanceof net.minecraft.world.entity.LivingEntity target
                && target.isAlive() && actor.body().hasLineOfSight(target)) {
            // Rotate the horizontal radius by up to a quarter turn. Keep enough paid ticks for ascent.
            double dx = actor.body().getX() - target.getX(), dz = actor.body().getZ() - target.getZ();
            int spare = state.members().get(actor.id()).movementTicks() - 3 * (goal.y() - origin.getY());
            for (int arc : new int[] {4, -4, 3, -3, 2, -2, 1, -1}) {
                double theta = arc * Math.PI / 8;
                int x = (int)Math.floor(target.getX() + dx * Math.cos(theta) - dz * Math.sin(theta));
                int z = (int)Math.floor(target.getZ() + dx * Math.sin(theta) + dz * Math.cos(theta));
                var bank = new GridCell(x, goal.y(), z);
                if (bank.chebyshev(goal) * 5 <= spare && state.region().containsPoint(x + .5, goal.y(), z + .5)
                        && probe.canOccupyVolume(bank, false)) {
                    goal = bank;
                    break;
                }
            }
        }
        if (goal == null) return null;
        return new ActionIntent("dndturn:move", 1, ActionIntent.Capability.MOVE,
                new ActionIntent.Target(ActionIntent.TargetKind.GROUND, state.region().dimension(), null, goal, -1, 0, 0, 0),
                cc.sighs.dndturn.domain.ability.GrantEvidence.basic());
    }

    @Override public MovementPorts.Driver start(Mob actor, List<GridCell> route) {
        return volumeDriver(actor, route, false);
    }
}

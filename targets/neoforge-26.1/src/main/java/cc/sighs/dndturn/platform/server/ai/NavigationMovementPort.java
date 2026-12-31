package cc.sighs.dndturn.platform.server.ai;
import cc.sighs.dndturn.domain.encounter.StateView;

import cc.sighs.dndturn.application.planning.MovementPlanner;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.spatial.MinecraftCellProbe;
import cc.sighs.dndturn.platform.spatial.MinecraftCoordinates;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Ground, water and flying navigation share one lease. Path weights only estimate travel. */
public class NavigationMovementPort implements MovementPorts.Port {
    protected Set<GridCell> preferredGoals(LiveActorContext actor, Set<GridCell> goals, Runnable budget) {
        return goals;
    }
    protected boolean supported(Mob actor, AABB box) { return true; }
    protected boolean canPhase(Mob actor, AABB box) { return false; }
    protected double stepLength() { return .35; }
    protected boolean controlledFlight() { return false; }
    public boolean matches(Mob actor) {
        return actor instanceof PathfinderMob && (actor.getNavigation() instanceof GroundPathNavigation
                || actor.getNavigation() instanceof WaterBoundPathNavigation
                || actor.getNavigation() instanceof FlyingPathNavigation);
    }
    public ActionIntent opportunity(LiveActorContext actor, StateView encounter, OperationRecord.Result previous) {
        return MinecraftMovementOpportunities.movement(actor, encounter, previous);
    }
    public List<GridCell> plan(LiveActorContext actor, StateView state, ActionIntent intent,
                               GridCell target, Runnable budget) {
        var world = new MinecraftCellProbe(actor.level(), actor.body(), state.region());
        var navigation = ((Mob)actor.body()).getNavigation();
        boolean water = !controlledFlight() && navigation instanceof WaterBoundPathNavigation;
        boolean volume = controlledFlight() || water || navigation instanceof FlyingPathNavigation;
        MovementPlanner.CellProbe probe = new MovementPlanner.CellProbe() {
            public boolean canOccupy(GridCell cell) {
                budget.run();
                if (!volume) return world.canOccupy(cell);
                var box = world.footprint(cell);
                var mob = (Mob)actor.body();
                return supported(mob, box) && (world.canOccupyVolume(cell, water) || canPhase(mob, box));
            }
            public int traversalCost(GridCell from, GridCell to) {
                budget.run();
                if (!volume) return world.traversalCost(from, to);
                int cost = world.volumeTraversalCost(from, to, water);
                if (cost == 0 && from.chebyshev(to) == 1
                        && canPhase((Mob)actor.body(), world.footprint(from).minmax(world.footprint(to)))) return 2;
                return cost;
            }
        };
        var goals = new HashSet<GridCell>();
        int radius = AbilityAdapterRegistry.facts(intent).approachRadius();
        if (radius < 0 || radius > 16) throw new IllegalStateException("approach radius bound");
        int vertical = volume ? Math.min(radius, 3) : 1;
        for (int x = -radius; x <= radius; x++) for (int y = -vertical; y <= vertical; y++) for (int z = -radius; z <= radius; z++) {
            if (radius == 0 && y != 0) continue;
            var goal = new GridCell(target.x() + x, target.y() + y, target.z() + z);
            if (probe.canOccupy(goal) && (!volume || world.canOccupyVolume(goal, water))
                    && AbilityAdapterRegistry.facts(intent).canPlanExecutionFrom(actor, intent,
                    new Vec3(goal.x() + .5, goal.y(), goal.z() + .5))) goals.add(goal);
        }
        var start = MinecraftCoordinates.cell(actor.body().blockPosition());
        // The actual position failed validation. Prefer a full step toward the target over
        // correcting to a center exactly at maximum reach, where body push can undo the move.
        if (goals.contains(start) && goals.size() > 1) {
            var closer = goals.stream().filter(g -> g.chebyshev(target) < start.chebyshev(target)).toList();
            if (!closer.isEmpty()) goals.remove(start);
        }
        var preferred = preferredGoals(actor, goals, budget);
        var proposal = MovementPlanner.propose(start, preferred, 128, 4096, state.region().version(), probe);
        if (proposal.cost() == Integer.MAX_VALUE && preferred.size() < goals.size())
            proposal = MovementPlanner.propose(start, goals, 128, 4096, state.region().version(), probe);
        if (proposal.cost() == Integer.MAX_VALUE || !MovementPlanner.revalidate(start, proposal, state.region().version(), probe))
            throw new IllegalStateException("no supported path to execution position");
        // A legal cell center can still be a real displacement from the edge of that same cell.
        if (proposal.cells().isEmpty() && goals.contains(start)
                && actor.body().distanceToSqr(start.x()+.5, start.y(), start.z()+.5) > 1E-8)
            return List.of(start);
        return proposal.cells();
    }
    /** Swim and fly along the exact route admitted by the volume probe. */
    protected MovementPorts.Driver volumeDriver(Mob actor, List<GridCell> route, boolean swimming) {
        var path = List.copyOf(route);
        if (path.isEmpty() || !matches(actor)) throw new IllegalArgumentException("invalid volume route");
        return new MovementPorts.Driver() {
            private int index;
            private boolean phased;
            public boolean crossedObstacle() { return phased; }
            private boolean released;

            public boolean owns(Mob mob) { return !released && matches(mob); }
            public boolean controlsVerticalMotion(Mob mob) { return owns(mob); }
            public boolean done(Mob mob) { return !owns(mob) || index == path.size(); }
            public void release(Mob mob) { released = true; }

            private Vec3 step(Mob mob) {
                if (done(mob)) return null;
                var cell = path.get(index);
                var delta = new Vec3(cell.x() + .5, cell.y(), cell.z() + .5).subtract(mob.position());
                if (delta.lengthSqr() > 9) return null;
                var motion = delta.scale(Math.min(1, stepLength() / Math.max(.001, delta.length())));
                var box = mob.getBoundingBox().expandTowards(motion);
                if (!mob.level().hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ),
                        BlockPos.containing(box.maxX, box.maxY, box.maxZ))
                        || !mob.level().getWorldBorder().isWithinBounds(box) || !supported(mob, mob.getBoundingBox().move(motion))
                        || !mob.level().noCollision(mob, box) && !canPhase(mob, box)
                        || (swimming ? !mob.level().getFluidState(BlockPos.containing(mob.position().add(motion))).is(FluidTags.WATER)
                                : mob.level().containsAnyLiquid(box))) return null;
                return motion;
            }

            public int nextStepBudget(Mob mob) {
                var motion = step(mob);
                return motion == null ? -1 : swimming || !mob.level().noCollision(mob,
                        mob.getBoundingBox().expandTowards(motion)) ? 2 : 1;
            }
            public void advance(Mob mob) {
                phased = false;
                var motion = step(mob);
                if (motion == null) return;
                var box = mob.getBoundingBox().expandTowards(motion);
                boolean obstructed = !mob.level().noCollision(mob, box);
                if (obstructed && !canPhase(mob, box)) return;
                boolean previous = mob.noPhysics;
                var origin = mob.position();
                try {
                    mob.noPhysics = obstructed;
                    mob.move(MoverType.SELF, motion);
                    phased = obstructed && !origin.equals(mob.position());
                } finally {
                    mob.noPhysics = previous;
                }
                var cell = path.get(index);
                if (mob.position().distanceToSqr(cell.x() + .5, cell.y(), cell.z() + .5) < .01) index++;
            }
        };
    }

    public MovementPorts.Driver start(Mob actor, List<GridCell> route) {
        if (actor.getNavigation() instanceof WaterBoundPathNavigation)
            return volumeDriver(actor, route, true);
        GridCell goal = route.getLast();
        if (!matches(actor) || !actor.getNavigation().moveTo(goal.x() + .5, goal.y(), goal.z() + .5, 0, 1.0))
            throw new IllegalStateException("vanilla navigation found no path");
        var navigation = actor.getNavigation();
        Path path = Objects.requireNonNull(navigation.getPath());
        return new MovementPorts.Driver() {
            public boolean owns(Mob mob) { return mob.getNavigation() == navigation && navigation.getPath() == path; }
            public boolean controlsVerticalMotion(Mob mob) {
                return owns(mob) && !(navigation instanceof GroundPathNavigation) && !navigation.isDone();
            }
            // Native path tolerance can finish outside the ability's actual reach.
            private Vec3 finalStep(Mob mob) {
                if (!owns(mob) || !navigation.isDone() || !mob.onGround()) return null;
                var delta = new Vec3(goal.x() + .5 - mob.getX(), 0, goal.z() + .5 - mob.getZ());
                if (delta.lengthSqr() <= .0025 || delta.lengthSqr() > 2.25 || Math.abs(mob.getY() - goal.y()) > .5)
                    return null;
                var step = delta.scale(Math.min(1, .2 / delta.length()));
                var corridor = mob.getBoundingBox().expandTowards(step);
                if (water((ServerLevel)mob.level(), corridor) != 0
                        || !mob.level().getWorldBorder().isWithinBounds(corridor)
                        || !mob.level().noCollision(mob, corridor)) return null;
                return step;
            }
            public boolean done(Mob mob) { return !owns(mob) || navigation.isDone() && finalStep(mob) == null; }
            public int nextStepBudget(Mob mob) {
                if (!owns(mob)) return -1;
                if (navigation.isDone()) return finalStep(mob) == null ? -1 : 1;
                return stepBudget(mob, path);
            }
            public void advance(Mob mob) {
                var step = finalStep(mob);
                if (step != null) mob.move(net.minecraft.world.entity.MoverType.SELF, step);
            }
            public void release(Mob mob) { if (owns(mob)) mob.getNavigation().stop(); }
        };
    }
    private static int stepBudget(Mob mob, Path path) {
        if (path.isDone()) return -1;
        int index = path.getNextNodeIndex(), last = Math.min(path.getNodeCount() - 1, index + 1);
        if (index < 0 || last < index) return -1;
        int cost = mob.isInWater() ? 2 : 1;
        boolean jump = mob.onGround() && (mob.isJumping() || mob.horizontalCollision
                || mob.getMoveControl().hasWanted() && mob.getMoveControl().getWantedY() > mob.getY() + .25);
        for (int node = index; node <= last; node++) {
            Vec3 delta = path.getEntityPosAtNode(mob, node).subtract(mob.position());
            // Swim/fly navigation may shortcut multiple nodes. Audit its full loaded corridor.
            double maxDistance = mob.getNavigation() instanceof GroundPathNavigation ? 3 : 8;
            if (!Double.isFinite(delta.lengthSqr()) || delta.lengthSqr() > maxDistance * maxDistance) return -1;
            if (delta.y > .25) jump = true;
            if (!mob.level().noCollision(mob, mob.getBoundingBox().expandTowards(delta.x, Math.max(0, delta.y), delta.z))) jump = true;
            int samples = Math.max(1, (int)Math.ceil(delta.length() * 4));
            for (int i = 0; i <= samples; i++) {
                int water = water((ServerLevel)mob.level(), mob.getBoundingBox().move(delta.scale((double)i / samples)));
                if (water < 0) return -1;
                if (water > 0) cost = 2;
            }
        }
        return cost + (jump ? 1 : 0);
    }
    private static int water(ServerLevel level, AABB body) {
        var min = BlockPos.containing(body.minX, body.minY, body.minZ);
        var max = BlockPos.containing(body.maxX - 1E-7, body.maxY - 1E-7, body.maxZ - 1E-7);
        long x = (long)max.getX() - min.getX() + 1, y = (long)max.getY() - min.getY() + 1, z = (long)max.getZ() - min.getZ() + 1;
        if (x < 1 || x > 20 || y < 1 || y > 16 || z < 1 || z > 20 || x * y * z > 4096) return -1;
        boolean water = false;
        for (var pos : BlockPos.betweenClosed(min, max)) {
            if (!level.hasChunkAt(pos)) return -1;
            water |= level.getFluidState(pos).is(FluidTags.WATER);
        }
        return water ? 1 : 0;
    }
}

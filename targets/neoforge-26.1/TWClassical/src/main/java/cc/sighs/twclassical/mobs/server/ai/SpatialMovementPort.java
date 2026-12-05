package cc.sighs.twclassical.mobs.server.ai;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.ai.MovementPorts;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.pathfinder.Path;
import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import net.minecraft.world.phys.Vec3;

/** Bounded movement for flight, swimming and climbing, charged to the encounter movement ledger. */
public final class SpatialMovementPort implements MovementPorts.Port {
    private final cc.sighs.tactiweave.platform.server.ai.GroundMovementPort ground = new cc.sighs.tactiweave.platform.server.ai.GroundMovementPort();
    private static final int SEARCH_LIMIT = 32;

    @Override public boolean flies(Mob actor) { return actor instanceof Vex || actor instanceof Ghast; }
    @Override public boolean climbs(Mob actor) { return actor instanceof Spider && actor.horizontalCollision; }

    @Override
    public boolean matches(Mob actor) {
        return actor instanceof Vex || actor instanceof Ghast || actor instanceof Guardian || actor instanceof Spider;
    }

    @Override
    public ActionIntent opportunity(LiveActorContext actor, StateView encounter, OperationRecord.Result previous) {
        if (actor.body() instanceof Spider spider && !spider.horizontalCollision) return ground.opportunity(actor, encounter, previous);
        if (previous != null || ((Mob) actor.body()).isNoAi() || actor.body().isPassenger()) return null;
        var member = encounter.members().get(actor.id());
        if (member == null || member.movementTicks() < 1) return null;
        var target = ((Mob) actor.body()).getTarget();
        if (target == null || !target.isAlive()) return null;
        var from = actor.body().position();
        if (actor.body() instanceof Ghast && !actor.body().hasLineOfSight(target)) {
            // Search locally without reading the current position of the hidden target.
            var offsets = List.of(new Vec3(4, 0, 0), new Vec3(0, 0, 4), new Vec3(-4, 0, 0),
                new Vec3(0, 0, -4), new Vec3(0, 3, 0));
            int first = Math.floorMod(encounter.round(), offsets.size());
            for (int i = 0; i < offsets.size(); i++) {
                var next = from.add(offsets.get((first + i) % offsets.size()));
                if (clear(actor, encounter, next)) return movement(encounter, next);
            }
            return null;
        }
        if (!actor.body().hasLineOfSight(target) || !encounter.members().containsKey(target.getUUID())) return null;
        var to = target.position();
        var delta = to.subtract(from);
        double distance = delta.length();
        double desired = actor.body() instanceof Guardian ? 10 : 3;
        if (distance > SEARCH_LIMIT || distance < .01) return null;
        double step = distance - desired;
        if (Math.abs(step) <= 1 || step < 0 && !(actor.body() instanceof Guardian)) return null;
        var next = from.add(delta.normalize().scale(Math.clamp(step, -4, 4)));
        if (!(actor.body() instanceof Vex) && !clear(actor, encounter, next)) return null;
        return movement(encounter, next);
    }

    private static boolean clear(LiveActorContext actor, StateView state, Vec3 point) {
        var delta = point.subtract(actor.body().position());
        var box = actor.body().getBoundingBox().expandTowards(delta);
        return state.region().containsPoint(point.x, point.y, point.z)
            && LoadedChunks.covers(actor.level(), BlockPos.containing(box.minX, box.minY, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))
            && actor.level().getWorldBorder().isWithinBounds(BlockPos.containing(point))
            && (!(actor.body() instanceof Guardian) || actor.level().getFluidState(BlockPos.containing(point)).is(FluidTags.WATER))
            && actor.level().noCollision(actor.body(), box);
    }

    private static ActionIntent movement(StateView encounter, Vec3 next) {
        var cell = MinecraftCoordinates.cell(BlockPos.containing(next));
        return new ActionIntent("dndturn:move", ActionIntent.Capability.MOVE,
            new ActionIntent.Target(ActionIntent.TargetKind.GROUND, encounter.region().dimension(),
                null, cell, -1, 0, 0, 0), GrantEvidence.basic());
    }

    @Override
    public List<GridCell> plan(LiveActorContext actor, StateView encounter, ActionIntent intent,
                               GridCell target, Runnable probeBudget) {
        if (actor.body() instanceof Spider spider && !spider.horizontalCollision) return ground.plan(actor, encounter, intent, target, probeBudget);
        var start = MinecraftCoordinates.cell(actor.body().blockPosition());
        var cells = new ArrayList<GridCell>();
        int dx = Integer.signum(target.x() - start.x());
        int dy = Integer.signum(target.y() - start.y());
        int dz = Integer.signum(target.z() - start.z());
        int x = start.x(), y = start.y(), z = start.z();
        int guard = 0;
        while ((x != target.x() || y != target.y() || z != target.z()) && guard++ < 4096) {
            probeBudget.run();
            if (x != target.x()) x += dx;
            else if (z != target.z()) z += dz;
            else if (y != target.y()) y += dy;
            if (!(actor.body() instanceof Vex) && !clear(actor, encounter, new Vec3(x + .5, y, z + .5)))
                throw new IllegalStateException("flight corridor unavailable");
            cells.add(new GridCell(x, y, z));
        }
        if (x != target.x() || y != target.y() || z != target.z()) throw new IllegalStateException("flight plan budget exceeded");
        return cells;
    }

    @Override
    public MovementPorts.Driver start(Mob actor, GridCell destination) {
        if (!matches(actor)) throw new IllegalStateException("flying navigation unsupported");
        if (actor instanceof Spider && !actor.horizontalCollision) return ground.start(actor, destination);
        Vec3 goal = new Vec3(destination.x() + .5, destination.y(), destination.z() + .5);
        if (actor instanceof Guardian || actor instanceof Spider) {
            if (!actor.getNavigation().moveTo(goal.x, goal.y, goal.z, 0, 1))
                throw new IllegalStateException("no native path to tactical destination");
            Path path = actor.getNavigation().getPath();
            return new MovementPorts.Driver() {
                public boolean owns(Mob mob) { return mob == actor && mob.getNavigation().getPath() == path; }
                public boolean done(Mob mob) { return !owns(mob) || mob.getNavigation().isDone(); }
                public int nextStepBudget(Mob mob) { return done(mob) ? -1 : 2; }
                public void release(Mob mob) { if (owns(mob)) mob.getNavigation().stop(); }
            };
        }
        actor.getMoveControl().setWantedPosition(goal.x, goal.y, goal.z, 1.0);
        final boolean[] active = {true};
        return new MovementPorts.Driver() {
            public boolean owns(Mob mob) { return active[0] && mob == actor; }
            public boolean done(Mob mob) {
                return !owns(mob) || mob.isRemoved() || !mob.isAlive()
                    || mob.position().distanceTo(goal) < .75;
            }
            public int nextStepBudget(Mob mob) {
                if (!owns(mob)) return -1;
                double distance = mob.position().distanceTo(goal);
                return distance < .75 ? -1 : distance > 2 ? 2 : 1;
            }
            public void release(Mob mob) { active[0] = false; }
        };
    }
}

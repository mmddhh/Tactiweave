package cc.sighs.dndturn.platform.server.ai;
import cc.sighs.dndturn.domain.encounter.StateView;

import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.spatial.MinecraftCoordinates;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.util.GoalUtils;
import net.minecraft.world.entity.ai.util.RandomPos;

/** Audited .84 geometry sampler; emits proposals, never starts Navigation. */
final class MinecraftMovementOpportunities {
    private MinecraftMovementOpportunities() {}
        static ActionIntent movement(LiveActorContext actor, StateView state, OperationRecord.Result previous) {
            if (previous != null) {
                var intent = previous.snapshot().intent();
                if (intent == null || previous.outcome() != OperationRecord.Outcome.COMPLETED
                        || intent.capability() != ActionIntent.Capability.ATTACK || intent.target().entity() == null
                        || state.members().get(actor.id()).action()
                        || !(actor.body().getMainHandItem().getItem() instanceof net.minecraft.world.item.ProjectileWeaponItem)
                        || !(actor.level().getEntity(intent.target().entity()) instanceof net.minecraft.world.entity.LivingEntity threat)
                        || !threat.isAlive() || threat.isInvisible() || !actor.body().hasLineOfSight(threat)
                        || actor.body().distanceToSqr(threat) > 6.25) return null;
                return withdraw(actor, state, threat);
            }
            var mob = (PathfinderMob)actor.body();
            if (mob.isNoAi() || mob.isPassenger() || mob.hasControllingPassenger() || state.members().get(actor.id()).movementTicks() < 1) return null;
            var origin = mob.blockPosition();
            if (!actor.level().hasChunksAt(origin.offset(-10, -7, -10), origin.offset(10, 7, 10))) return null;
            var path = mob.getNavigation().getPath();
            var end = path == null || mob.getNavigation().isDone() ? null : path.getEndNode();
            var position = end == null ? stroll(actor, state, mob) : new net.minecraft.world.phys.Vec3(end.x + .5, end.y, end.z + .5);
            if (position == null || position.distanceToSqr(mob.position()) < 1
                    || position.distanceToSqr(mob.position()) > 16) {
                var world = new cc.sighs.dndturn.platform.spatial.MinecraftCellProbe(actor.level(), mob, state.region());
                position = null;
                for (var face : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    var candidate = origin.relative(face, 2);
                    if (world.canOccupy(MinecraftCoordinates.cell(candidate))) {
                        position = candidate.getBottomCenter();
                        break;
                    }
                }
                if (position == null) return null;
            }
            var cell = MinecraftCoordinates.cell(net.minecraft.core.BlockPos.containing(position));
            return new ActionIntent("dndturn:move", 1, ActionIntent.Capability.MOVE,
                new ActionIntent.Target(ActionIntent.TargetKind.GROUND, state.region().dimension(), null, cell, -1, 0, 0, 0), GrantEvidence.basic());
        }
        private static ActionIntent withdraw(LiveActorContext actor, StateView state,
                                             net.minecraft.world.entity.LivingEntity threat) {
            var probe = new cc.sighs.dndturn.platform.spatial.MinecraftCellProbe(actor.level(), actor.body(), state.region());
            var start = MinecraftCoordinates.cell(actor.body().blockPosition());
            var best = start;
            double gap = actor.body().distanceToSqr(threat);
            int steps = Math.min(3, state.members().get(actor.id()).movementTicks() / 4);
            for (var face : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var previous = start;
                for (int step = 1; step <= steps; step++) {
                    var pos = actor.body().blockPosition().relative(face, step);
                    var cell = MinecraftCoordinates.cell(pos);
                    var center = pos.getBottomCenter();
                    if (!state.region().containsPoint(center.x, center.y, center.z)
                            || probe.traversalCost(previous, cell) == 0
                            || !actor.level().getFluidState(pos).isEmpty()) break;
                    previous = cell;
                    var eye = center.add(0, actor.body().getEyeHeight(), 0);
                    double distance = threat.distanceToSqr(center);
                    if (distance <= gap || distance > 36 || actor.level().clip(new net.minecraft.world.level.ClipContext(
                            eye, threat.getEyePosition(), net.minecraft.world.level.ClipContext.Block.COLLIDER,
                            net.minecraft.world.level.ClipContext.Fluid.NONE, actor.body())).getType()
                            != net.minecraft.world.phys.HitResult.Type.MISS) continue;
                    gap = distance;
                    best = cell;
                }
            }
            if (best.equals(start)) return null;
            return new ActionIntent("dndturn:move", 1, ActionIntent.Capability.MOVE,
                    new ActionIntent.Target(ActionIntent.TargetKind.GROUND, state.region().dimension(), null,
                            best, -1, 0, 0, 0), GrantEvidence.basic());
        }
        /** Same bounded ten-candidate sampler as .84 DefaultRandomPos, with decision-owned entropy.
         * Re-evaluation cannot advance the entity's combat/vanilla random stream. */
        private static net.minecraft.world.phys.Vec3 stroll(LiveActorContext actor, StateView state, PathfinderMob mob) {
            long seed = actor.id().getMostSignificantBits() ^ actor.id().getLeastSignificantBits()
                ^ state.id().getMostSignificantBits() ^ Long.rotateLeft(state.round(), 23);
            RandomSource random = RandomSource.create(seed);
            boolean restrict = GoalUtils.mobRestricted(mob, 10);
            return RandomPos.generateRandomPos(mob, () -> {
                var direction = RandomPos.generateRandomDirection(random, 10, 7);
                var pos = RandomPos.generateRandomPosTowardDirection(mob, 10, random, direction);
                if (!actor.level().hasChunkAt(pos) || GoalUtils.isOutsideLimits(pos, mob)
                    || GoalUtils.isRestricted(restrict, mob, pos) || GoalUtils.isNotStable(mob.getNavigation(), pos)
                    || GoalUtils.hasMalus(mob, pos)) return null;
                return pos;
            });
        }
}

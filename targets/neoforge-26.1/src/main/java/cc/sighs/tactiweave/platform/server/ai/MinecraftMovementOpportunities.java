package cc.sighs.tactiweave.platform.server.ai;
import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import cc.sighs.tactiweave.domain.encounter.StateView;

import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.util.GoalUtils;
import net.minecraft.world.entity.ai.util.RandomPos;

/** Audited .84 geometry sampler; emits proposals, never starts Navigation. */
final class MinecraftMovementOpportunities {
    private MinecraftMovementOpportunities() {}
        static ActionIntent movement(LiveActorContext actor, StateView state, OperationRecord.Result previous) {
            if (previous != null) return null;
            var mob = (PathfinderMob)actor.body();
            if (mob.isNoAi() || mob.isPassenger() || mob.hasControllingPassenger() || state.members().get(actor.id()).movementTicks() < 1) return null;
            var origin = mob.blockPosition();
            if (!LoadedChunks.covers(actor.level(), origin.offset(-10, -7, -10), origin.offset(10, 7, 10))) return null;
            var path = mob.getNavigation().getPath();
            var end = path == null || mob.getNavigation().isDone() ? null : path.getEndNode();
            var position = end == null ? stroll(actor, state, mob) : new net.minecraft.world.phys.Vec3(end.x + .5, end.y, end.z + .5);
            if (position == null) return null;
            var cell = MinecraftCoordinates.cell(net.minecraft.core.BlockPos.containing(position));
            return new ActionIntent("dndturn:move", 1, ActionIntent.Capability.MOVE,
                new ActionIntent.Target(ActionIntent.TargetKind.GROUND, state.region().dimension(), null, cell, -1, 0, 0, 0), GrantEvidence.basic());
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
                if (!LoadedChunks.contains(actor.level(), pos) || GoalUtils.isOutsideLimits(pos, mob)
                    || GoalUtils.isRestricted(restrict, mob, pos) || GoalUtils.isNotStable(mob.getNavigation(), pos)
                    || GoalUtils.hasMalus(mob, pos)) return null;
                return pos;
            });
        }
}

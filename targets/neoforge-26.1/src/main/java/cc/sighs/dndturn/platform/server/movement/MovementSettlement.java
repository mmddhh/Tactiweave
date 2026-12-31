package cc.sighs.dndturn.platform.server.movement;

import cc.sighs.dndturn.domain.encounter.StateView;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.projection.PresentationState;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.phys.AABB;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator.*;

final class MovementSettlement {
    private final MovementExecutionCoordinator coordinator;

    MovementSettlement(MovementExecutionCoordinator owner) { this.coordinator = owner; }

    static int observedMoveCost(boolean water, boolean jumped) {
        return (water ? 2 : 1) + (jumped ? 1 : 0);
    }

    /** -1 means the body cannot be checked without loading terrain; never authorize it. */
    static int waterInLoadedBody(ServerLevel level, AABB body) {
        BlockPos min = BlockPos.containing(body.minX, body.minY, body.minZ);
        BlockPos max = BlockPos.containing(body.maxX - 1.0E-7,
            body.maxY - 1.0E-7, body.maxZ - 1.0E-7);
        long width = (long) max.getX() - min.getX() + 1;
        long height = (long) max.getY() - min.getY() + 1;
        long depth = (long) max.getZ() - min.getZ() + 1;
        if (width < 1 || width > 4 || height < 1 || height > 4
            || depth < 1 || depth > 4 || width * height * depth > 32) return -1;
        boolean water = false;
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            if (!level.hasChunkAt(pos)) return -1;
            water |= level.getFluidState(pos).is(FluidTags.WATER);
        }
        return water ? 1 : 0;
    }

    void settleMoveTick(PlayerMoveLease lease) {
        if (!lease.moved || coordinator.playerMovement.playerMoves.get(lease.playerId) != lease) return;
        StateView state = coordinator.engine.stateView(lease.encounterId);
        int remaining = state.members().get(lease.playerId).movementTicks();
        int cost = lease.mixedTick ? 0 : lease.baseCost + (lease.jumped ? 1 : 0);
        if (cost > remaining) throw new IllegalStateException("observed movement exceeded authorized budget");
        boolean terminal = remaining == cost;
        coordinator.engine.publish(lease.encounterId, lease.operationId, lease.nextStep,
            terminal ? OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.ACCEPTED,
            (lease.mixedTick ? "mixed active/forced displacement, contribution unproven: "
                + lease.forcedCause + " at server tick "
                : "vanilla player displacement at server tick ") + lease.observedTick,
            cost, 0, terminal);
        var presentationActor = coordinator.server.getPlayerList().getPlayer(lease.playerId);
        if (presentationActor != null) coordinator.host.movement(presentationActor, new PresentationState.Movement(
            lease.operationId, lease.nextStep, ++coordinator.presentationMovementSequence,
            lease.mixedTick ? PresentationState.Motion.MIXED : PresentationState.Motion.ACTIVE,
            lease.mixedTick ? 0 : lease.presentationHorizontal));
        lease.presentationHorizontal = 0;
        lease.nextStep++;
        lease.observedSteps++;
        lease.spentTicks += cost;
        lease.moved = false;
        lease.mixedTick = false;
        lease.forcedCause = null;
        lease.baseCost = 0;
        lease.jumped = false;
        if (terminal) coordinator.playerMovement.playerMoves.remove(lease.playerId);
        coordinator.host.sync(coordinator.engine.stateView(lease.encounterId));
        if (terminal) coordinator.host.syncBodyStateTransitions();
    }
}

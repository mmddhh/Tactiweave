package cc.sighs.dndturn.platform.server.movement;

import cc.sighs.dndturn.domain.encounter.StateView;

import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator.*;

final class PlayerMovement {
    private final MovementExecutionCoordinator coordinator;

    PlayerMovement(MovementExecutionCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, PlayerMoveLease> playerMoves = new HashMap<>();

    boolean hasPlayerMoveLease(UUID playerId) { return playerMoves.containsKey(playerId); }

    OperationRecord.Result beginPlayerMove(ServerPlayer actor, UUID operationId,
                                                                 long expectedVersion) {
        coordinator.requireThread();
        Objects.requireNonNull(operationId);
        UUID encounterId = coordinator.engine.encounterOf(actor.getUUID());
        if (encounterId == null) throw new IllegalStateException("player is not a member");
        OperationRecord.Result previous = coordinator.engine.resultFor(encounterId, operationId);
        if (previous != null) {
            if (previous.snapshot().kind() != OperationRecord.Kind.MOVE
                || !previous.snapshot().owner().equals(actor.getUUID())
                || previous.snapshot().encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return previous;
        }
        OperationRecord.Snapshot pending = coordinator.engine.pendingOperation(encounterId, operationId);
        if (pending != null) {
            if (pending.kind() != OperationRecord.Kind.MOVE
                || !pending.owner().equals(actor.getUUID())
                || pending.encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return null;
        }
        StateView state = coordinator.engine.stateView(encounterId);
        if (state.version() != expectedVersion || (state.phase() != EncounterPhase.ACTIVE && state.phase() != EncounterPhase.CANDIDATE)
            || !actor.getUUID().equals(state.current()) || unsupportedPlayerMovement(actor)
            || !state.region().dimension().equals(actor.level().dimension().identifier().toString())
            || state.members().get(actor.getUUID()).movementTicks() < 1
            || playerMoves.containsKey(actor.getUUID()))
            throw new IllegalStateException("player movement is not authorized in this phase");
        BlockPos pos = actor.blockPosition();
        OperationRecord.Snapshot snapshot = coordinator.host.operationSnapshot(operationId, null,
            encounterId, actor.getUUID(), actor.getUUID(), null, coordinator.host.clock(),
            expectedVersion, new GridCell(pos.getX(), pos.getY(), pos.getZ()), null,
            OperationRecord.Kind.MOVE);
        if (!coordinator.engine.beginOperation(snapshot)) throw new IllegalStateException("movement operation rejected");
        playerMoves.put(actor.getUUID(), new PlayerMoveLease(encounterId, operationId, actor.getUUID()));
        coordinator.host.sync(coordinator.engine.stateView(encounterId));
        coordinator.host.syncBodyStateTransitions();
        return null; // Accepted operation has no terminal result until observed movement is settled.
    }

    boolean preparePlayerMovePacket(ServerPlayer actor, ServerboundMovePlayerPacket packet,
                                           boolean correctionPending) {
        coordinator.requireThread();
        PlayerMoveLease lease = playerMoves.get(actor.getUUID());
        if (lease == null || !packet.hasPosition()) return true;
        if (unsupportedPlayerMovement(actor)) {
            if (lease.moved && lease.observedTick == coordinator.host.clock())
                lease.mixedTick = true;
            closePlayerMove(lease, "special movement mode has no active movement permit");
            return correctionPending || actor.isChangingDimension();
        }
        long tick = coordinator.host.clock();
        if (lease.moved && lease.observedTick != tick) coordinator.movementSettlement.settleMoveTick(lease);
        if (playerMoves.get(actor.getUUID()) != lease) return false;
        Vec3 before = actor.position();
        double wantedX = packet.getX(before.x), wantedY = packet.getY(before.y), wantedZ = packet.getZ(before.z);
        if (!Double.isFinite(wantedX) || !Double.isFinite(wantedY) || !Double.isFinite(wantedZ))
            return true; // Vanilla rejects invalid packet coordinates before any world movement.
        if (!coordinator.host.allowsMove(actor, new Vec3(wantedX, wantedY, wantedZ))) return false;
        boolean horizontal = Math.abs(wantedX - before.x) > 1.0E-5
                || Math.abs(wantedZ - before.z) > 1.0E-5;
        boolean rising = actor.onGround() && wantedY > before.y + 0.05;
        boolean verticalWater = (actor.isInWater() || actor.getFluidHeight(FluidTags.WATER) > 0)
            && Math.abs(wantedY - before.y) > 1.0E-5;
        if (correctionPending || actor.isChangingDimension()
            || coordinator.forcedMovement.availableForce(actor.getUUID(), tick) != null
            || (!horizontal && !rising && !verticalWater)) return true;
        AABB proposedBody = actor.getBoundingBox().move(
            wantedX - before.x, wantedY - before.y, wantedZ - before.z);
        int proposedWater = MovementSettlement.waterInLoadedBody(actor.level(), proposedBody);
        if (proposedWater < 0) {
            closePlayerMove(lease);
            return false;
        }
        boolean water = actor.isInWater() || proposedWater > 0;
        int required = Math.max(lease.baseCost, water ? 2 : 1)
            + (lease.jumped || rising ? 1 : 0);
        if (coordinator.engine.stateView(lease.encounterId).members().get(lease.playerId).movementTicks() >= required)
            return true;
        closePlayerMove(lease);
        return false;
    }

    void observePlayerMovePacket(ServerPlayer actor, Vec3 before, boolean hasPosition,
                                        boolean groundedBefore, boolean waterBefore,
                                        boolean correctionPending) {
        coordinator.requireThread();
        PlayerMoveLease lease = playerMoves.get(actor.getUUID());
        if (lease != null && unsupportedPlayerMovement(actor)) {
            if (lease.moved && lease.observedTick == coordinator.host.clock())
                lease.mixedTick = true;
            closePlayerMove(lease, "special movement mode has no active movement permit");
            return;
        }
        if (lease == null || !hasPosition || before.distanceToSqr(actor.position()) <= 1.0E-10) return;
        long tick = coordinator.host.clock();
        if (lease.moved && lease.observedTick != tick) coordinator.movementSettlement.settleMoveTick(lease);
        if (playerMoves.get(actor.getUUID()) != lease) return;
        ForcedMovementEvidence force = coordinator.forcedMovement.availableForce(actor.getUUID(), tick);
        if (correctionPending || force != null || actor.isChangingDimension()) {
            // A position packet cannot separate intentional input from this forced move.
            // If an active packet also moved the player this tick, neither contribution is charged.
            if (lease.observedTick != tick) lease.mixedTick = false;
            lease.observedTick = tick;
            lease.mixedTick = true;
            lease.moved = true;
            lease.forcedCause = force == null
                ? correctionPending ? "vanilla pending teleport correction" : "dimension correction"
                : force.description();
            if (force != null) force.classifiedTick = tick;
            return;
        }
        boolean horizontalDisplacement = Math.abs(actor.getX() - before.x) > 1.0E-5
            || Math.abs(actor.getZ() - before.z) > 1.0E-5;
        boolean jumped = groundedBefore && !actor.onGround()
            && actor.getY() > before.y + 0.05;
        boolean verticalWater = (waterBefore || actor.isInWater())
            && Math.abs(actor.getY() - before.y) > 1.0E-5;
        if (!jumped && !verticalWater && !horizontalDisplacement) return;
        if (lease.observedTick != tick) lease.mixedTick = false;
        if (lease.observedTick != tick) lease.forcedCause = null;
        lease.observedTick = tick;
        lease.moved = true;
        lease.presentationHorizontal += actor.position().subtract(before).horizontalDistance();
        lease.baseCost = Math.max(lease.baseCost, waterBefore || actor.isInWater()
            || MovementSettlement.waterInLoadedBody(actor.level(), actor.getBoundingBox()) != 0 ? 2 : 1);
        lease.jumped |= jumped;
    }

    static boolean unsupportedPlayerMovement(ServerPlayer player) {
        return player.isPassenger() || player.isFallFlying() || player.isAutoSpinAttack()
            || player.getAbilities().flying;
    }

    OperationRecord.Result finishPlayerMove(ServerPlayer actor) {
        coordinator.requireThread();
        PlayerMoveLease lease = playerMoves.get(actor.getUUID());
        if (lease == null) throw new IllegalStateException("no active player movement operation");
        return closePlayerMove(lease);
    }

    /** Settle the observed tick before releasing the operation, including lifecycle exits. */
    OperationRecord.Result closePlayerMove(PlayerMoveLease lease) {
        return closePlayerMove(lease, "movement finished");
    }

    OperationRecord.Result closePlayerMove(PlayerMoveLease lease, String reason) {
        OperationRecord.Result terminal = coordinator.engine.resultFor(lease.encounterId, lease.operationId);
        if (terminal != null) { playerMoves.remove(lease.playerId, lease); return terminal; }
        if (lease.moved) coordinator.movementSettlement.settleMoveTick(lease);
        if (playerMoves.get(lease.playerId) != lease)
            return coordinator.engine.resultFor(lease.encounterId, lease.operationId);
        OperationRecord.Result result = coordinator.engine.publish(lease.encounterId, lease.operationId,
            lease.nextStep, lease.observedSteps == 0 ? OperationRecord.Outcome.REJECTED
                : OperationRecord.Outcome.COMPLETED,
            reason + "; observed displacement ticks=" + lease.observedSteps
                + "; movement cost=" + lease.spentTicks,
            0, 0, true);
        playerMoves.remove(lease.playerId);
        coordinator.host.reanchor(lease.encounterId);
        coordinator.host.sync(coordinator.engine.stateView(lease.encounterId));
        coordinator.host.syncBodyStateTransitions();
        return result;
    }

    UUID playerOperation(UUID owner) {
        var lease = playerMoves.get(owner); return lease == null ? null : lease.operationId;
    }
}

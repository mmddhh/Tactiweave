package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.encounter.StateView;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator;
import cc.sighs.dndturn.domain.actor.TriggeredAbilityInvocation;
import cc.sighs.dndturn.domain.effect.EffectDefinition;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

final class TurnCommands {
    private final CombatActionExecution coordinator;

    TurnCommands(CombatActionExecution owner) { this.coordinator = owner; }

    OperationRecord.Result endTurn(UUID encounterId, ServerPlayer actor,
                                          UUID operationId, long expectedVersion) {
        coordinator.requireThread();
        return endTurnAs(encounterId, actor.getUUID(), actor, operationId, expectedVersion);
    }

    OperationRecord.Result dash(ServerPlayer actor, UUID operationId,
                                                   long expectedVersion) {
        coordinator.requireThread();
        Objects.requireNonNull(operationId);
        UUID encounterId = coordinator.engine.encounterOf(actor.getUUID());
        if (encounterId == null)
            throw new IllegalStateException("DASH requires active membership");
        OperationRecord.Result previous = coordinator.engine.resultFor(encounterId, operationId);
        if (previous != null) {
            if (previous.snapshot().kind() != OperationRecord.Kind.DASH
                || !previous.snapshot().owner().equals(actor.getUUID())
                || previous.snapshot().encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return previous;
        }
        StateView state = coordinator.engine.stateView(encounterId);
        if (state.version() != expectedVersion || (state.phase() != EncounterPhase.ACTIVE && state.phase() != EncounterPhase.CANDIDATE)
            || !actor.getUUID().equals(state.current()) || MovementExecutionCoordinator.unsupportedPlayerMovement(actor)
            || coordinator.movement.hasPlayerMoveLease(actor.getUUID())
            || !state.region().dimension().equals(actor.level().dimension().identifier().toString())
            || !state.region().containsPoint(CombatActionExecution.pointOf(actor).x(), CombatActionExecution.pointOf(actor).y(), CombatActionExecution.pointOf(actor).z()))
            throw new IllegalStateException("DASH is not authorized in this phase or position");
        Math.addExact(expectedVersion, 2);
        BlockPos pos = actor.blockPosition();
        OperationRecord.Snapshot snapshot = coordinator.host.operationSnapshot(operationId, null,
            encounterId, actor.getUUID(), actor.getUUID(), null, coordinator.host.clock(),
            expectedVersion, new GridCell(pos.getX(), pos.getY(), pos.getZ()), null,
            OperationRecord.Kind.DASH);
        if (!coordinator.engine.beginOperation(snapshot)) throw new IllegalStateException("DASH action is unavailable");
        OperationRecord.Result result = coordinator.engine.publish(encounterId, operationId, 0,
            OperationRecord.Outcome.COMPLETED,
            "DASH granted " + coordinator.engine.roundTime(encounterId).ticks() + " movement ticks", 0, 0, true);
        coordinator.host.sync(coordinator.engine.stateView(encounterId));
        return result;
    }

    OperationRecord.Result defensiveAction(ServerPlayer actor, UUID operationId,
                                                               long expectedVersion,
                                                               OperationRecord.Kind kind) {
        coordinator.requireThread();
        Objects.requireNonNull(operationId);
        if (kind != OperationRecord.Kind.DODGE && kind != OperationRecord.Kind.DISENGAGE)
            throw new IllegalArgumentException("unsupported defensive action");
        UUID encounterId = coordinator.engine.encounterOf(actor.getUUID());
        if (encounterId == null)
            throw new IllegalStateException(kind + " requires active membership");
        OperationRecord.Result previous = coordinator.engine.resultFor(encounterId, operationId);
        if (previous != null) {
            if (previous.snapshot().kind() != kind
                || !previous.snapshot().owner().equals(actor.getUUID())
                || previous.snapshot().target() != null
                || previous.snapshot().encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return previous;
        }
        StateView state = coordinator.engine.stateView(encounterId);
        if (state.version() != expectedVersion || state.phase() != EncounterPhase.ACTIVE
            || !actor.getUUID().equals(state.current()) || coordinator.movement.hasPlayerMoveLease(actor.getUUID())
            || !state.region().dimension().equals(actor.level().dimension().identifier().toString())
            || !state.region().containsPoint(CombatActionExecution.pointOf(actor).x(), CombatActionExecution.pointOf(actor).y(), CombatActionExecution.pointOf(actor).z()))
            throw new IllegalStateException(kind + " is not authorized in this phase or position");
        Math.addExact(expectedVersion, 2);
        BlockPos pos = actor.blockPosition();
        OperationRecord.Snapshot snapshot = coordinator.host.operationSnapshot(operationId, null,
            encounterId, actor.getUUID(), actor.getUUID(), null, coordinator.host.clock(),
            expectedVersion, new GridCell(pos.getX(), pos.getY(), pos.getZ()), null, kind);
        if (!coordinator.engine.beginOperation(snapshot)) throw new IllegalStateException(kind + " action is unavailable");
        OperationRecord.Result result = coordinator.engine.publish(encounterId, operationId, 0,
            OperationRecord.Outcome.COMPLETED,
            kind == OperationRecord.Kind.DODGE ? "dodge until next own turn"
                : "disengage until end of this turn", 0, 0, true);
        coordinator.host.sync(coordinator.engine.stateView(encounterId));
        return result;
    }

    OperationRecord.Result endCurrentTurn(UUID encounterId,
                                                                UUID operationId, long expectedVersion) {
        coordinator.requireThread();
        OperationRecord.Result previous = coordinator.engine.resultFor(encounterId, operationId);
        if (previous != null) return matchingEndTurn(previous, previous.snapshot().owner(), expectedVersion);
        StateView state = coordinator.engine.stateView(encounterId);
        if (state.current() == null) throw new IllegalStateException("no current member in " + state.phase());
        Entity actor = null;
        for (ServerLevel level : coordinator.server.getAllLevels()) {
            actor = level.getEntity(state.current());
            if (actor != null) break;
        }
        if (actor == null) throw new IllegalStateException("current member is not loaded");
        return endTurnAs(encounterId, state.current(), actor, operationId, expectedVersion);
    }

    private OperationRecord.Result endTurnAs(UUID encounterId, UUID owner, Entity actor,
                                             UUID operationId, long expectedVersion) {
        Objects.requireNonNull(operationId);
        OperationRecord.Result previous = coordinator.engine.resultFor(encounterId, operationId);
        if (previous != null) return matchingEndTurn(previous, owner, expectedVersion);
        StateView state = coordinator.engine.stateView(encounterId);
        if (state.version() != expectedVersion) throw ActionFailure.staleEncounter();
        if (!actor.level().tickRateManager().runsNormally()) throw new IllegalStateException("global freeze holds turn settlement");
        if (coordinator.host.executions() != null && coordinator.host.executions().running(owner))
            throw new IllegalStateException("cancel the active plan before ending the turn");
        if (coordinator.host.executions() != null && coordinator.host.executions().controlFault(owner))
            throw new IllegalStateException("control release requires reconciliation before ending the turn");
        var pos = actor.blockPosition();
        OperationRecord.Snapshot snapshot = coordinator.host.operationSnapshot(operationId, null,
            encounterId, owner, owner, null, coordinator.host.clock(),
            state.version(), new GridCell(pos.getX(), pos.getY(), pos.getZ()), null,
            OperationRecord.Kind.END_TURN);
        if (!coordinator.engine.beginOperation(snapshot)) throw new IllegalStateException("end turn not authorized");
        coordinator.outcomes.enterOutcome();
        try {
        if(actor instanceof LivingEntity living) coordinator.vanillaEffects.settle(living,snapshot);
        if (state.phase() == EncounterPhase.CANDIDATE) {
            // A candidate turn boundary reviews every directed Mob target, including player turns.
            for (UUID sourceId : state.members().keySet()) {
                Entity found = coordinator.host.resolve(sourceId);
                if (!(found instanceof Mob mob)) continue;
                LivingEntity target = mob.getTarget();
                for (UUID memberId : state.members().keySet()) {
                    if (!memberId.equals(sourceId)) coordinator.engine.setHostile(encounterId, sourceId, memberId,
                        target != null && target.getUUID().equals(memberId));
                }
            }
        }
        coordinator.actorStates.advance(owner, EffectDefinition.Clock.TURN_END, operationId);
        if (actor instanceof LivingEntity living && living.isAlive())
            coordinator.triggers.drain(coordinator.actorStates.context(living), snapshot,
                    TriggeredAbilityInvocation.Timing.OWNER_TURN_END);
        OperationRecord.Result result = coordinator.engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.COMPLETED,
            "turn ended", 0, 0, true);
        return result;
        } catch(RuntimeException failure) {
            if(coordinator.engine.pendingOperation(encounterId,operationId)!=null)
                coordinator.engine.publish(encounterId,operationId,0,OperationRecord.Outcome.UNKNOWN,
                    "turn settlement uncertain; not replayed: "+failure.getClass().getSimpleName(),0,0,true);
            // Unknown native effects cannot be made safe by trying the boundary again.
            coordinator.outcomes.stop(encounterId);
            throw failure;
        } finally {
            coordinator.outcomes.exitOutcome();
            if(coordinator.outcomes.outcomeDepth()==0) {
                coordinator.outcomes.flushWorldOutcome();
            }
            if(coordinator.engine.encounterIds().contains(encounterId)) coordinator.host.sync(coordinator.engine.stateView(encounterId));
        }
    }

    private static OperationRecord.Result matchingEndTurn(OperationRecord.Result previous, UUID owner,
                                                           long expectedVersion) {
        if (previous.snapshot().kind() != OperationRecord.Kind.END_TURN
            || !previous.snapshot().owner().equals(owner)
            || previous.snapshot().encounterVersion() != expectedVersion)
            throw new IllegalStateException("operation ID payload conflict");
        return previous;
    }
}

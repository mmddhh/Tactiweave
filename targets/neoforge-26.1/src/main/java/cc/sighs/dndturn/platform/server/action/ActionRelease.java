package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import java.util.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator.*;

final class ActionRelease {
    private final ActionExecutionCoordinator coordinator;

    ActionRelease(ActionExecutionCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, Execution> releaseFaults = new LinkedHashMap<>();

    Execution releasing;

    private final Map<UUID, ReleaseReconciliation> releaseReconciliations = new HashMap<>();

    ReleaseReconciliation releaseReconciliation(UUID operation) { return releaseReconciliations.get(operation); }

    void release(LivingEntity player, Execution execution) {
        if (execution.released) return;
        if (execution.releaseAction == null) execution.releaseAction = execution.action;
        Execution previousRelease = releasing;
        releasing = execution;
        try {
            coordinator.movement.finishPlanMovement(execution.root.owner(), execution.movement);
            LivingEntity old = execution.endpoint == null ? null : execution.endpoint.get();
            boolean retired = old == null || old.isRemoved()
                || ((ServerLevel)old.level()).getEntity(old.getUUID()) != old && coordinator.server.getPlayerList().getPlayer(old.getUUID()) != old;
            if (!retired) {
                if (!execution.ownerInstance.equals(ActionExecutionCoordinator.instance(old)))
                    throw new IllegalStateException("owner instance unavailable; release requires recovery review");
                execution.behavior.release(coordinator, coordinator.actorStates.context(old), execution);
            }
            execution.released = true;
            if (!execution.releaseFailure.isEmpty()) {
                releaseReconciliations.put(execution.root.operationId(),
                    new ReleaseReconciliation(execution.root.operationId(), execution.ownerInstance, coordinator.evidence.planClock(), retired));
                coordinator.evidence.recordReleaseReconciliation(execution.root.operationId(), retired);
            }
            releaseFaults.remove(execution.root.owner(), execution);
            if (execution.endpoint != null) execution.endpoint.clear();
        } catch (RuntimeException failure) {
            execution.releaseFailure = "control release failed: " + failure.getClass().getSimpleName();
            if (execution.releaseCause == null) execution.releaseCause = failure;
            else if (execution.releaseCause != failure) execution.releaseCause.addSuppressed(failure);
            releaseFaults.put(execution.root.owner(), execution);
        } finally {
            releasing = previousRelease;
        }
    }

    void cancel(UUID owner, String reason) {
        Execution execution = coordinator.executions.get(owner);
        if (execution == null) return;
        if (coordinator.processes.find(execution.root.operationId()) != null)
            coordinator.processes.requestCancel(execution.root.operationId());
        LivingEntity player = coordinator.resolve(owner);
        boolean sustainedUse = player != null && player.isUsingItem();
        if (player != null && execution.ownerInstance.equals(ActionExecutionCoordinator.instance(player))) try { execution.behavior.requestCancel(coordinator, coordinator.actorStates.context(player), execution); }
        catch (RuntimeException failure) {
            execution.releaseFailure = "cancel request failed: " + failure.getClass().getSimpleName();
            releaseFaults.put(owner, execution);
        }
        release(player, execution);
        if (execution.action != null && coordinator.engine.encounterIds().contains(execution.root.encounterId())
            && coordinator.engine.pendingOperation(execution.root.encounterId(), execution.action) != null) {
            coordinator.engine.publish(execution.root.encounterId(), execution.action, execution.actionStep++, OperationRecord.Outcome.INTERRUPTED,
                reason == null ? "interrupted" : reason, 0, 0, true);
            if (sustainedUse)
                coordinator.engine.refundUseAction(execution.root.encounterId(), execution.root.owner());
            execution.action = null;
        }
        coordinator.actionSettlement.finish(player, execution, OperationRecord.Outcome.INTERRUPTED, reason == null ? "interrupted" : reason);
    }

    void prepareShutdown() {
        if (!coordinator.server.isSameThread()) throw new IllegalStateException("shutdown requires server thread");
        coordinator.closing = true;
        coordinator.slotSelections.clear(); coordinator.abilityDiscovery.clear(); coordinator.containers.clear();
        RuntimeException failure = null;
        for (var execution : List.copyOf(coordinator.executions.values())) {
            try {
                // Sampling must not advance the resumable phase, even if checkpointing fails.
                coordinator.actionSettlement.captureFinalObservation(coordinator.resolve(execution.root.owner()), execution);
                coordinator.actionSettlement.checkpoint(execution);
            }
            catch (RuntimeException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        }
        if (failure != null) throw failure;
    }

    void shutdown() {
        if (!coordinator.server.isSameThread()) throw new IllegalStateException("shutdown requires server thread");
        coordinator.closing = true;
        var pending = new LinkedHashSet<>(coordinator.executions.values()); pending.addAll(releaseFaults.values());
        RuntimeException failure = null;
        try {
            for (var execution : pending) {
                try {
                    release(coordinator.resolve(execution.root.owner()), execution);
                    coordinator.actionSettlement.checkpoint(execution);
                    if (!execution.released) {
                        coordinator.evidence.recordReleaseFailure(execution.root.operationId(), execution.releaseFailure);
                        throw execution.releaseCause == null ? new IllegalStateException(execution.releaseFailure) : execution.releaseCause;
                    }
                } catch (RuntimeException error) { if (failure == null) failure = error; else if (failure != error) failure.addSuppressed(error); }
                finally { if (execution.endpoint != null) execution.endpoint.clear(); }
            }
        } finally { coordinator.executions.clear(); releaseFaults.clear(); releaseReconciliations.clear(); coordinator.slotSelections.clear(); coordinator.abilityDiscovery.clear(); coordinator.containers.clear(); }
        if (failure != null) throw failure;
    }
}

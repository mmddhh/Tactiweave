package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;

import cc.sighs.dndturn.domain.ability.ProcessState;
import cc.sighs.dndturn.platform.server.ability.NativeObservations;

import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.ExecutionConclusion;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.observation.ItemStackFingerprint;
import cc.sighs.dndturn.platform.server.actor.ActorEquipment;
import cc.sighs.dndturn.platform.server.control.VanillaInputPolicy;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator.*;

final class ActionSettlement {
    private final ActionExecutionCoordinator coordinator;

    ActionSettlement(ActionExecutionCoordinator owner) { this.coordinator = owner; }

    void accept(LivingEntity player, Execution execution, String reason) {
        DebugDiagnostics.log("BEHAVIOR_ACCEPTED", () -> "op=" + execution.root.operationId()
            + " child=" + execution.action + " reason=" + reason);
        coordinator.engine.publish(execution.root.encounterId(), execution.action, execution.actionStep++, OperationRecord.Outcome.ACCEPTED, reason, 0, 0, false);
        coordinator.actionProjections.send(player, execution.root, null, true, reason);
    }

    void finishAction(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        coordinator.worldOutcomes.completeWorldOutcome(() -> finishActionWithEffects(player, execution, outcome, reason));
    }

    private void finishActionWithEffects(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        if (player.isAlive() && !player.isRemoved())
            coordinator.effects.drainImmediateTriggers(coordinator.actorStates.context(player), execution.root.encounterId(), execution.action);
        observe(player, execution);
        coordinator.actionRelease.release(player, execution);
        outcome = execution.aggregate(outcome);
        if (!execution.observationFailure.isEmpty()) outcome = OperationRecord.Outcome.UNKNOWN;
        coordinator.engine.publish(execution.root.encounterId(), execution.action, execution.actionStep++, outcome, reason, 0, execution.damage, true);
        execution.action = null;
        if (player instanceof ServerPlayer inventory) VanillaInputPolicy.correctInventory(inventory);
        finish(player, execution, outcome, reason);
    }

    void observeMenu(ServerPlayer player, Execution execution) {
        if (player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu)
            coordinator.containers.put(player.getUUID(), new ContainerPermit(execution.root.encounterId(),
                coordinator.engine.stateView(execution.root.encounterId()).round(), ActionExecutionCoordinator.pos(execution.targetCell), player.containerMenu.containerId));
        else if (player.containerMenu != player.inventoryMenu) player.closeContainer();
    }

    private void observe(LivingEntity player, Execution execution) {
        if (execution.before == null || execution.phase == AbilityCheckpoint.Phase.TERMINAL) return;
        captureFinalObservation(player, execution);
        execution.phase = AbilityCheckpoint.Phase.OBSERVE;
        checkpoint(execution);
    }

    void captureFinalObservation(LivingEntity player, Execution execution) {
        if (execution.before == null || execution.phase == AbilityCheckpoint.Phase.TERMINAL) return;
        try {
            if (player == null || !execution.root.owner().equals(player.getUUID())
                    || !execution.ownerInstance.equals(ActionExecutionCoordinator.instance(player)))
                throw new IllegalStateException("observation owner instance unavailable");
            execution.observed = AbilityObservations.capture(coordinator.actorStates.context(player), execution.root.intent(), execution.footprint, execution.observedSlots);
            execution.observed = withSpawns(execution.observed, execution);
            execution.nativeObservations = NativeObservations.REGISTRY.validate(
                    execution.behavior.observeNative(coordinator.actorStates.context(player), execution.root.operationId(), execution.root.intent()),
                    Set.of(), execution.root.operationId());
            NativeObservations.REGISTRY.validate(execution.nativeObservations,
                    execution.behavior.requiredObservations(), execution.root.operationId());
            execution.observationFailure = "";
        } catch (RuntimeException unavailable) {
            // Earlier confirmed samples remain useful, but cannot masquerade as final observation.
            execution.observationFailure = "final observation unavailable: " + unavailable.getClass().getSimpleName();
        }
    }

    private static AbilityCheckpoint.Sample withSpawns(AbilityCheckpoint.Sample sample, Execution execution) {
        return new AbilityCheckpoint.Sample(sample.items(), sample.blocks(), sample.bodies(), execution.spawned);
    }

    void confirmSourceChange(ServerPlayer player, Execution execution) {
        if (execution.root.intent().source().kind() != GrantEvidence.Kind.EQUIPMENT) return;
        String previous = execution.runningItemRevision == null ? execution.root.intent().source().item().revision() : execution.runningItemRevision;
        execution.runningEquipmentGeneration = ActorEquipment.generation(coordinator.actorStates.context(player), execution.root.intent().source().hand());
        String current = ItemStackFingerprint.revision(player, PlayerBehavior.stack(player, execution.root.intent()));
        if (current.equals(previous)) return;
        execution.sourceChange = new AbilityCheckpoint.SourceChange(execution.executionSteps, previous, current);
        execution.runningItemRevision = current;
        execution.observed = AbilityObservations.capture(coordinator.actorStates.context(player), execution.root.intent(), execution.footprint, execution.observedSlots);
        execution.observed = withSpawns(execution.observed, execution);
        checkpoint(execution);
    }

    void checkpoint(Execution e) {
        if (coordinator.processes.find(e.root.operationId()) == null)
            coordinator.processes.open(e.root.operationId(), e.behavior.processDefinition(),
                    new ProcessState.Owner(
                            ProcessState.Ownership.ACTOR, e.root.owner()),
                    e.root.operationId(), e.root.operationId(), e.root.encounterId(), e.ownerInstance,
                    coordinator.engine.roundTime(e.root.encounterId()).ticks(), e.phase.name());
        var terminal = e.phase == AbilityCheckpoint.Phase.TERMINAL ? coordinator.engine.resultFor(e.root.encounterId(), e.root.operationId()) : null;
        coordinator.processes.observe(e.root.operationId(), e.phase.name(), e.executionSteps,
                e.phase == AbilityCheckpoint.Phase.EXECUTE,
                !e.releaseFailure.isEmpty() ? ProcessState.Release.FAILED
                        : e.released ? ProcessState.Release.RELEASED
                        : ProcessState.Release.HELD,
                terminal == null ? null : terminal.outcome(), terminal == null ? e.releaseFailure : terminal.reason());
        coordinator.evidence.recordAbilityCheckpoint(new AbilityCheckpoint(e.root.operationId(), e.root.encounterId(), e.root.owner(),
            e.ownerInstance, e.root.intent(), e.phase, e.behavior.executionClock(), coordinator.evidence.planClock(), e.executionSteps, e.movement, e.action,
            e.before, e.observed, e.sourceChange, e.observationFailure, !e.releaseFailure.isEmpty() ? AbilityCheckpoint.Release.FAILED : e.released ? AbilityCheckpoint.Release.RELEASED : AbilityCheckpoint.Release.HELD,
            e.releaseFailure, e.ruleRequest, e.nativeObservations));
    }

    void finishAttack(LivingEntity player, Execution execution, OperationRecord.Result result) {
        if (!result.terminal() || !execution.root.operationId().equals(result.snapshot().parentId())
                || coordinator.executions.get(player.getUUID()) != execution) throw new IllegalStateException("attack parent changed");
        execution.damage += result.actualDamage();
        finish(player, execution, result.outcome(), result.reason());
    }

    void finish(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        var root = execution.root;
        observe(player, execution);
        outcome = execution.aggregate(outcome);
        if (!execution.observationFailure.isEmpty()) outcome = OperationRecord.Outcome.UNKNOWN;
        coordinator.actionRelease.release(player, execution);
        var conclusion = new ExecutionConclusion(outcome, execution.releaseFailure.isEmpty()
            ? ExecutionConclusion.Release.RELEASED : ExecutionConclusion.Release.FAILED, execution.releaseFailure);
        // Unknown world effects always require reconciliation, even when validation also failed.
        var failure = outcome == OperationRecord.Outcome.UNKNOWN ? ActionFailure.Details.UNKNOWN
            : !execution.releaseFailure.isEmpty()
                ? new ActionFailure.Details(ActionFailure.Code.CONTROL_FAULT, ActionFailure.Retry.RECOVERY_REVIEW)
            : execution.failure.code() != ActionFailure.Code.NONE ? execution.failure
            : outcome == OperationRecord.Outcome.REJECTED ? ActionFailure.Details.REJECTED : ActionFailure.Details.NONE;
        if (coordinator.engine.encounterIds().contains(root.encounterId()) && coordinator.engine.pendingOperation(root.encounterId(), root.operationId()) != null)
            coordinator.engine.publish(root.encounterId(), root.operationId(), 0, conclusion.outcome(), reason, 0, execution.damage, true, null, conclusion, failure);
        execution.phase = AbilityCheckpoint.Phase.TERMINAL;
        checkpoint(execution);
        coordinator.executions.remove(root.owner());
        var terminal = coordinator.engine.resultFor(root.encounterId(), root.operationId());
        var observedOutcome = outcome;
        DebugDiagnostics.log("TERMINAL", () -> "op=" + root.operationId() + " encounter=" + root.encounterId()
            + " actor=" + root.owner() + " worldOutcome=" + observedOutcome + " release=" + conclusion.release()
            + " outcome=" + (terminal == null ? "UNPUBLISHED" : terminal.outcome())
            + " failure=" + failure + " reason=" + (terminal == null ? "no authoritative result" : terminal.reason())
            + " movement=" + (terminal == null ? 0 : terminal.actualMovementTicks())
            + " damage=" + (terminal == null ? 0 : terminal.actualDamage()));
        if (terminal != null) reason = terminal.reason();
        if (player != null) { coordinator.actionProjections.resync(player, root.encounterId()); coordinator.actionProjections.send(player, root, null, false, reason); }
    }
}

package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.dndturn.platform.spatial.MinecraftCellProbe;

import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.spatial.AimGeometry;
import cc.sighs.dndturn.platform.spatial.PreviewPathfinder;
import java.util.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator.*;

final class PlanProgress {
    private final ActionExecutionCoordinator coordinator;

    PlanProgress(ActionExecutionCoordinator owner) { this.coordinator = owner; }

    void tick() {
        if (coordinator.closing) return;
        coordinator.slotSelections.expire();
        // Retry control cleanup only; immutable terminal evidence and world execution are never replayed.
        int cleanupBudget = Math.min(4, coordinator.actionRelease.releaseFaults.size());
        for (int i = 0; i < cleanupBudget; i++) {
            var entry = coordinator.actionRelease.releaseFaults.entrySet().iterator().next();
            Execution fault = entry.getValue();
            coordinator.actionRelease.releaseFaults.remove(entry.getKey());
            coordinator.actionRelease.release(fault.endpoint == null ? null : fault.endpoint.get(), fault);
            if (fault.released) coordinator.actionRelease.releaseFaults.remove(fault.root.owner(), fault);
        }
        if (coordinator.server.tickRateManager().isFrozen()) return;
        for (UUID owner : List.copyOf(coordinator.containers.keySet())) {
            ServerPlayer viewer = coordinator.server.getPlayerList().getPlayer(owner);
            if (viewer == null || !coordinator.mayUseContainer(viewer)) {
                var permit = coordinator.containers.remove(owner);
                if (viewer != null && viewer.containerMenu.containerId == permit.menu()) viewer.closeContainer();
            }
        }
        for (Execution execution : List.copyOf(coordinator.executions.values())) {
            LivingEntity player = coordinator.resolve(execution.root.owner());
            if (player == null) { coordinator.actionRelease.cancel(execution.root.owner(), "actor unavailable"); continue; }
            long age = coordinator.evidence.planClock() - execution.startedAt;
            // Only movement/approach may be force-terminated; actions complete normally.
            if (age >= coordinator.evidence.executionDeadlineTicks()
                && execution.phase == AbilityCheckpoint.Phase.APPROACH) {
                DebugDiagnostics.log("EXECUTION_DEADLINE", () -> "op=" + execution.root.operationId()
                    + " owner=" + execution.root.owner() + " age=" + age);
                coordinator.actionRelease.cancel(execution.root.owner(), "EXECUTION_DEADLINE");
                continue;
            }
            try {
                if (!execution.ownerInstance.equals(ActionExecutionCoordinator.instance(player))) throw new IllegalStateException("plan owner instance replaced");
                if (!execution.root.encounterId().equals(coordinator.engine.encounterOf(player.getUUID())) || !player.isAlive())
                    throw new IllegalStateException("plan owner left");
                if (coordinator.engine.pendingOperation(execution.root.encounterId(), execution.root.operationId()) == null)
                    throw new IllegalStateException("plan no longer pending");
                if (execution.targetInstance != null) {
                    var target = ((ServerLevel)player.level()).getEntity(execution.root.target());
                    if (target==null || !execution.targetInstance.equals(ActionExecutionCoordinator.entityInstance(target)))
                        throw ActionFailure.source("target instance replaced");
                }
                if (execution.action != null) {
                    tickAction(player, execution);
                    continue;
                }
                if (execution.movement == null) continue;
                var intent = execution.root.intent();
                coordinator.planAdmission.validate(player, intent, coordinator.engine.stateView(execution.root.encounterId()));
                if (!Objects.equals(execution.targetCell, ActionExecutionCoordinator.targetCell(player, intent))) throw new IllegalStateException("target moved");
                if (execution.routeStart != null && (!execution.routePose.equals(SelectedPositionPlanner.posture((ServerPlayer)player))
                    || execution.boundTargetPosition != null && !execution.boundTargetPosition.equals(((ServerLevel)player.level()).getEntity(intent.target().entity()).position())))
                    throw ActionFailure.source("preview movement dependencies changed");
                if (player instanceof Mob mob) {
                    coordinator.movement.observeMobPlanMovement(mob, execution.movement);
                    execution.observeApproach(mob.position());
                    var movementResult = coordinator.engine.resultFor(execution.root.encounterId(), execution.movement);
                    if (movementResult != null && movementResult.outcome() == OperationRecord.Outcome.UNKNOWN) {
                        coordinator.actionSettlement.finish(player, execution, OperationRecord.Outcome.UNKNOWN, movementResult.reason());
                        continue;
                    }
                    if (coordinator.canExecute(player, intent, player.position())) {
                        coordinator.movement.finishPlanMovement(player.getUUID(), execution.movement);
                        execution.movement = null;
                        execute(player, execution);
                    } else if (!coordinator.movement.hasMobMoveLease(player.getUUID())) throw new IllegalStateException("navigation ended before execution position");
                    continue;
                }
                GridCell next = ActionExecutionCoordinator.waypoint(execution);
                int advanced=0;
                while (next != null && advanced<3 && reachedWaypoint(player.position(),execution)) {
                    execution.cursor++;
                    advanced++;
                    next = ActionExecutionCoordinator.waypoint(execution);
                }
                if (advanced>0) coordinator.actionProjections.send(player, execution.root, next, true, "approaching");
                if (next == null) {
                    coordinator.movement.finishPlanMovement(player.getUUID(), execution.movement);
                    execution.movement = null;
                    execute(player, execution);
                } else {
                    if (!coordinator.movement.hasPlayerMoveLease(player.getUUID())) throw new IllegalStateException("movement budget exhausted");
                    var probe = new MinecraftCellProbe((ServerLevel)player.level(), player, coordinator.engine.stateView(execution.root.encounterId()).region());
                    GridCell current = ActionExecutionCoordinator.cell(player.blockPosition());
                    boolean valid;
                    if (execution.routeStart != null) {
                        var preciseProbe = new PreviewPathfinder((ServerPlayer)player, coordinator.engine.stateView(execution.root.encounterId()).region(),
                            () -> coordinator.admission.requireAbilityWork(player.getUUID(), execution.root.encounterId(), AbilityWorkBudget.Work.PROBE));
                        Vec3 from = execution.cursor == 0 ? execution.routeStart : routePoint(execution, execution.cursor - 1);
                        valid = preciseProbe.edge(from, routePoint(execution, execution.cursor));
                    } else valid = probe.canOccupy(next) && (current.equals(next) || probe.traversalCost(current, next) > 0);
                    if (!valid)
                        throw new IllegalStateException("path obstructed");
                    execution.stalled = player.position().distanceToSqr(execution.previous) < .0001 ? execution.stalled + 1 : 0;
                    execution.previous = player.position();
                    if (execution.stalled >= 100) throw new IllegalStateException("movement stalled");
                }
            } catch (RuntimeException error) {
                DebugDiagnostics.log("EXECUTION_FAILURE", () -> "op=" + execution.root.operationId()
                    + " child=" + execution.action + " phase=" + execution.phase
                    + " failure=" + ActionFailure.classify(error) + " reason=" + error.getMessage());
                execution.failure = ActionFailure.classify(error);
                if (execution.action != null) coordinator.actionSettlement.finishAction(player, execution, OperationRecord.Outcome.UNKNOWN, "behavior step outcome uncertain: " + error.getMessage());
                else coordinator.actionRelease.cancel(execution.root.owner(), error.getMessage());
            }
        }
    }

    void execute(LivingEntity player, Execution execution) {
        try (var impact = TacticalImpact.enter(coordinator, coordinator.actorStates.context(player), execution);
             var applications = coordinator.effects.applications(() -> execution.action == null ? null : coordinator.engine.pendingOperation(execution.root.encounterId(), execution.action), List.of(player))) {
        var root = execution.root;
        var intent = root.intent();
        coordinator.planAdmission.validate(player, intent, coordinator.engine.stateView(root.encounterId()));
        if (!coordinator.canExecute(player, intent, player.position())) throw new IllegalStateException("execution position invalidated");
        if (!execution.blockState.isEmpty() && !execution.blockState.equals(player.level().getBlockState(ActionExecutionCoordinator.pos(execution.targetCell)).toString()))
            throw new IllegalStateException("target block changed");
        var behavior = execution.behavior;
        var actor = coordinator.actorStates.context(player);
        // Only the audited pose update precedes sampling. Arbitrary prepare hooks still
        // run after before/checkpoint, so their world effects cannot escape observation.
        if (behavior instanceof PlayerBehavior && player instanceof ServerPlayer inventory) {
            execution.aimBefore = new AimGeometry.Aim(inventory.getYRot(), inventory.getXRot());
            execution.plannedAim = PlayerBehavior.plannedAim(inventory, intent);
            PlayerBehavior.applyAim(execution.plannedAim, inventory);
        }
        execution.footprint = List.copyOf(behavior.prepareObservation(actor, execution));
        execution.observedSlots = Set.copyOf(behavior.observationSlots(actor, intent));
        if (execution.observedSlots.size() > 41 || execution.observedSlots.stream().anyMatch(slot -> slot < 0 || slot > 40))
            throw new IllegalStateException("invalid inventory observation scope");
        if (execution.footprint.size() > 8) throw new IllegalStateException("observation footprint too large");
        execution.before = AbilityObservations.capture(actor, intent, execution.footprint, execution.observedSlots);
        execution.phase = AbilityCheckpoint.Phase.PREPARE;
        coordinator.actionSettlement.checkpoint(execution);
        behavior.prepare(coordinator, actor, execution);
        if (execution.plannedAim != null && (player.getYRot() != execution.plannedAim.yaw()
            || player.getXRot() != execution.plannedAim.pitch()))
            throw new IllegalStateException("prepared orientation changed");
        execution.phase = AbilityCheckpoint.Phase.EXECUTE;
        // Preparation is a distinct boundary: re-capture before the first irreversible native call.
        coordinator.planAdmission.validate(player, intent, coordinator.engine.stateView(root.encounterId()));
        if (!coordinator.canExecute(player, intent, player.position())) throw new IllegalStateException("prepared execution position changed");
        coordinator.requireRuleRequest(execution);
        coordinator.actionSettlement.checkpoint(execution);
        DebugDiagnostics.log("EXECUTE", () -> "op=" + root.operationId() + " actor=" + root.owner()
            + " instance=" + execution.ownerInstance + " " + DebugDiagnostics.intent(intent));
        coordinator.worldOutcomes.completeWorldOutcome(() -> behavior.start(coordinator, actor, execution));
            }
    }

    private void tickAction(LivingEntity player, Execution execution) {
        try (var impact = TacticalImpact.enter(coordinator, coordinator.actorStates.context(player), execution);
             var applications = coordinator.effects.applications(() -> execution.action == null ? null : coordinator.engine.pendingOperation(execution.root.encounterId(), execution.action), List.of(player))) {
        var intent = execution.root.intent();
        coordinator.planAdmission.validate(player, intent, coordinator.engine.stateView(execution.root.encounterId()));
        if (!coordinator.canExecute(player, intent, player.position())) throw new IllegalStateException("execution target out of reach");
        var process = coordinator.processes.require(execution.root.operationId());
        if (process.steps() >= process.definition().maximumSteps()) {
            coordinator.actionRelease.cancel(execution.root.owner(), "PROCESS_STEP_LIMIT");
            return;
        }
        coordinator.requireRuleRequest(execution);
        execution.executionSteps = Math.addExact(execution.executionSteps, 1);
        // Commit the bounded step before invoking native code, so a callback cannot outrun its budget.
        coordinator.actionSettlement.checkpoint(execution);
        execution.behavior.tick(coordinator, coordinator.actorStates.context(player), execution);
        if (coordinator.executions.get(player.getUUID()) == execution) coordinator.actionSettlement.checkpoint(execution);
            }
    }

    void beginStep(LivingEntity player, Execution execution) {
        var root = execution.root;
        var snapshot = new OperationRecord.Snapshot(UUID.randomUUID(), root.operationId(), root.encounterId(), player.getUUID(), player.getUUID(),
            root.target(), coordinator.evidence.planClock(), coordinator.engine.stateView(root.encounterId()).version(), ActionExecutionCoordinator.cell(player.blockPosition()), execution.targetCell,
            execution.behavior.definition().executionKind(), coordinator.generation);
        if (!coordinator.engine.beginPlanStep(snapshot)) throw new IllegalStateException("execution step rejected");
        execution.action = snapshot.operationId();
        DebugDiagnostics.log("STEP_ACCEPTED", () -> "op=" + snapshot.operationId() + " parent=" + root.operationId()
            + " actor=" + root.owner() + " target=" + root.target() + " kind=" + snapshot.kind());
    }

    private static boolean reachedWaypoint(Vec3 position, Execution e) {
        Vec3 end=routePoint(e,e.cursor);
        boolean last=e.cursor==e.path.size()-1;
        if (position.distanceToSqr(end)<(e.routeStart==null?.16:last?.0064:.09)) return true;
        if (last || e.routeStart==null) return false;
        Vec3 start=e.cursor==0?e.routeStart:routePoint(e,e.cursor-1), edge=end.subtract(start);
        double t=position.subtract(start).dot(edge)/Math.max(edge.lengthSqr(),.0001);
        return t>=1 && t<=2 && position.distanceToSqr(start.add(edge.scale(t)))<.09;
    }

    static Vec3 routePoint(Execution e, int index) {
        return e.routeStart == null ? ActionExecutionCoordinator.point(e.path.get(index)) : PreviewPathfinder.vector(e.preciseRoute.get(index).feet());
    }
}

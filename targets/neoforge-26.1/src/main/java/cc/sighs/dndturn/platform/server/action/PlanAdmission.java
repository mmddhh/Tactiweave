package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.spatial.MinecraftCellProbe;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;

import cc.sighs.dndturn.platform.server.ai.MovementPorts;

import cc.sighs.dndturn.application.planning.MovementPlanner;
import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.resolution.ResolutionContext;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.actor.ActorEquipment;
import cc.sighs.dndturn.platform.spatial.PreviewPathfinder;
import java.util.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator.*;

final class PlanAdmission {
    private final ActionExecutionCoordinator coordinator;

    PlanAdmission(ActionExecutionCoordinator owner) { this.coordinator = owner; }

    private static OperationRecord.PlanEvidence evidence(ActionProtocol.Request request) {
        if (request == null) return null;
        var proof = request.proof();
        return proof == null
                ? new OperationRecord.PlanEvidence(request.actorId(), request.targetId(), null, null, null, null)
                : new OperationRecord.PlanEvidence(request.actorId(), request.targetId(), proof.selection(),
                        proof.instance(), proof.hand(), proof.item());
    }

    void submit(LiveActorContext actor, UUID generation, UUID encounter, UUID operation, long version, ActionIntent invocation, boolean cancellation, ActionProtocol.Request request) {
        coordinator.requireOpen();
        DebugDiagnostics.log("REQUEST", () -> "actor=" + actor.id() + " instance=" + actor.instance()
            + " origin=" + (actor.body() instanceof ServerPlayer ? "PLAYER" : "MOB")
            + " generation=" + generation + " encounter=" + encounter + " op=" + operation
            + " version=" + version + " cancel=" + cancellation + " " + DebugDiagnostics.intent(invocation));
        Objects.requireNonNull(generation); Objects.requireNonNull(encounter); Objects.requireNonNull(operation);
        if (version < 0 || !cancellation && invocation == null || cancellation && invocation != null)
            throw new IllegalArgumentException("invalid submission");
        actor.verifyCurrent();
        LivingEntity player = actor.body();
        if (!coordinator.server.isSameThread()) throw new IllegalStateException("server thread required");
        boolean created = false;
        boolean mayRecordRejection = false;
        try {
            if (!coordinator.generation.equals(generation)) throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "expired session");
            var completed = coordinator.engine.resultFor(encounter, operation);
            var root = completed == null ? coordinator.engine.pendingOperation(encounter, operation) : completed.snapshot();
            if (root != null) {
                if (root.kind() != OperationRecord.Kind.PLAN || !root.owner().equals(player.getUUID())
                    || !cancellation && (!Objects.equals(root.intent(), invocation) || root.encounterVersion() != version
                        || !Objects.equals(root.evidence(), evidence(request))))
                    throw new ActionFailure(ActionFailure.Code.PAYLOAD_CONFLICT, ActionFailure.Retry.QUERY_OPERATION, "operation payload conflict");
                if (completed != null) {
                    DebugDiagnostics.log("REPLAY_RESULT", () -> "op=" + operation + " outcome=" + completed.outcome() + " reason=" + completed.reason());
                    coordinator.actionProjections.send(player, root, null, false, completed.reason()); return;
                }
                Execution existing = coordinator.executions.get(player.getUUID());
                if (existing == null || !existing.root.operationId().equals(operation)
                        || !existing.ownerInstance.equals(actor.instance()))
                    throw ActionFailure.source("plan owner changed");
                if (cancellation) {
                    if (version < root.encounterVersion() || version > coordinator.engine.stateView(encounter).version())
                        throw ActionFailure.staleEncounter();
                    coordinator.actionRelease.cancel(player.getUUID(), "cancelled by player");
                    return;
                }
                DebugDiagnostics.log("REPLAY_PENDING", () -> "op=" + operation + " actor=" + actor.id());
                coordinator.actionProjections.send(player, root, ActionExecutionCoordinator.waypoint(existing), true, "already accepted");
                return;
            }
            if (cancellation) throw new IllegalStateException("unknown plan");
            mayRecordRejection = encounter.equals(coordinator.engine.encounterOf(player.getUUID()));
            coordinator.requireReleasedControl(player.getUUID());
            if (!encounter.equals(coordinator.engine.encounterOf(player.getUUID())) || !coordinator.admission.maySubmitPlan(actor))
                throw new IllegalStateException("not an interactive member turn");
            var state = coordinator.engine.stateView(encounter);
            if (state.version() != version) throw ActionFailure.staleEncounter();
            ActionIntent intent = invocation;
            if (request != null) {
                if (player.getId() != request.actorId()) throw ActionFailure.source("actor instance changed");
                coordinator.slotSelections.verify(actor.requirePlayer(), encounter, request.proof(), intent.target(), request.targetId());
                if (intent.source().kind() == cc.sighs.dndturn.domain.ability.GrantEvidence.Kind.EQUIPMENT
                        && (request.proof() == null || request.proof().hand() != intent.hand()
                            || !request.proof().item().equals(intent.item())))
                    throw ActionFailure.source("equipment differs from confirmed selection");
            }
            validate(player, intent, state);
            GridCell target = ActionExecutionCoordinator.targetCell(player, intent);
            List<ActionProtocol.PreviewStep> precise = intent.approach() == null ? null
                : coordinator.selectedPreviewPath(actor.requirePlayer(), intent, state);
            List<GridCell> path = precise == null ? path(player, intent, state, target)
                : precise.stream().map(s -> PreviewPathfinder.key(PreviewPathfinder.vector(s.feet()))).toList();
            if (!path.isEmpty() && state.members().get(player.getUUID()).movementTicks() < 1)
                throw new IllegalStateException("movement budget exhausted");
            root = new OperationRecord.Snapshot(operation, null, state.id(), player.getUUID(), player.getUUID(),
                intent.target().entity(), coordinator.evidence.planClock(), state.version(), ActionExecutionCoordinator.cell(player.blockPosition()), target,
                OperationRecord.Kind.PLAN, generation, intent, evidence(request));
            if (!coordinator.engine.beginOperation(root)) throw new IllegalStateException("action unavailable or another plan pending");
            DebugDiagnostics.log("GATE_ACCEPTED", () -> "op=" + operation + " actor=" + actor.id()
                + " encounter=" + encounter + " phase=" + state.phase() + " version=" + state.version()
                + " resources=" + state.members().get(actor.id()) + " pathNodes=" + path.size());
            Execution execution = new Execution(root, path, target,
                intent.target().kind() == ActionIntent.TargetKind.BLOCK ? actor.level().getBlockState(ActionExecutionCoordinator.pos(target)).toString() : "",
                player.position(), ActionExecutionCoordinator.instance(player));
            execution.startedAt = coordinator.evidence.planClock();
            if (intent.target().entity() != null) execution.targetInstance = ActionExecutionCoordinator.entityInstance(actor.level().getEntity(intent.target().entity()));
            execution.endpoint = new java.lang.ref.WeakReference<>(player);
            if (precise != null) {
                execution.preciseRoute = precise;
                execution.routeStart = player.position();
                execution.routePose = SelectedPositionPlanner.posture((ServerPlayer)player);
                if (intent.target().entity() != null) execution.boundTargetPosition = actor.level().getEntity(intent.target().entity()).position();
            }
            coordinator.executions.put(player.getUUID(), execution);
            created = true;
            coordinator.actionSettlement.checkpoint(execution);
            if (!path.isEmpty()) {
                execution.movement = UUID.randomUUID();
                if (player instanceof ServerPlayer input) coordinator.movement.beginPlanMovement(input, root.operationId(), execution.movement);
                else if (player instanceof Mob mob) coordinator.movement.beginMobPlanMovement(mob, root, execution.movement, path.getLast());
                else throw new IllegalStateException("movement port unavailable");
                coordinator.actionProjections.send(player, root, ActionExecutionCoordinator.waypoint(execution), true, "approaching");
            } else coordinator.planProgress.execute(player, execution);
            coordinator.actionProjections.resync(player, state.id());
        } catch (RuntimeException failure) {
            DebugDiagnostics.log("SUBMIT_FAILURE", () -> "op=" + operation + " actor=" + actor.id()
                + " failure=" + ActionFailure.classify(failure) + " reason=" + failure.getMessage());
            if (!created && player instanceof Mob && failure instanceof ActionFailure deferred
                && deferred.code() == ActionFailure.Code.EVALUATION_DEFERRED) throw deferred;
            Execution execution = coordinator.executions.get(player.getUUID());
            if (created && execution != null && execution.root.operationId().equals(operation)) {
                execution.failure = ActionFailure.classify(failure);
                if (execution.action != null) coordinator.actionSettlement.finishAction(player, execution, OperationRecord.Outcome.UNKNOWN, "behavior start outcome uncertain");
                else coordinator.actionRelease.cancel(player.getUUID(), failure.getMessage());
            }
            else {
                String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                if (mayRecordRejection && !created && coordinator.engine.encounterIds().contains(encounter)) {
                    var intent = invocation;
                    var rejected = new OperationRecord.Snapshot(operation, null, encounter, player.getUUID(), player.getUUID(),
                        intent.target().entity(), coordinator.evidence.planClock(), version, ActionExecutionCoordinator.cell(player.blockPosition()), intent.target().cell(),
                        OperationRecord.Kind.PLAN, generation, intent, evidence(request));
                    coordinator.engine.rejectPlan(rejected, reason, ActionFailure.classify(failure));
                    coordinator.actionProjections.resync(player, encounter);
                }
                if (player instanceof ServerPlayer recipient && NetworkRegistry.hasChannel(recipient.connection, ActionProtocol.Projection.TYPE.id()))
                    PacketDistributor.sendToPlayer(recipient, new ActionProtocol.Projection(generation, encounter,
                        operation, ++coordinator.actionProjections.sequence, null, false, reason, OperationRecord.Outcome.REJECTED, version, null, ActionFailure.classify(failure), List.of(), 0));
            }
        }
    }

    void validate(LivingEntity player, ActionIntent intent, StateView state) {
        if (coordinator.actorStates.pendingTurnStart(player.getUUID()))
            throw new ActionFailure(ActionFailure.Code.EVALUATION_DEFERRED, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "turn start pending");
        if (coordinator.actorStates.incapacitated(player.getUUID())) throw new IllegalStateException("actor incapacitated");
        if (!intent.target().dimension().equals(player.level().dimension().identifier().toString()))
            throw new IllegalStateException("target dimension changed");
        var source = intent.source();
        var expectedSource = source;
        Execution active = coordinator.executions.get(player.getUUID());
        boolean continuing = active != null && active.root.intent().equals(intent)
            && active.root.encounterId().equals(state.id()) && active.action != null
            && coordinator.engine.pendingOperation(state.id(), active.root.operationId()) != null
            && coordinator.engine.pendingOperation(state.id(), active.action) != null;

        if (source.kind() == GrantEvidence.Kind.EQUIPMENT) {
            int slot = source.item().slot();
            String expected = active != null && active.root.intent().equals(intent) && active.runningItemRevision != null
                ? active.runningItemRevision : source.item().revision();
            expectedSource = source.withItemRevision(expected);
            if (active != null && active.root.intent().equals(intent) && active.runningEquipmentGeneration != null)
                expectedSource = ActorEquipment.continuing(expectedSource, active.runningEquipmentGeneration);
            ActorEquipment.validate(coordinator.actorStates.context(player), expectedSource, expected);
        }
        var actor = coordinator.actorStates.context(player);
        var snapshot = coordinator.actorStates.snapshots().capture(actor, AbilityAdapterRegistry.definitions().require(intent));
        var context = coordinator.actorStates.snapshots().capture(actor, snapshot, intent, state, expectedSource,
            continuing ? ResolutionContext.Stage.CONTINUATION : ResolutionContext.Stage.PROPOSAL);
        var resolution = AbilityAdapterRegistry.definitions().resolve(context);
        cc.sighs.dndturn.platform.server.ability.AbilityQueries.requireAccepted(resolution);
        GridCell target = ActionExecutionCoordinator.targetCell(player, intent);
        if (target != null && !player.level().hasChunkAt(ActionExecutionCoordinator.pos(target)))
            throw new IllegalStateException("target outside loaded encounter");
        if (active != null && active.root.intent().equals(intent) && active.root.encounterId().equals(state.id()))
            active.ruleRequest = cc.sighs.dndturn.application.action.ExecutionRequests.from(active.root.operationId(), context, resolution);
    }

    List<GridCell> path(LivingEntity player, ActionIntent intent, StateView state, GridCell target) {
        if (coordinator.canExecute(player, intent, player.position())) return List.of();
        if (target == null) throw new IllegalStateException("target required");
        if (player instanceof Mob mob) {
            var route = List.copyOf(MovementPorts.require(mob).port().plan(
                    coordinator.actorStates.context(player), state, intent, target,
                    () -> coordinator.admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE)));
            if (route.isEmpty() || route.size() > 4096)
                throw new IllegalStateException("invalid movement proposal bounds");
            return route;
        }
        GridCell start = ActionExecutionCoordinator.cell(player.blockPosition());
        MinecraftCellProbe worldProbe = new MinecraftCellProbe((ServerLevel)player.level(), player, state.region());
        MovementPlanner.CellProbe probe = new MovementPlanner.CellProbe() {
            public boolean canOccupy(GridCell cell) {
                coordinator.admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE);
                return worldProbe.canOccupy(cell);
            }
            public int traversalCost(GridCell from, GridCell to) {
                coordinator.admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE);
                return worldProbe.traversalCost(from, to);
            }
        };
        List<GridCell> goals = new ArrayList<>();
        int radius = AbilityAdapterRegistry.facts(intent).approachRadius();
        if (radius < 0 || radius > 16) throw new IllegalStateException("approach radius outside supported search bounds");
        for (int x = -radius; x <= radius; x++) for (int y = -1; y <= 1; y++) for (int z = -radius; z <= radius; z++) {
            if (radius == 0 && y != 0) continue;
            GridCell goal = new GridCell(target.x() + x, target.y() + y, target.z() + z);
            if (probe.canOccupy(goal) && AbilityAdapterRegistry.facts(intent).canPlanExecutionFrom(coordinator.actorStates.context(player), intent, ActionExecutionCoordinator.point(goal))) goals.add(goal);
        }
        var proposal = MovementPlanner.propose(start, Set.copyOf(goals), 128, 4096, state.region().version(), probe);
        if (proposal.cost() != Integer.MAX_VALUE && MovementPlanner.revalidate(start, proposal, state.region().version(), probe))
            return proposal.cells();
        throw new IllegalStateException("no supported path to execution position");
    }
}

package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;

import cc.sighs.dndturn.domain.encounter.operation.NativeObservation;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.action.ExecutionRequest;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.projection.PresentationIdentity;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.action.AbilityExecutor;
import cc.sighs.dndturn.platform.spatial.AimGeometry;
import cc.sighs.dndturn.platform.spatial.PreviewPathfinder;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

/** Platform execution leases. The engine owns the root, children, resources and durable results. */
public final class ActionExecutionCoordinator {
    final AbilityDiscovery abilityDiscovery = new AbilityDiscovery(this);
    final PlanAdmission planAdmission = new PlanAdmission(this);
    final PlanProgress planProgress = new PlanProgress(this);
    final ActionSettlement actionSettlement = new ActionSettlement(this);
    final ActionRelease actionRelease = new ActionRelease(this);
    final ActionProjections actionProjections = new ActionProjections(this);

    final UUID generation;
    final cc.sighs.dndturn.platform.server.actor.ActorStateAuthority actorStates;
    final ExecutionProcesses processes;
    final cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator movement;
    final cc.sighs.dndturn.platform.server.world.WorldOutcomeHost worldOutcomes;
    final ActionAdmission admission;
    final ActionCombat combat;
    final ActionEffects effects;
    final ActionEvidence evidence;
    final MinecraftServer server;
    final EncounterAuthority engine;
    final Map<UUID, Execution> executions = new HashMap<>();
    public record ReleaseReconciliation(UUID operation, UUID ownerInstance, long tick, boolean retired) {}

    public ReleaseReconciliation releaseReconciliation(UUID operation) {
        return actionRelease.releaseReconciliation(operation);
    }
    boolean closing;
    private final SelectedPositionPlanner selectedPositions = new SelectedPositionPlanner(this);

    List<ActionProtocol.PreviewStep> selectedPreviewPath(ServerPlayer player, ActionIntent intent, StateView state) {
        return selectedPositions.accept(player, intent, state);
    }
    final SlotSelections slotSelections = new SlotSelections(this);
    record ContainerPermit(UUID encounter, long round, BlockPos pos, int menu) {}
    final Map<UUID, ContainerPermit> containers = new HashMap<>();

    public cc.sighs.dndturn.domain.mob.MobDefinition mobDefinition(UUID encounter, LivingEntity actor) {
        return actorStates.content().mob(encounter, actor);
    }

    public UUID presentationUseId(UUID owner) {
        var execution = executions.get(owner);
        return execution == null ? null : execution.action;
    }

    public boolean mayUseContainer(ServerPlayer player) {
        var permit = containers.get(player.getUUID());
        if (permit == null || !permit.encounter().equals(engine.encounterOf(player.getUUID()))
            || !admission.mayOrganizeInventory(player) || engine.stateView(permit.encounter()).round() != permit.round()
            || player.containerMenu.containerId != permit.menu() || !player.containerMenu.stillValid(player)
            || !player.isWithinBlockInteractionRange(permit.pos(), 0)) return false;
        return player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu;
    }
    public static final class Execution {
        final OperationRecord.Snapshot root;
        final UUID ownerInstance;
        final AbilityExecutor behavior;
        ExecutionRequest ruleRequest;
        UUID targetInstance;
        java.lang.ref.WeakReference<LivingEntity> endpoint;
        UUID useIdentity;
        Integer destroyStart;
        public OperationRecord.Snapshot snapshot() { return root; }
        public UUID actionOperation() { return action; }
        final List<GridCell> path;
        List<ActionProtocol.PreviewStep> preciseRoute = List.of();
        Vec3 routeStart;
        Vec3 boundTargetPosition;
        String routePose;
        final GridCell targetCell;
        final String blockState;
        UUID movement, action;
        UUID releaseAction;
        int actionStep;
        float damage;
        OperationRecord.Outcome damageOutcome = OperationRecord.Outcome.COMPLETED;

        public void recordOutcome(OperationRecord.Outcome result) {
            if (result == OperationRecord.Outcome.UNKNOWN) damageOutcome = result;
            else if (result != OperationRecord.Outcome.COMPLETED && damageOutcome != OperationRecord.Outcome.UNKNOWN)
                damageOutcome = OperationRecord.Outcome.PARTIAL;
        }

        OperationRecord.Outcome aggregate(OperationRecord.Outcome result) {
            if (result == OperationRecord.Outcome.UNKNOWN || damageOutcome == OperationRecord.Outcome.UNKNOWN)
                return OperationRecord.Outcome.UNKNOWN;
            return damageOutcome == OperationRecord.Outcome.PARTIAL ? damageOutcome : result;
        }
        DamageTrace launchTrace;
        AbilityCheckpoint.Phase phase = AbilityCheckpoint.Phase.APPROACH;
        long executionSteps;
        List<GridCell> footprint = List.of();
        Set<Integer> observedSlots = Set.of();
        AbilityCheckpoint.Sample before, observed;
        List<NativeObservation> nativeObservations = List.of();
        final List<AbilityCheckpoint.Spawn> spawned = new ArrayList<>();
        AimGeometry.Aim aimBefore, plannedAim;
        TacticalImpact.Prepared preparedImpact;
        String observationFailure = "";
        String runningItemRevision;
        Long runningEquipmentGeneration;
        AbilityCheckpoint.SourceChange sourceChange;
        int cursor;
        int stalled;
        long startedAt;
        boolean released;
        boolean effectInvoked;
        String releaseFailure = "";
        RuntimeException releaseCause;
        ActionFailure.Details failure = ActionFailure.Details.NONE;
        Vec3 previous;
        private Vec3 heading;
        private double forwardDistance;

        void observeApproach(Vec3 feet) {
            var delta = feet.subtract(previous).multiply(1, 0, 1);
            previous = feet;
            if (delta.lengthSqr() < 1e-6) return;
            if (delta.lengthSqr() > 1 || heading != null && heading.dot(delta.normalize()) < .95) {
                heading = null;
                forwardDistance = 0;
            }
            if (delta.lengthSqr() > 1) return;
            if (heading == null) heading = delta.normalize();
            forwardDistance += heading.dot(delta);
        }

        public boolean advancedToward(LivingEntity target, double distance) {
            return heading != null && forwardDistance >= distance
                    && heading.dot(target.position().subtract(previous).multiply(1, 0, 1).normalize()) >= .9;
        }

        Execution(OperationRecord.Snapshot root, List<GridCell> path, GridCell targetCell, String blockState, Vec3 position, UUID ownerInstance) {
            this.behavior = cc.sighs.dndturn.platform.server.action.AbilityExecutors.resolve(root.intent());
            this.root = root; this.path = List.copyOf(path); this.targetCell = targetCell;
            this.ownerInstance = Objects.requireNonNull(ownerInstance);
            this.blockState = blockState; previous = position;
        }
    }

    public ActionExecutionCoordinator(MinecraftServer server, EncounterAuthority engine, UUID generation,
            cc.sighs.dndturn.platform.server.actor.ActorStateAuthority actorStates, ExecutionProcesses processes,
            cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator movement,
            cc.sighs.dndturn.platform.server.world.WorldOutcomeHost worldOutcomes,
            ActionAdmission admission, ActionCombat combat, ActionEffects effects, ActionEvidence evidence) {
        this.server = server; this.engine = engine; this.generation = generation; this.actorStates = actorStates;
        this.processes = processes; this.movement = movement; this.worldOutcomes = worldOutcomes;
        this.admission = admission; this.combat = combat; this.effects = effects; this.evidence = evidence;
    }

    public ActionProtocol.SelectionResult selectSlot(ServerPlayer player, ActionProtocol.SelectSlot request) {
        return slotSelections.select(player, request);
    }

    /** Reads the current equipment only. Never selects, synchronizes inventory, or acquires control. */
    public ActionProtocol.Options discover(ServerPlayer player, ActionProtocol.Query query) {
        return abilityDiscovery.discover(player, query);
    }

    public void request(ServerPlayer player, ActionProtocol.Request request) {
        planAdmission.submit(actorStates.context(player), request.generation(), request.encounter(), request.operation(), request.version(), request.intent(), false, request);
    }

    public void cancel(ServerPlayer player, ActionProtocol.Cancel cancel) {
        if (player.getId() != cancel.actorId()) return;
        planAdmission.submit(actorStates.context(player), cancel.generation(), cancel.encounter(), cancel.operation(),
                cancel.version(), null, true, null);
    }

    /** Shared server submission; AI supplies values directly, never a player or a packet. */
    public void submit(LiveActorContext actor, UUID generation, UUID encounter, UUID operation, long version, ActionIntent invocation, boolean cancellation) {
        planAdmission.submit(actor, generation, encounter, operation, version, invocation, cancellation, null);
    }

    void validate(LivingEntity player, ActionIntent intent, StateView state) {
        planAdmission.validate(player, intent, state);
    }

    boolean canExecute(LivingEntity player, ActionIntent intent, Vec3 feet) {
        return AbilityAdapterRegistry.facts(intent).canExecute(actorStates.context(player), intent, feet);
    }

    public boolean allowsMove(ServerPlayer player, Vec3 wanted) {
        Execution execution = executions.get(player.getUUID());
        if (execution == null) return true;
        GridCell next = waypoint(execution);
        if (next == null) return false;
        int limit=Math.min(execution.path.size()-1,execution.cursor+(execution.routeStart==null?0:2));
        for (int i=execution.cursor;i<=limit;i++) {
            Vec3 end=PlanProgress.routePoint(execution,i), start=i==0
                ? execution.routeStart==null?point(execution.root.sourceCell()):execution.routeStart : PlanProgress.routePoint(execution,i-1);
            if (i>execution.cursor) {
                var probe=new PreviewPathfinder(player,engine.stateView(execution.root.encounterId()).region(),
                    () -> admission.requireAbilityWork(player.getUUID(),execution.root.encounterId(),AbilityWorkBudget.Work.PROBE));
                try { if (!probe.edge(start,end)) return false; } catch (ActionFailure exhausted) { return false; }
            }
            Vec3 edge=end.subtract(start);
            double t=Math.clamp(wanted.subtract(start).dot(edge)/Math.max(edge.lengthSqr(),.0001),0,1);
            if (wanted.distanceToSqr(start.add(edge.scale(t)))<=.81) return true;
        }
        return false;
    }

    public void tick() {
        planProgress.tick();
    }

    public void beginStep(LivingEntity player, Execution execution) {
        planProgress.beginStep(player, execution);
    }

    public boolean legalDamageTarget(Execution execution, LivingEntity target, boolean creatures) {
        var actor = execution.root.owner();
        var encounter = execution.root.encounterId();
        var state = engine.stateView(encounter);
        var id = target.getUUID();
        return !actor.equals(id) && target.isAlive() && state.members().containsKey(id)
                && (creatures || engine.isHostile(encounter, actor, id) || engine.isHostile(encounter, id, actor));
    }

    public int roundTicks(Execution execution) {
        return engine.roundTime(execution.root.encounterId()).ticks();
    }

    public DamageTrace damage(LiveActorContext actor, Execution execution, LivingEntity target,
                              MobAction action, boolean advantage) {
        if (execution.action == null || executions.get(actor.id()) != execution
                || !actor.id().equals(execution.root.owner()) || actor.level().getEntity(target.getUUID()) != target)
            throw new IllegalStateException("damage requires the current execution and target");
        var result = combat.damagePlan(actor, target.getUUID(), UUID.randomUUID(), execution.action, action, advantage);
        execution.damage += result.actualDamage();
        execution.recordOutcome(result.outcome());
        return result.damageTrace();
    }

    /** Admit a mob created by a summon action into the current encounter. */
    public void joinGeneratedMob(net.minecraft.server.level.ServerPlayer owner, net.minecraft.world.entity.Mob mob,
                                 Execution execution) {
        effects.joinGeneratedMob(owner, mob, execution.root.encounterId(), Objects.requireNonNull(execution.action));
    }

    public void accept(LivingEntity player, Execution execution, String reason) {
        actionSettlement.accept(player, execution, reason);
    }

    public void finishAction(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        actionSettlement.finishAction(player, execution, outcome, reason);
    }

    void observeMenu(ServerPlayer player, Execution execution) {
        actionSettlement.observeMenu(player, execution);
    }

    void captureFinalObservation(LivingEntity player, Execution execution) {
        actionSettlement.captureFinalObservation(player, execution);
    }

    /** Called immediately after an audited synchronous use hook, never by validation or discovery. */
    void confirmSourceChange(ServerPlayer player, Execution execution) {
        actionSettlement.confirmSourceChange(player, execution);
    }

    void requireRuleRequest(Execution execution) {
        var request = execution.ruleRequest;
        if (request == null || !execution.root.operationId().equals(request.operation())
                || !execution.ownerInstance.equals(request.instance())
                || !execution.root.intent().equals(request.intent())
                || !execution.behavior.definition().cost().equals(request.cost())
                || !execution.behavior.id().equals(request.executor()))
            throw new IllegalStateException("native execution lacks matching rule request");
    }

    public boolean runningIn(UUID encounter) { return executions.values().stream().anyMatch(e -> e.root.encounterId().equals(encounter)); }

    public boolean running(UUID owner) { return executions.containsKey(owner); }

    public boolean controlFault(UUID owner) { return actionRelease.releaseFaults.containsKey(owner); }

    void verifyContext(LiveActorContext actor, Execution execution, boolean release) {
        if (!server.isSameThread() || execution.released
            || !execution.root.owner().equals(actor.id()) || !execution.ownerInstance.equals(actor.instance())
            || executions.get(actor.id()) != execution
                && (!release || actionRelease.releaseFaults.get(actor.id()) != execution && actionRelease.releasing != execution))
            throw new IllegalStateException("execution context revoked");
        if (!release) {
            actor.verifyCurrent();
            if (!execution.root.encounterId().equals(engine.encounterOf(actor.id()))
                || engine.pendingOperation(execution.root.encounterId(), execution.root.operationId()) == null
                || cc.sighs.dndturn.platform.server.action.AbilityExecutors.resolve(execution.root.intent()) != execution.behavior)
                throw new IllegalStateException("execution binding invalidated");
        }
    }

    void requireReleasedControl(UUID owner) {
        if (controlFault(owner)) throw new ActionFailure(ActionFailure.Code.CONTROL_FAULT,
            ActionFailure.Retry.RECOVERY_REVIEW, "previous control release requires reconciliation");
    }

    static UUID instance(LivingEntity player) {
        return entityInstance(player);
    }

    static UUID entityInstance(net.minecraft.world.entity.Entity player) {
        // Required Entity mixin implements PresentationIdentity on both physical sides.
        if (!((Object)player instanceof PresentationIdentity identity))
            throw new IllegalStateException("required entity instance bridge missing");
        return identity.dndturn$presentationInstance();
    }

    public void cancel(UUID owner, String reason) {
        actionRelease.cancel(owner, reason);
    }

    void finishAttack(LivingEntity player, Execution execution, OperationRecord.Result result) {
        actionSettlement.finishAttack(player, execution, result);
    }

    void finish(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        actionSettlement.finish(player, execution, outcome, reason);
    }

    void send(LivingEntity player, OperationRecord.Snapshot root, GridCell point, boolean running, String reason) {
        actionProjections.send(player, root, point, running, reason);
    }

    static GridCell targetCell(LivingEntity player, ActionIntent intent) {
        if (intent.target().kind() == ActionIntent.TargetKind.ENTITY) {
            var target = ((ServerLevel)player.level()).getEntity(intent.target().entity());
            if (target == null) throw new IllegalStateException("target unavailable");
            return cell(target.blockPosition());
        }
        return intent.target().cell();
    }

    LivingEntity resolve(UUID owner) {
        for (var level : server.getAllLevels()) if (level.getEntity(owner) instanceof LivingEntity living) return living;
        return null;
    }

    static GridCell waypoint(Execution execution) { return execution.cursor < execution.path.size() ? execution.path.get(execution.cursor) : null; }

    static GridCell cell(BlockPos pos) { return new GridCell(pos.getX(), pos.getY(), pos.getZ()); }

    static BlockPos pos(GridCell cell) { return new BlockPos(cell.x(), cell.y(), cell.z()); }

    static Vec3 point(GridCell cell) { return new Vec3(cell.x() + .5, cell.y(), cell.z() + .5); }

    void requireOpen() {
        if (closing) throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "server is closing");
    }

    public void prepareShutdown() {
        actionRelease.prepareShutdown();
    }

    public void shutdown() {
        actionRelease.shutdown();
    }
}

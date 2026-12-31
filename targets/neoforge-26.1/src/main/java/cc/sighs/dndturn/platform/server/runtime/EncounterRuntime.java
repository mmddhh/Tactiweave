package cc.sighs.dndturn.platform.server.runtime;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.encounter.ProjectionPublisher;
import cc.sighs.dndturn.platform.server.encounter.ServerEntityProjections;
import cc.sighs.dndturn.platform.server.encounter.ServerCombatConfig;
import cc.sighs.dndturn.platform.server.encounter.EncounterLifecycleCoordinator;

import cc.sighs.dndturn.platform.server.action.CombatActionExecution;
import cc.sighs.dndturn.platform.server.world.WorldSimulationCoordinator;
import cc.sighs.dndturn.platform.server.projectile.ProjectileExecutionCoordinator;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator;
import cc.sighs.dndturn.platform.server.action.ExecutionProcesses;

import cc.sighs.dndturn.domain.control.GateDecision;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.projection.PresentationIdentity;
import cc.sighs.dndturn.platform.projection.PresentationState;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.ai.MobTurnStrategies;
import cc.sighs.dndturn.platform.server.control.ControlFacts;
import cc.sighs.dndturn.platform.server.control.OperationAdmissionPolicy;
import cc.sighs.dndturn.platform.server.control.SimulationPolicy;
import cc.sighs.dndturn.platform.server.action.TriggeredAbilities;
import cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController;
import cc.sighs.dndturn.platform.server.inspection.InspectionService;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import cc.sighs.dndturn.platform.server.persistence.CombatSavedData;
import cc.sighs.dndturn.platform.server.persistence.EncounterPersistence;
import cc.sighs.dndturn.platform.server.world.CloudOrigins;
import cc.sighs.dndturn.platform.server.world.WorldOutcomeHost;
import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/** Coordinates encounter lifecycle and live platform owners for one server instance. */
public final class EncounterRuntime {
    final RuntimeCheckpoints runtimeCheckpoints = new RuntimeCheckpoints(this);
    private final RuntimeActions runtimeActions = new RuntimeActions(this);
    final RuntimeWorld runtimeWorld = new RuntimeWorld(this);
    final RuntimeDecisions runtimeDecisions = new RuntimeDecisions(this);
    final RuntimeProjections runtimeProjections = new RuntimeProjections(this);

    public WorldOutcomeHost worldOutcomes() {
        return runtimeWorld.worldOutcomes();
    }

    public VanillaEffectRoundController vanillaEffects() { return vanillaEffects; }

    public boolean holdVanillaEffect(LivingEntity actor, net.minecraft.world.effect.MobEffectInstance effect) {
        requireThread(); return isMember(actor.getUUID()) && vanillaEffects.holdEffect(actor, effect);
    }

    public boolean holdVanillaFire(Entity actor) {
        requireThread(); return isMember(actor.getUUID()) && vanillaEffects.holdFire(actor);
    }

    public ControlFacts controlFacts() {
        return runtimeWorld.controlFacts();
    }
    private static final Logger LOGGER = LogUtils.getLogger();
    private final DamageResolution damageResolution;
    final EncounterLifecycleCoordinator lifecycle;

    public EncounterLifecycleCoordinator lifecycle() { return lifecycle; }

    void completeWorldOutcome(Runnable completion) { lifecycle.completeWorldOutcome(completion); }

    void joinGeneratedMob(ServerPlayer owner, Mob mob, UUID encounter, UUID summonStep) { lifecycle.joinGeneratedMob(owner, mob, encounter, summonStep); }

    boolean exitedRegion(Entity entity, UUID encounterId) { return lifecycle.exitedRegion(entity, encounterId); }

    final CombatActionExecution combat;

    public CombatActionExecution combat() { return combat; }

    void drainImmediateTriggers(LiveActorContext actor, UUID encounter, UUID parent) { combat.drainImmediateTriggers(actor, encounter, parent); }

    OperationRecord.Result attackPlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
                                     java.util.function.Consumer<OperationRecord.Result> complete) { return combat.attackPlan(context, target, operation, parent, complete); }

    DamageTrace rangedTrace(LivingEntity player, UUID targetId, UUID operation, boolean opening) { return combat.rangedTrace(player, targetId, operation, opening); }
    final WorldSimulationCoordinator world;

    public WorldSimulationCoordinator world() { return world; }

    public CloudOrigins.Evidence cloudEvidence() {
        return runtimeWorld.cloudEvidence();
    }

    SimulationPolicy.EntityFacts captureEntitySimulation(Entity entity) { return world.captureEntitySimulation(entity); }

    boolean cloudSimulationPaused(Entity cloud) { return world.cloudSimulationPaused(cloud); }

    boolean cloudTargetAllowed(Entity cloud, LivingEntity target) { return world.cloudTargetAllowed(cloud, target); }

    final ProjectileExecutionCoordinator projectiles;

    public ProjectileExecutionCoordinator projectiles() { return projectiles; }

    final MovementExecutionCoordinator movement;

    public void finishMovementTicks() { movement.finishMovementTicks(); if (actions != null) actions.tick(); }

    public MovementExecutionCoordinator movement() { requireThread(); return movement; }
    boolean closing;
    final ServerCombatConfig config;
    final MinecraftServer server;
    final UUID generation;
    final EncounterAuthority engine;
    final ServerEntityProjections entityProjections;
    final ProjectionPublisher projections;
    final EncounterPersistence persistence;
    final ActorStateAuthority actorStates;
    private final InspectionService inspections;

    public InspectionService inspections() { requireThread(); return inspections; }

    public ActorStateAuthority actorStates() { requireThread(); return actorStates; }
    long cumulativeServerTicks;

    public AbilityCheckpoint abilityCheckpoint(UUID operation) { requireThread(); return persistence.checkpoint(operation); }

    void recordReleaseReconciliation(UUID operation, boolean retired) {
        requireThread();
        persistence.appendAudit(new CombatPersistenceEnvelope.RecoveryAudit(operation, generation, cumulativeServerTicks,
            ActionFailure.Code.NONE, retired ? "old instance retired; server control revoked" : "owned control release reconciled"));
    }

    void recordAbilityCheckpoint(AbilityCheckpoint evidence) {
        requireThread();
        persistence.recordCheckpoint(evidence);
    }
    ActionExecutionCoordinator actions;
    final VanillaEffectRoundController vanillaEffects;
    final ExecutionProcesses processes;

    public ExecutionProcesses processes() { requireThread(); return processes; }

    public void releaseVanillaEffects(Entity entity) {
        if (ServerRuntime.existingEncounter(server) == this && !closing && lifecycle.outcomeDepth() == 0 && entity instanceof LivingEntity living && engine.encounterOf(entity.getUUID()) != null)
            vanillaEffects.release(living);
    }

    public ActionExecutionCoordinator actions() {
        requireThread();
        if (actions == null) actions = new ActionExecutionCoordinator(server, engine, generation, actorStates, processes, movement,
            runtimeWorld.worldOutcomes, runtimeActions.actionAdmission, runtimeActions.actionCombat, runtimeActions.actionEffects, runtimeActions.actionEvidence);
        return actions;
    }

    long planClock() { return cumulativeServerTicks; }

    UUID canonicalOutcomeEncounter(UUID encounter) { requireThread(); return encounter == null ? null : engine.canonicalEncounterId(encounter); }

    public EncounterRuntime(MinecraftServer server, ActorStateAuthority actorStates, UUID generation) {
        this(server, server.getDataStorage().computeIfAbsent(CombatSavedData.TYPE), actorStates, generation);
    }

    private EncounterRuntime(MinecraftServer server, CombatSavedData savedData, ActorStateAuthority actorStates, UUID generation) {
        this.server = server;
        this.generation = java.util.Objects.requireNonNull(generation);
        this.config = ServerCombatConfig.load(server);
        this.actorStates = java.util.Objects.requireNonNull(actorStates);
        this.damageResolution = new DamageResolution(actorStates.content());
        var opened = EncounterPersistence.open(savedData, config.roundTicks());
        this.persistence = opened.persistence();
        this.engine = opened.authority();
        this.inspections = new InspectionService(engine, actorStates, generation, this::planClock,
                (actor, instance) -> processes().activeFor(actor, instance));
        this.actorStates.bindEncounterMembership(engine::encounterOf);
        var ports = new RuntimePorts(this);
        this.movement = new MovementExecutionCoordinator(server, engine, generation, ports);

        this.processes = new ExecutionProcesses(this::requireThread,
                persistence::changed, persistence.processes());
        CombatPersistenceEnvelope saved = opened.checkpoint();
        this.world = new WorldSimulationCoordinator(server, engine, ports, ports, runtimeWorld.cloudEvidence);
        this.projectiles = new ProjectileExecutionCoordinator(server, engine, generation, actorStates, world.scheduler(), persistence, damageResolution, ports);
        actorStates.snapshots().bindFacts(ports);
        this.engine.bindAbilityDefinitions(AbilityAdapterRegistry.definitions());
        this.engine.bindActorTurnObserver(this::turnStarted);
        this.engine.bindMovementPenalty(actor -> cc.sighs.dndturn.platform.server.action.ArrowConditions
                .movementPenalty(actorStates.state(actor)));
        this.engine.bindObservationEpoch(generation);
        this.vanillaEffects = new VanillaEffectRoundController(runtimeWorld.vanillaEffectHost,engine);
        this.entityProjections = new ServerEntityProjections(server, generation, runtimeProjections::presentationFacts);
        this.projections = new ProjectionPublisher(server, engine, generation, this::resolve);
        this.lifecycle = new EncounterLifecycleCoordinator(server, engine, generation, config, ports, actorStates, world, projectiles, movement, persistence, projections, vanillaEffects, processes, damageResolution);
        this.combat = new CombatActionExecution(server, engine, actorStates, movement, vanillaEffects, damageResolution,
            new TriggeredAbilities(runtimeActions.triggerHost, engine), ports, ports);
        if (!persistence.recoveryFailed() && saved != null) {
            cumulativeServerTicks = saved.cumulativeServerTicks();
            projections.restore(saved.nextSessionSequence(), saved.sessionSequences());
            lifecycle.restore(saved);
            projectiles.restore(saved);
            movement.restoreLeaseEvidence(saved.leases());
            vanillaEffects.restore(saved.participantEffects(),saved.turnSettlements());
            actorStates.content().restore(saved.encounterContent());
            runtimeDecisions.mobDecisions.restore(saved.knowledge());

        }
        if (!persistence.recoveryFailed()) for (UUID encounterId : engine.encounterIds()) {
            EncounterRegion region = engine.stateView(encounterId).region();
            if (region != null) {
                world.bind(encounterId, region);
                projections.bind(encounterId, projections.nextSequence());
            }
        }
    }

    /** Exercises production recovery with isolated data; never registers a running service. */
    public static EncounterRuntime restoreForGameTest(MinecraftServer server, CombatSavedData savedData) {
        if (!(server instanceof net.minecraft.gametest.framework.GameTestServer) || !server.isSameThread())
            throw new IllegalStateException("isolated recovery requires the GameTest server thread");
        return new EncounterRuntime(server, savedData, new ActorStateAuthority(server), UUID.randomUUID());
    }

    public void close() {
        requireThread();
        if (closing) return;
        closing = true;
        RuntimeException failure = null;
        // Persist active phases first; release observations are saved before held queues are handed back.
        for (Runnable step : List.<Runnable>of(
                () -> { if (actions != null) actions.prepareShutdown(); },
                runtimeCheckpoints::persistNow,
                () -> { if (actions != null) actions.shutdown(); },
                runtimeCheckpoints::persistNow,
                movement::close, world::close, lifecycle::close,
                projections::close, entityProjections::clear, () -> runtimeDecisions.mobDecisions.retain(Set.of()))) {
            try { step.run(); }
            catch (RuntimeException error) { if (failure == null) failure = error; else if (failure != error) failure.addSuppressed(error); }
        }
        if (failure != null) throw failure;
    }

    public void persistIfChanged() {
        runtimeCheckpoints.persistIfChanged();
    }

    public void advancePersistenceClock() {
        runtimeCheckpoints.advancePersistenceClock();
    }

    public boolean matchesGeneration(UUID candidate) { return generation.equals(candidate); }

    public UUID generation() { return generation; }

    public boolean isMember(UUID entityId) { return engine.encounterOf(entityId) != null; }

    public void useAttackRandomForGameTest(UUID encounterId, Random random) {
        requireThread();
        if (!(server instanceof net.minecraft.gametest.framework.GameTestServer)
            || !engine.encounterIds().contains(encounterId))
            throw new IllegalStateException("attack random injection requires an active GameTest encounter");
        damageResolution.seed(encounterId, Objects.requireNonNull(random));
    }

    public UUID encounterOf(UUID entityId) { return engine.encounterOf(entityId); }

    /** A movement lease permits only vanilla movement packets, not body simulation or other input. */
    /** Diagnostic capture is not a lease validation or a transferable credential. */
    GateDecision.Evidence controlEvidence(Entity entity) {
        UUID encounter = engine.encounterOf(entity.getUUID());
        var mobOperation = movement.mobOperation(entity.getUUID());
        return new GateDecision.Evidence(generation, encounter,
            encounter == null ? null : engine.stateView(encounter).version(),
            entity instanceof PresentationIdentity identity ? identity.dndturn$presentationInstance() : null,
            mobOperation, world.scheduler().step(entity.level()), cumulativeServerTicks);
    }
    private final AbilityWorkBudget abilityWork = new AbilityWorkBudget();

    public boolean takeAbilityWork(UUID actor, UUID encounter, AbilityWorkBudget.Work work) { requireThread(); return abilityWork.take(cumulativeServerTicks, actor, encounter, work); }

    public void requireAbilityWork(UUID actor, UUID encounter, AbilityWorkBudget.Work work) { requireThread(); abilityWork.require(cumulativeServerTicks, actor, encounter, work); }

    public Map<AbilityWorkBudget.Work, AbilityWorkBudget.Counts> abilityWorkCounts() { requireThread(); return abilityWork.counters(); }

    public MobTurnStrategies.Facts mobDecisionFacts() {
        return runtimeDecisions.mobDecisionFacts();
    }

    void heard(LivingEntity source, net.minecraft.world.phys.Vec3 origin, int radius) {
        runtimeDecisions.heard(source, origin, radius);
    }

    public void advanceMobTurns() {
        runtimeDecisions.advanceMobTurns();
    }

    boolean maySubmitPlan(LiveActorContext actor) {
        return OperationAdmissionPolicy.evaluate(captureAdmission(actor.body(), !(actor.body() instanceof ServerPlayer))).allowed();
    }

    /** Owner-side read-only capture. Running-player handling is retained at the PLAN entry. */
    OperationAdmissionPolicy.Facts captureAdmission(LivingEntity actor, boolean rejectRunning) {
        requireThread();
        UUID encounter = engine.encounterOf(actor.getUUID());
        var state = encounter == null ? null : engine.stateView(encounter);
        var center = actor.getBoundingBox().getCenter();
        boolean player = actor instanceof ServerPlayer;
        return new OperationAdmissionPolicy.Facts(generation, encounter, state == null ? -1 : state.version(),
            closing, persistence.recoveryFailed(), encounter != null && lifecycle.recovering(encounter), lifecycle.outcomeDepth() != 0,
            server.tickRateManager().isFrozen(), rejectRunning && actions != null && actions.running(actor.getUUID()),
            actions != null && actions.controlFault(actor.getUUID()),
            state != null && actor.getUUID().equals(state.current()),
            state != null && (player ? state.phase() == EncounterPhase.ACTIVE || state.phase() == EncounterPhase.CANDIDATE
                : state.phase() != EncounterPhase.ENVIRONMENT),
            state != null && state.members().containsKey(actor.getUUID()),
            player || actor instanceof Mob);
    }

    Entity resolve(UUID id) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(id);
            if (entity != null) return entity;
        }
        return null;
    }

    public boolean mayOrganizeInventory(ServerPlayer player) {
        return OperationAdmissionPolicy.evaluate(captureAdmission(player, false)).allowed();
    }

    public StateView state(UUID encounterId) {
        requireThread();
        return engine.stateView(encounterId);
    }

    public long sessionProjectionSequence(UUID encounterId) {
        requireThread();
        Long sequence = projections.sequence(encounterId);
        if (sequence == null) throw new IllegalArgumentException("unknown session projection");
        return sequence;
    }

    public void flushResultPages() {
        runtimeProjections.flushResultPages();
    }

    /** The local client receives changes only when it enters or leaves a formal paused region. */
    public void syncBodyStateTransitions() {
        runtimeProjections.syncBodyStateTransitions();
    }

    public ServerEntityProjections entityProjections() { return entityProjections; }

    public void sendBodyState(ServerPlayer player, boolean paused, boolean movementAllowed) {
        runtimeProjections.sendBodyState(player, paused, movementAllowed);
    }

    void sync(StateView state) {
        projections.publish(state, movement::playerOperation, !lifecycle.recovering(state.id()), player -> lifecycle.assessExit(player, state.id()), vanillaEffects::display);
    }

    private void clear(UUID member, UUID encounterId, long version) {
        ServerPlayer player = server.getPlayerList().getPlayer(member);
        if (player != null) clear(player, encounterId, version);
    }

    private void clear(ServerPlayer player, UUID encounterId, long version) {
        projections.clear(player, encounterId, version);
    }

    private static EncounterRegion.Point pointOf(Entity entity) {
        Vec3 center = entity.getBoundingBox().getCenter();
        return new EncounterRegion.Point(center.x, center.y, center.z);
    }

    void requireThread() {
        if (!server.isSameThread()) throw new IllegalStateException("combat service requires server thread");
    }

    OperationRecord.Snapshot operationSnapshot(UUID operationId, UUID parentId, UUID encounterId,
            UUID owner, UUID source, UUID target, long tick, long version, GridCell sourceCell,
            GridCell targetCell, OperationRecord.Kind kind) {
        if (closing || persistence.recoveryFailed() || lifecycle.recovering(encounterId))
            throw new IllegalStateException("encounter platform state is not ready");
        if (actions != null && actions.controlFault(owner))
            throw new IllegalStateException("control release requires reconciliation");
        if (tick != cumulativeServerTicks) throw new IllegalArgumentException("operation clock must be server observation time");
        return new OperationRecord.Snapshot(operationId, parentId, encounterId, owner, source, target,
            tick, version, sourceCell, targetCell, kind, generation);
    }

    void resyncMember(ServerPlayer player, UUID encounter) { lifecycle.resyncMember(player, encounter); }

    public PresentationState.Facts presentationFacts(Entity entity) {
        return runtimeProjections.presentationFacts(entity);
    }

    void settleTurnStarts() {
        for (UUID id : java.util.List.copyOf(engine.encounterIds()))
            if (engine.encounterIds().contains(id) && !lifecycle.recovering(id)) combat.settleTurnStart(id);
    }

    private void turnStarted(EncounterAuthority.TurnBoundary boundary) {
        actorStates.turnStarted(boundary.encounter(), boundary.round(), boundary.actor(), damageResolution.random(boundary.encounter()));
        lifecycle.turnStarted(boundary.encounter());
    }
}

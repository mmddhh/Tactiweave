package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.domain.encounter.StateView;
import java.nio.charset.StandardCharsets;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.world.WorldSimulationCoordinator;
import cc.sighs.dndturn.platform.server.projectile.ProjectileExecutionCoordinator;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator;
import cc.sighs.dndturn.platform.server.action.ExecutionProcesses;
import cc.sighs.dndturn.domain.encounter.ConsentWindow;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.EncounterStateSnapshot;
import cc.sighs.dndturn.domain.encounter.StartDisposition;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.control.ExitAuthorizations;
import cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import cc.sighs.dndturn.platform.server.persistence.EncounterPersistence;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

/** Owns consent, admission receipts, departures, merge/recovery state and outcome-boundary cleanup. */
public final class EncounterLifecycleCoordinator {
    final EncounterOpening encounterOpening = new EncounterOpening(this);
    final EncounterDepartures encounterDepartures = new EncounterDepartures(this);
    final EncounterCleanup encounterCleanup = new EncounterCleanup(this);
    final EncounterJoining encounterJoining = new EncounterJoining(this);
    final MergeMigration mergeMigration = new MergeMigration(this);
    final RecoveryAudit recoveryAudit = new RecoveryAudit(this);
    private final EncounterHistory encounterHistory = new EncounterHistory(this);
    private final MemberDeaths memberDeaths = new MemberDeaths(this);

    public interface Host {
        long clock();
        boolean active();
        boolean closing();
        void cancelAction(UUID actor, String reason);
        boolean actionRunning(UUID actor);
        boolean actionControlFault(UUID actor);
        void drainImmediateTriggers(LiveActorContext actor, UUID encounter, UUID parent);
        void syncBodyStateTransitions();
        void persistNow();
        void endTurn(UUID encounter, ServerPlayer player, UUID operation, long version);
        OperationRecord.Snapshot operationSnapshot(UUID operationId, UUID parentId, UUID encounterId,
            UUID owner, UUID source, UUID target, long tick, long version, GridCell sourceCell,
            GridCell targetCell, OperationRecord.Kind kind);
    }
    static final Logger LOGGER = LogUtils.getLogger();
    final MinecraftServer server;
    final EncounterAuthority engine;
    final UUID generation;
    final Host host;
    final ActorStateAuthority actorStates;
    final WorldSimulationCoordinator world;
    final ProjectileExecutionCoordinator projectiles;
    final MovementExecutionCoordinator movement;
    final EncounterPersistence persistence;
    final ProjectionPublisher projections;
    final VanillaEffectRoundController vanillaEffects;
    final ExecutionProcesses processes;
    final DamageResolution damageResolution;

    public EncounterLifecycleCoordinator(MinecraftServer server, EncounterAuthority engine, UUID generation,
            ServerCombatConfig config, Host host, ActorStateAuthority actorStates, WorldSimulationCoordinator world,
            ProjectileExecutionCoordinator projectiles, MovementExecutionCoordinator movement, EncounterPersistence persistence,
            ProjectionPublisher projections, VanillaEffectRoundController vanillaEffects, ExecutionProcesses processes, DamageResolution damageResolution) {
        this.server = server; this.engine = engine; this.generation = generation; this.config = config; this.host = host;
        this.actorStates = actorStates; this.world = world; this.projectiles = projectiles; this.movement = movement;
        this.persistence = persistence; this.projections = projections; this.vanillaEffects = vanillaEffects;
        this.processes = processes; this.damageResolution = damageResolution;
        this.consent = new ServerConsentCoordinator(server, generation, this::isMember, encounterOpening::sampleConsentRegion, encounterOpening::commitConsentedEncounter);
    }

    public boolean prepareWorldBoundary(ServerLevel level) {
        recoveryAudit.auditRestoredEncounters(level);
        // Isolated recovery probes may audit values, but cannot replace the live
        // scheduler's queue ownership (including while the world is frozen).
        if (!host.active()) return false;
        // New encounters become visible atomically before scheduling platform work.
        for (UUID id : engine.encounterIds()) {
            EncounterRegion region = world.regions().get(id);
            if (recovering(id) || region == null || !region.dimension().equals(level.dimension().identifier().toString())
                || mergeMigration.pendingMerges.values().stream().anyMatch(plan -> plan.encounters().contains(id))) continue;
            if (engine.encounterIds().stream().anyMatch(other -> !other.equals(id)
                && region.overlaps(engine.stateView(other).region()))) mergeMigration.scheduleMerge(id);
        }
        mergeMigration.attemptPendingMerges(level);
        return true;
    }

    public void flushWorldOutcome() {
        memberDeaths.confirmPendingDeaths();
        if (worldOutcomeDepth == 0) for (UUID departed : Set.copyOf(departuresDuringWorldOutcome)) {
            departuresDuringWorldOutcome.remove(departed); encounterDepartures.leave(departed);
        }
    }
    final ServerCombatConfig config;
    final ServerConsentCoordinator consent;
    final Map<UUID, CombatPersistenceEnvelope.CapturedSettings> capturedSettings = new HashMap<>();
    final Set<UUID> departuresDuringWorldOutcome = new HashSet<>();

    public void completeWorldOutcome(Runnable completion) {
        requireThread();
        worldOutcomeDepth++;
        try { completion.run(); }
        finally {
            worldOutcomeDepth--;
            if (worldOutcomeDepth == 0) {
                memberDeaths.confirmPendingDeaths();
                for (UUID departed : Set.copyOf(departuresDuringWorldOutcome)) {
                    departuresDuringWorldOutcome.remove(departed);
                    encounterDepartures.leave(departed);
                }
            }
        }
    }
    record StartRequestReceipt(UUID owner, UUID encounterId) {}
    record ExitRequestReceipt(UUID owner, UUID encounterId, long expectedVersion) {}
    int worldOutcomeDepth;

    public CombatPersistenceEnvelope.CapturedSettings settingsFor(UUID encounterId) {
        CombatPersistenceEnvelope.CapturedSettings settings = capturedSettings.get(
            engine.canonicalEncounterId(encounterId));
        if (settings == null) throw new IllegalStateException("encounter lacks captured settings");
        return settings;
    }

    public void noteDeath(UUID entityId) {
        memberDeaths.noteDeath(entityId);
    }

    /** ServerPlayer.die does not set LivingEntity.dead; called after its uncancelled native death path. */
    public void noteCompletedPlayerDeath(ServerPlayer player) {
        memberDeaths.noteCompletedPlayerDeath(player);
    }

    public void confirmPendingDeaths() {
        memberDeaths.confirmPendingDeaths();
    }

    public void queueMerge(EncounterAuthority.MergePlan plan) {
        mergeMigration.queueMerge(plan);
    }

    /** Successful insertion evidence is supplied by the bounded item execution scope. */
    public void joinGeneratedMob(ServerPlayer owner, Mob mob, UUID encounter, UUID summonStep) {
        encounterJoining.joinGeneratedMob(owner, mob, encounter, summonStep);
    }

    public void reconcileMemberLocations() {
        encounterJoining.reconcileMemberLocations();
    }

    public void tickConsent() { requireThread(); consent.tick(); }

    public void consentDisconnected(UUID player) { requireThread(); consent.disconnected(player); }

    public void respondToConsent(ServerPlayer player, EncounterProtocol.ConsentReply reply) {
        requireThread(); consent.reply(player, reply);
    }

    public void resyncConsent(ServerPlayer player, UUID request) { requireThread(); consent.resend(player, request); }

    public ConsentWindow.View consentView(UUID request) { requireThread(); return consent.view(request); }
    public record StartResult(StartDisposition status, StateView state, String reason) {
        public StartResult {
            Objects.requireNonNull(status); Objects.requireNonNull(reason);
            if (status == StartDisposition.NONE || (status == StartDisposition.STARTED) != (state != null))
                throw new IllegalArgumentException("invalid start result");
        }
    }

    public StartResult requestStart(ServerPlayer player, UUID operationId) {
        return encounterOpening.requestStart(player, operationId);
    }

    EncounterRegion sampleConsentRegion(ServerPlayer player, EncounterRegion.Discovery captured) {
        return encounterOpening.sampleConsentRegion(player, captured);
    }

    void commitConsentedEncounter(ServerPlayer anchor, EncounterRegion region, Set<UUID> players, Map<UUID, UUID> requestOwners) {
        encounterOpening.commitConsentedEncounter(anchor, region, players, requestOwners);
    }

    /** A successful EXIT stays queryable after membership and body control are released. */
    public boolean completedExitRetry(ServerPlayer player, UUID encounterId,
                                               UUID operationId, long expectedVersion) {
        return encounterDepartures.completedExitRetry(player, encounterId, operationId, expectedVersion);
    }

    public void rejectExitIdReuse(UUID operationId) {
        encounterDepartures.rejectExitIdReuse(operationId);
    }

    public void exitEncounter(ServerPlayer player, UUID encounterId, UUID operationId,
                              long expectedVersion) {
        encounterDepartures.exitEncounter(player, encounterId, operationId, expectedVersion);
    }

    /** Only bounded member facts; entity lookup never loads a chunk or scans unrelated mobs. */
    public EncounterAuthority.ExitAssessment assessExit(ServerPlayer player, UUID encounterId) {
        return encounterDepartures.assessExit(player, encounterId);
    }

    public boolean exitedRegion(Entity entity, UUID encounterId) {
        return encounterDepartures.exitedRegion(entity, encounterId);
    }

    public Set<UUID> stop(UUID encounterId) {
        return encounterCleanup.stop(encounterId);
    }

    public void leave(UUID entityId) {
        encounterDepartures.leave(entityId);
    }

    public void enterOutcome() { worldOutcomeDepth++; }

    public void exitOutcome() { if (worldOutcomeDepth <= 0) throw new IllegalStateException("unbalanced outcome boundary"); worldOutcomeDepth--; }

    public int outcomeDepth() { return worldOutcomeDepth; }

    public boolean recovering(UUID encounter) {
        return recoveryAudit.recoveryPending.contains(encounter) || encounterCleanup.pendingStops.contains(encounter) || encounterCleanup.stopping.contains(encounter);
    }

    public boolean waitingForRecovery(UUID member) {
        return recoveryAudit.recoveryPending.contains(engine.encounterOf(member));
    }

    public Map<UUID, CombatPersistenceEnvelope.CapturedSettings> capturedSettings() { return Map.copyOf(capturedSettings); }

    public Map<UUID, CombatPersistenceEnvelope.MergeBinding> mergeBindings() {
        return mergeMigration.mergeBindings();
    }

    public Map<UUID, EncounterAuthority.MergePlan> pendingMerges() {
        return mergeMigration.pendingMerges();
    }

    public ExitAuthorizations exitAuthorizations() {
        return encounterDepartures.exitAuthorizations();
    }

    public void restore(CombatPersistenceEnvelope saved) {
            capturedSettings.putAll(saved.capturedSettings());
            for (EncounterStateSnapshot.MergePlanState plan : saved.pendingMerges()) {
                EncounterAuthority.MergePlan restoredPlan = plan.restore();
                mergeMigration.pendingMerges.put(restoredPlan.primary(), restoredPlan);
            }
            for (var entry : saved.startReceipts().entrySet())
                encounterOpening.startReceipts.put(entry.getKey(), new StartRequestReceipt(
                    entry.getValue().owner(), entry.getValue().encounterId()));
            for (var entry : saved.exitReceipts().entrySet())
                encounterDepartures.exitReceipts.put(entry.getKey(), new ExitRequestReceipt(
                    entry.getValue().owner(), entry.getValue().encounterId(),
                    entry.getValue().expectedVersion()));
            mergeMigration.mergeBindings.putAll(saved.mergeBindings());
            encounterDepartures.exitAuthorizations.restore(saved.exitAuthorizations());
            capturedSettings.keySet().retainAll(engine.encounterIds());
            for (UUID encounterId : engine.encounterIds()) {
                engine.revokeRestoredPermits(encounterId);
                recoveryAudit.recoveryPending.add(encounterId);
            }
            if (!recoveryAudit.recoveryPending.isEmpty())
                persistence.changed();
    }

    public Map<UUID, CombatPersistenceEnvelope.StartReceipt> startReceipts() {
        return encounterOpening.startReceipts();
    }

    public Map<UUID, CombatPersistenceEnvelope.ExitReceipt> exitReceipts() {
        return encounterDepartures.exitReceipts();
    }

    void requireThread() { if (!server.isSameThread()) throw new IllegalStateException("encounter lifecycle requires server thread"); }

    boolean isMember(UUID id) { return engine.encounterOf(id) != null; }

    Entity resolve(UUID id) {
        for (ServerLevel level : server.getAllLevels()) { Entity entity = level.getEntity(id); if (entity != null) return entity; }
        return null;
    }

    void sync(StateView state) { projections.publish(state, movement::playerOperation, !recovering(state.id()), player -> encounterDepartures.assessExit(player, state.id()), vanillaEffects::display); }

    void clear(UUID member, UUID encounter, long version) { var player = server.getPlayerList().getPlayer(member); if (player != null) projections.clear(player, encounter, version); }

    static EncounterRegion.Point pointOf(Entity entity) { Vec3 center = entity.getBoundingBox().getCenter(); return new EncounterRegion.Point(center.x, center.y, center.z); }

    public EncounterAuthority.ResultPage results(UUID encounterId, int fromIndex, int limit) {
        return encounterHistory.results(encounterId, fromIndex, limit);
    }

    /** Resolve a terminal retry before checking current membership; this grants no new execution. */
    public OperationRecord.Result completedRetry(ServerPlayer player, UUID requestedEncounter,
                                                  UUID operationId, OperationRecord.Kind kind,
                                                  long expectedVersion, UUID targetId) {
        return encounterHistory.completedRetry(player, requestedEncounter, operationId, kind, expectedVersion, targetId);
    }

    public void resyncMember(ServerPlayer player, UUID requestedEncounter) {
        requireThread();
        UUID encounterId = engine.encounterOf(player.getUUID());
        if (requestedEncounter != null && !requestedEncounter.equals(encounterId)) {
            EncounterAuthority.View closed = engine.closedView(requestedEncounter);
            if (closed != null && closed.members().containsKey(player.getUUID()))
                projections.clear(player, requestedEncounter, closed.version());
        }
        if (encounterId != null) sync(engine.stateView(encounterId));
    }

    /** Translate only committed native targets; this never creates an Encounter in the ordinary world. */
    public void pullHostile(Mob mob) {
        encounterJoining.pullHostile(mob);
    }

    public boolean admitIntruder(UUID attackerId, UUID targetId) {
        return encounterJoining.admitIntruder(attackerId, targetId);
    }

    public void reanchor(UUID encounterId) {
        encounterJoining.reanchor(encounterId);
    }
    final Map<UUID, Long> turnStartedAt = new HashMap<>();

    public void turnStarted(UUID encounter) { turnStartedAt.put(encounter, host.clock()); encounterJoining.reanchor(encounter); }

    public void tickDeadlines() {
        requireThread();
        if (host.closing()) return;
        for (UUID failed : Set.copyOf(encounterCleanup.pendingStops)) {
            try { encounterCleanup.stop(failed); }
            catch (RuntimeException failure) {
                LOGGER.warn("Encounter {} still awaits owner cleanup", failed, failure);
            }
        }
        long now = host.clock();
        for (UUID encounterId : List.copyOf(engine.encounterIds())) {
            if (recovering(encounterId)) continue;
            StateView state = engine.stateView(encounterId);
            if (state.phase() != EncounterPhase.ACTIVE && state.phase() != EncounterPhase.CANDIDATE) continue;
            UUID current = state.current();
            if (current == null) continue;
            if (!(resolve(current) instanceof ServerPlayer player) || player.isDeadOrDying()) continue;
            long started = turnStartedAt.getOrDefault(encounterId, now);
            if (now - started < config.turnIdleSkipTicks()) continue;
            skipIdleTurn(encounterId, player);
        }
        world.expireStepDeadlines(config.executionDeadlineTicks());
        for (var evidence : List.copyOf(persistence.checkpoints().values())) {
            if (now - evidence.tick() < config.executionDeadlineTicks()) continue;
            // Only movement/approach may be force-terminated; actions complete normally.
            if (evidence.phase() != AbilityCheckpoint.Phase.APPROACH
                && evidence.phase() != AbilityCheckpoint.Phase.PREPARE) continue;
            UUID encounterId = engine.encounterOf(evidence.owner());
            if (encounterId == null || !engine.encounterIds().contains(encounterId)) continue;
            if (recovering(encounterId)) continue;
            if (engine.pendingOperation(encounterId, evidence.operation()) == null) continue;
            if (host.actionRunning(evidence.owner())) continue;
            DebugDiagnostics.log("EXECUTION_DEADLINE_STOP", () -> "encounter=" + encounterId
                + " op=" + evidence.operation() + " owner=" + evidence.owner());
            encounterCleanup.stop(encounterId);
            break;
        }
    }

    private void skipIdleTurn(UUID encounterId, ServerPlayer player) {
        try {
            if ((host.actionRunning(player.getUUID())
                || host.actionControlFault(player.getUUID())))
                host.cancelAction(player.getUUID(), "IDLE_TURN_SKIP");
            StateView state = engine.stateView(encounterId);
            if (!player.getUUID().equals(state.current()) || engine.hasPendingOperations(encounterId)) return;
            UUID operation = UUID.nameUUIDFromBytes(("dndturn:idle-skip:" + encounterId + ":" + state.round()
                + ":" + player.getUUID()).getBytes(StandardCharsets.UTF_8));
            host.endTurn(encounterId, player, operation, state.version());
            DebugDiagnostics.log("IDLE_TURN_SKIPPED", () -> "encounter=" + encounterId + " actor=" + player.getUUID());
        } catch (RuntimeException failure) {
            DebugDiagnostics.log("IDLE_TURN_SKIP_FAILED", () -> "encounter=" + encounterId
                + " actor=" + player.getUUID() + " error=" + failure.getMessage());
        }
    }

    public void expireHistory() {
        encounterHistory.expireHistory();
    }

    public void close() {
        encounterCleanup.stopping.clear(); encounterCleanup.pendingStops.clear(); recoveryAudit.recoveryPending.clear();
        turnStartedAt.clear(); memberDeaths.pendingDeaths.clear(); memberDeaths.completedPlayerDeaths.clear(); departuresDuringWorldOutcome.clear();
    }
}

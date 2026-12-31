package cc.sighs.dndturn.platform.server.movement;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.ai.MovementPorts.Driver;

import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.projection.PresentationIdentity;
import cc.sighs.dndturn.platform.projection.PresentationState;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

/** Owns movement leases, observed displacement, force attribution and movement receipts. */
public final class MovementExecutionCoordinator {
    final PlayerMovement playerMovement = new PlayerMovement(this);
    final MobNavigation mobNavigation = new MobNavigation(this);
    final MovementSettlement movementSettlement = new MovementSettlement(this);
    final ForcedMovement forcedMovement = new ForcedMovement(this);
    private final MovementLeases movementLeases = new MovementLeases(this);

    public void finishPlanMovement(ServerPlayer player) { playerMovement.finishPlayerMove(player); }

    public void finishPlanMovement(UUID owner) { var lease = playerMovement.playerMoves.get(owner); if (lease != null) playerMovement.closePlayerMove(lease); }

    public void finishPlanMovement(UUID owner, UUID operation) {
        var lease = playerMovement.playerMoves.get(owner);
        if (operation != null && lease != null && operation.equals(lease.operationId)) playerMovement.closePlayerMove(lease);
        var mobLease = mobNavigation.mobMoves.get(owner);
        if (operation != null && mobLease != null && operation.equals(mobLease.operationId)) mobNavigation.closeMobMove(mobLease, "plan movement finished");
    }

    /** Navigation is a child of an admitted PLAN, with the existing observed movement ledger. */
    public void beginMobPlanMovement(Mob mob, OperationRecord.Snapshot root, UUID operation, java.util.List<GridCell> route) {
        mobNavigation.beginMobPlanMovement(mob, root, operation, route);
    }

    /** Observe one vanilla body tick; the parent plan, never this driver, decides what happens next. */
    public void observeMobPlanMovement(Mob mob, UUID operation) {
        mobNavigation.observeMobPlanMovement(mob, operation);
    }

    public void beginPlanMovement(ServerPlayer player, UUID parent, UUID operation) {
        UUID id = engine.encounterOf(player.getUUID());
        var snapshot = new OperationRecord.Snapshot(operation, parent, id, player.getUUID(), player.getUUID(), null,
            host.clock(), engine.stateView(id).version(), null, null, OperationRecord.Kind.MOVE, generation);
        if (PlayerMovement.unsupportedPlayerMovement(player) || !engine.beginPlanStep(snapshot)) throw new IllegalStateException("plan movement rejected");
        playerMovement.playerMoves.put(player.getUUID(), new PlayerMoveLease(id, operation, player.getUUID()));
        host.sync(engine.stateView(id)); host.syncBodyStateTransitions();
    }
    static final class PlayerMoveLease {
        final UUID encounterId;
        final UUID operationId;
        final UUID playerId;
        int nextStep;
        int spentTicks;
        int observedSteps;
        long observedTick = Long.MIN_VALUE;
        boolean moved;
        boolean mixedTick;
        String forcedCause;
        int baseCost;
        boolean jumped;
        double presentationHorizontal;

        PlayerMoveLease(UUID encounterId, UUID operationId, UUID playerId) {
            this.encounterId = encounterId;
            this.operationId = operationId;
            this.playerId = playerId;
        }
    }
    static final class ForcedMovementEvidence {
        final UUID eventId;
        final UUID encounterId;
        final UUID sourceOperation;
        final String cause;
        final long sourceTick;
        long classifiedTick = Long.MIN_VALUE;

        ForcedMovementEvidence(UUID eventId, UUID encounterId, UUID sourceOperation,
                               String cause, long sourceTick) {
            this.eventId = eventId;
            this.encounterId = encounterId;
            this.sourceOperation = sourceOperation;
            this.cause = cause;
            this.sourceTick = sourceTick;
        }

        boolean available(long tick) {
            return tick >= sourceTick && tick <= sourceTick + 1
                && (classifiedTick == Long.MIN_VALUE || classifiedTick == tick);
        }

        String description() {
            return cause + " event=" + eventId
                + (sourceOperation == null ? "" : " sourceOperation=" + sourceOperation);
        }
    }
    static final class MobMoveLease {
        final UUID encounterId;
        final UUID operationId;
        final UUID mobId;
        final UUID ownerInstance;
        Vec3 previous;
        boolean previousGrounded;
        boolean previousWater;
        int step;
        int spent;
        int stalled;
        boolean pathStarted;
        boolean ticked;
        boolean budgetBlocked;
        int authorizedCost;
        boolean underreserveNextExpensiveStepForGameTest;
        Driver driver;

        MobMoveLease(UUID encounterId, UUID operationId, Mob mob) {
            this.encounterId = encounterId;
            this.operationId = operationId;
            this.mobId = mob.getUUID();
            this.ownerInstance = ((PresentationIdentity)mob).dndturn$presentationInstance();
            this.previous = mob.position();
            this.previousGrounded = mob.onGround();
            this.previousWater = mob.isInWater();
        }
    }
    enum MobObservation { NO_DISPLACEMENT, DISPLACED, TERMINAL_COMPLETED, TERMINAL_UNKNOWN }

    public boolean hasPlayerMoveLease(UUID playerId) {
        return playerMovement.hasPlayerMoveLease(playerId);
    }

    public boolean hasMobMoveLease(UUID mobId) {
        return mobNavigation.hasMobMoveLease(mobId);
    }

    /** Fault injection after path inspection; the body still runs through vanilla's real tick. */
    public void underreserveNextExpensiveMobStepForGameTest(UUID mobId) {
        mobNavigation.underreserveNextExpensiveMobStepForGameTest(mobId);
    }

    /** A completed vanilla knockback changed velocity; it can explain at most one movement tick. */
    public void noteKnockbackImpulse(LivingEntity target, UUID sourceOperation) {
        forcedMovement.noteKnockbackImpulse(target, sourceOperation);
    }

    public void noteMobTick(UUID mobId) {
        mobNavigation.noteMobTick(mobId);
    }

    public OperationRecord.Result beginPlayerMove(ServerPlayer actor, UUID operationId,
                                                                 long expectedVersion) {
        return playerMovement.beginPlayerMove(actor, operationId, expectedVersion);
    }

    /** Check the proposed packet before vanilla movement can consume a lease budget. */
    public boolean preparePlayerMovePacket(ServerPlayer actor, ServerboundMovePlayerPacket packet,
                                           boolean correctionPending) {
        return playerMovement.preparePlayerMovePacket(actor, packet, correctionPending);
    }

    public void observePlayerMovePacket(ServerPlayer actor, Vec3 before, boolean hasPosition,
                                        boolean groundedBefore, boolean waterBefore,
                                        boolean correctionPending) {
        playerMovement.observePlayerMovePacket(actor, before, hasPosition, groundedBefore, waterBefore, correctionPending);
    }

    public static boolean unsupportedPlayerMovement(ServerPlayer player) {
        return PlayerMovement.unsupportedPlayerMovement(player);
    }

    /** Settle only server ticks that actually contained accepted vanilla displacement. */
    public void finishMovementTicks() {
        requireThread();
        for (PlayerMoveLease lease : Set.copyOf(playerMovement.playerMoves.values())) {
            ServerPlayer actor = server.getPlayerList().getPlayer(lease.playerId);
            if (actor != null && PlayerMovement.unsupportedPlayerMovement(actor)) {
                // This runs once at the end of the server tick, after Level advanced gameTime.
                // An unsettled move here belongs to this tick even if the level clock changed.
                if (lease.moved) lease.mixedTick = true;
                playerMovement.closePlayerMove(lease, "special movement mode has no active movement permit");
                continue;
            }
            if (lease.moved) movementSettlement.settleMoveTick(lease);
        }
        long tick = host.clock();
        forcedMovement.forcedMovements.entrySet().removeIf(entry -> entry.getValue().sourceTick + 1 < tick);
    }

    /** Space controls leases; membership survives crossing the fixed region boundary. */
    public OperationRecord.Result finishPlayerMove(ServerPlayer actor) {
        return playerMovement.finishPlayerMove(actor);
    }

    public void reconcileMobMovementStep(Entity entity) {
        mobNavigation.reconcileMobMovementStep(entity);
    }
    long presentationMovementSequence;

    /** One bounded navigation owner; it cannot grant rules or body simulation. */
    public interface Host {
        boolean supportsMovement(Mob actor);
        Driver startMovement(Mob actor, java.util.List<GridCell> route);
        long clock();
        boolean allowsMove(ServerPlayer actor, Vec3 position);
        void sync(StateView state);
        void syncBodyStateTransitions();
        void reanchor(UUID encounter);
        boolean isEntityInsidePausedRegion(Entity entity);
        void movement(Entity actor, PresentationState.Movement movement);
        OperationRecord.Snapshot operationSnapshot(UUID operationId, UUID parentId, UUID encounterId,
                UUID owner, UUID source, UUID target, long tick, long version, GridCell sourceCell,
                GridCell targetCell, OperationRecord.Kind kind);
    }
    final MinecraftServer server;
    final EncounterAuthority engine;
    final UUID generation;
    final Host host;

    public MovementExecutionCoordinator(MinecraftServer server, EncounterAuthority engine, UUID generation, Host host) {
        this.server = server; this.engine = engine; this.generation = generation; this.host = host;
    }

    void requireThread() {
        if (!server.isSameThread()) throw new IllegalStateException("movement requires server thread");
    }

    Entity resolve(UUID id) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(id);
            if (entity != null) return entity;
        }
        return null;
    }

    private static EncounterRegion.Point pointOf(Entity entity) {
        Vec3 center = entity.getBoundingBox().getCenter();
        return new EncounterRegion.Point(center.x, center.y, center.z);
    }

    public UUID mobOperation(UUID owner) {
        return mobNavigation.mobOperation(owner);
    }

    public UUID playerOperation(UUID owner) {
        return playerMovement.playerOperation(owner);
    }

    public void finishMember(UUID owner, String reason) {
        movementLeases.finishMember(owner, reason);
    }

    public void finishEncounters(Set<UUID> encounters, String reason) {
        movementLeases.finishEncounters(encounters, reason);
    }

    public void forgetForce(UUID owner) {
        forcedMovement.forgetForce(owner);
    }

    public void close() {
        movementLeases.close();
    }

    public void restoreLeaseEvidence(List<cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence> leases) {
        movementLeases.restoreLeaseEvidence(leases);
    }

    public List<cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence> leaseEvidence() {
        return movementLeases.leaseEvidence();
    }
}

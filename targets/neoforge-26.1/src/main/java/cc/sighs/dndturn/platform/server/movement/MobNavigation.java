package cc.sighs.dndturn.platform.server.movement;

import cc.sighs.dndturn.domain.encounter.StateView;

import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.projection.PresentationIdentity;
import cc.sighs.dndturn.platform.projection.PresentationState;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator.*;

final class MobNavigation {
    private final MovementExecutionCoordinator coordinator;

    MobNavigation(MovementExecutionCoordinator owner) { this.coordinator = owner; }

    void beginMobPlanMovement(Mob mob, OperationRecord.Snapshot root, UUID operation, java.util.List<GridCell> route) {
        if (!(mob.level() instanceof ServerLevel level) || !level.getServer().isSameThread()
                || level.getEntity(mob.getUUID()) != mob || !mob.isAlive())
            throw new IllegalStateException("actor is not the current loaded server instance");
        if (!root.owner().equals(mob.getUUID()) || root.kind() != OperationRecord.Kind.PLAN
            || !root.equals(coordinator.engine.pendingOperation(root.encounterId(), root.operationId())))
            throw new IllegalStateException("admitted owner plan required");
        if (mob.isNoAi() || mob.isPassenger() || mob.hasControllingPassenger()
            || !coordinator.host.supportsMovement(mob))
            throw new IllegalStateException("Mob ground movement port unavailable");
        var snapshot = new OperationRecord.Snapshot(operation, root.operationId(), root.encounterId(), mob.getUUID(), mob.getUUID(),
            null, coordinator.host.clock(), coordinator.engine.stateView(root.encounterId()).version(), root.sourceCell(), route.getLast(),
            OperationRecord.Kind.MOVE, coordinator.generation);
        if (!coordinator.engine.beginPlanStep(snapshot)) throw new IllegalStateException("Mob plan movement rejected");
        var lease = new MobMoveLease(root.encounterId(), operation, mob);
        mobMoves.put(mob.getUUID(), lease);
        try {
            lease.driver = Objects.requireNonNull(coordinator.host.startMovement(mob, route), "movement driver");
            lease.pathStarted = true;
        } catch (RuntimeException failure) {
            closeMobMove(lease, "movement port could not start");
            throw failure;
        }
    }

    void observeMobPlanMovement(Mob mob, UUID operation) {
        var lease = mobMoves.get(mob.getUUID());
        if (lease == null || !lease.operationId.equals(operation)) return;
        if (!activeMobLease(lease)) { revokeMobLease(lease); return; }
        if (lease.ticked) {
            lease.ticked = false;
            var observation = settleMobDisplacement(mob, lease, coordinator.engine.stateView(lease.encounterId), lease.driver != null && lease.driver.owns(mob));
            if (observation == MobObservation.NO_DISPLACEMENT) lease.stalled++;
        }
        if (lease.budgetBlocked || lease.stalled >= 5 || lease.driver == null || !lease.driver.owns(mob) || lease.driver.done(mob))
            closeMobMove(lease, "navigation completed or interrupted");
    }

    final Map<UUID, MobMoveLease> mobMoves = new HashMap<>();

    boolean hasMobMoveLease(UUID mobId) {
        MobMoveLease lease = mobMoves.get(mobId);
        return lease != null && activeMobLease(lease);
    }

    void underreserveNextExpensiveMobStepForGameTest(UUID mobId) {
        coordinator.requireThread();
        if (!(coordinator.server instanceof net.minecraft.gametest.framework.GameTestServer))
            throw new IllegalStateException("Mob reservation fault injection requires GameTestServer");
        MobMoveLease lease = mobMoves.get(mobId);
        if (lease == null || !activeMobLease(lease))
            throw new IllegalStateException("no active Mob movement lease");
        lease.underreserveNextExpensiveStepForGameTest = true;
    }

    private boolean activeMobLease(MobMoveLease lease) {
        if (mobMoves.get(lease.mobId) != lease
            || !coordinator.engine.encounterIds().contains(lease.encounterId)
            || !lease.encounterId.equals(coordinator.engine.encounterOf(lease.mobId))) return false;
        Entity current = coordinator.resolve(lease.mobId);
        if (!(current instanceof Mob) || !lease.ownerInstance.equals(((PresentationIdentity)current).dndturn$presentationInstance())) return false;
        StateView state = coordinator.engine.stateView(lease.encounterId);
        return (state.phase() == EncounterPhase.ACTIVE || state.phase() == EncounterPhase.CANDIDATE)
            && lease.mobId.equals(state.current())
            && state.members().containsKey(lease.mobId)
            && coordinator.engine.pendingOperation(lease.encounterId, lease.operationId) != null;
    }

    void revokeMobLease(MobMoveLease lease) {
        if (mobMoves.remove(lease.mobId, lease)) {
            stopMobNavigation(lease);
        }
    }

    void noteMobTick(UUID mobId) {
        MobMoveLease lease = mobMoves.get(mobId);
        if (lease != null) {
            if (activeMobLease(lease)) lease.ticked = true;
            else revokeMobLease(lease);
        }
    }

    /** Advances only a leased Mob body. Decision and navigation remain separate. */
    private MobObservation settleMobDisplacement(Mob mob, MobMoveLease lease,
                                                  StateView state, boolean navigationOwned) {
        Vec3 before = lease.previous;
        boolean groundedBefore = lease.previousGrounded;
        boolean waterBefore = lease.previousWater;
        boolean displaced = before.distanceToSqr(mob.position()) > 1.0E-10;
        lease.previous = mob.position();
        lease.previousGrounded = mob.onGround();
        lease.previousWater = mob.isInWater();
        if (!coordinator.engine.encounterIds().contains(lease.encounterId)
            || coordinator.engine.pendingOperation(lease.encounterId, lease.operationId) == null) {
            revokeMobLease(lease);
            return MobObservation.TERMINAL_UNKNOWN;
        }
        if (!displaced) return MobObservation.NO_DISPLACEMENT;
        lease.stalled = 0;
        boolean horizontal = Math.abs(before.x - mob.getX()) > 1.0E-5
            || Math.abs(before.z - mob.getZ()) > 1.0E-5;
        boolean vertical = navigationOwned && lease.driver.controlsVerticalMotion(mob)
                && Math.abs(before.y - mob.getY()) > 1.0E-5;
        boolean jumped = !vertical && groundedBefore && !mob.onGround() && mob.getY() > before.y + 0.05;
        ForcedMovementEvidence force = coordinator.forcedMovement.availableForce(mob.getUUID(), coordinator.host.clock());
        boolean active = navigationOwned && force == null
            && (horizontal || vertical || jumped || ((waterBefore || mob.isInWater()) && mob.isJumping()));
        if (force != null) force.classifiedTick = coordinator.host.clock();
        int cost = active ? MovementSettlement.observedMoveCost(waterBefore || mob.isInWater() || lease.driver.crossedObstacle(), jumped) : 0;
        if (cost >= 2 && lease.underreserveNextExpensiveStepForGameTest
            && lease.authorizedCost < cost)
            lease.underreserveNextExpensiveStepForGameTest = false;
        int remaining = state.members().get(mob.getUUID()).movementTicks();
        if (cost > remaining || navigationOwned && cost > lease.authorizedCost) {
            try {
                coordinator.engine.publish(lease.encounterId, lease.operationId, lease.step,
                    OperationRecord.Outcome.UNKNOWN,
                    "navigation displaced beyond preauthorized movement mode: delta="
                        + mob.position().subtract(before) + " reserved=" + lease.authorizedCost
                        + " observed=" + cost + " remaining=" + remaining
                        + " pathOwned=" + navigationOwned,
                    0, 0, true);
                lease.step++;
            } finally {
                revokeMobLease(lease);
            }
            coordinator.host.sync(coordinator.engine.stateView(lease.encounterId));
            return MobObservation.TERMINAL_UNKNOWN;
        }
        boolean terminal = cost > 0 && remaining == cost;
        coordinator.engine.publish(lease.encounterId, lease.operationId, lease.step,
            terminal ? OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.ACCEPTED,
            active ? "vanilla Mob navigation displacement, preauthorized=" + lease.authorizedCost
                : "passive Mob displacement" + (force == null ? "" : " " + force.description()),
            cost, 0, terminal);
        coordinator.host.movement(mob, new PresentationState.Movement(lease.operationId, lease.step,
            ++coordinator.presentationMovementSequence, active ? PresentationState.Motion.ACTIVE
                : force != null ? PresentationState.Motion.FORCED : PresentationState.Motion.PASSIVE,
            mob.position().subtract(before).horizontalDistance()));
        lease.step++;
        lease.spent += cost;
        if (terminal) revokeMobLease(lease);
        coordinator.host.sync(coordinator.engine.stateView(lease.encounterId));
        return terminal ? MobObservation.TERMINAL_COMPLETED : MobObservation.DISPLACED;
    }

    private void stopMobNavigation(MobMoveLease lease) {
        Entity entity = coordinator.resolve(lease.mobId);
        if (entity instanceof Mob mob && lease.ownerInstance.equals(((PresentationIdentity)mob).dndturn$presentationInstance())
                && lease.driver != null) lease.driver.release(mob);
        lease.driver = null;
    }

    void closeMobMove(MobMoveLease lease, String reason) {
        if (mobMoves.get(lease.mobId) != lease) return;
        Entity entity = coordinator.resolve(lease.mobId);
        if (lease.ticked && entity instanceof Mob mob && lease.ownerInstance.equals(((PresentationIdentity)mob).dndturn$presentationInstance())
            && coordinator.engine.encounterIds().contains(lease.encounterId)) {
            lease.ticked = false;
            settleMobDisplacement(mob, lease, coordinator.engine.stateView(lease.encounterId),
                lease.pathStarted && lease.driver != null && lease.driver.owns(mob));
        }
        if (mobMoves.get(lease.mobId) != lease) return;
        if (coordinator.engine.encounterIds().contains(lease.encounterId)
            && coordinator.engine.pendingOperation(lease.encounterId, lease.operationId) != null)
            coordinator.engine.publish(lease.encounterId, lease.operationId, lease.step,
                lease.spent == 0 ? OperationRecord.Outcome.REJECTED : OperationRecord.Outcome.COMPLETED,
                reason, 0, 0, true);
        revokeMobLease(lease);
    }

    void reconcileMobMovementStep(Entity entity) {
        MobMoveLease lease = mobMoves.get(entity.getUUID());
        if (lease != null && !activeMobLease(lease)) {
            revokeMobLease(lease);
            lease = null;
        }
        if (lease == null) return;
        if (lease.pathStarted && entity instanceof Mob mob) {
            int remaining = coordinator.engine.stateView(lease.encounterId).members().get(entity.getUUID()).movementTicks();
            // Inspect the next vanilla navigation/control proposal and its loaded collision
            // corridor. Flat dry steps cost one; water and possible jumps need their own budget.
            int possibleCost = nextMobStepCost(mob, lease);
            if (possibleCost < 0 || remaining < possibleCost) {
                lease.budgetBlocked = true;
                closeMobMove(lease, "navigation budget or corridor invalidated");
                return;
            }
            lease.authorizedCost = possibleCost;
            if (lease.underreserveNextExpensiveStepForGameTest && possibleCost >= 2) {
                lease.authorizedCost = 1;
            }
            lease.driver.advance(mob);
        }
    }

    /** A provider's conservative budget estimate never replaces observed rule charges. */
    private static int nextMobStepCost(Mob mob, MobMoveLease lease) {
        if (lease.driver == null || !lease.driver.owns(mob)) return -1;
        int budget = lease.driver.nextStepBudget(mob);
        return budget >= 1 && budget <= 3 ? budget : -1;
    }

    UUID mobOperation(UUID owner) {
        var lease = mobMoves.get(owner); return lease == null ? null : lease.operationId;
    }
}

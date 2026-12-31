package cc.sighs.dndturn.platform.server.movement;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class MovementLeases {
    private final MovementExecutionCoordinator coordinator;

    MovementLeases(MovementExecutionCoordinator owner) { this.coordinator = owner; }

    void finishMember(UUID owner, String reason) {
        var player = coordinator.playerMovement.playerMoves.get(owner);
        if (player != null) coordinator.playerMovement.closePlayerMove(player);
        var mob = coordinator.mobNavigation.mobMoves.get(owner);
        if (mob != null) coordinator.mobNavigation.closeMobMove(mob, reason);
    }

    void finishEncounters(Set<UUID> encounters, String reason) {
        for (var lease : List.copyOf(coordinator.playerMovement.playerMoves.values()))
            if (encounters.contains(lease.encounterId)) coordinator.playerMovement.closePlayerMove(lease);
        for (var lease : List.copyOf(coordinator.mobNavigation.mobMoves.values()))
            if (encounters.contains(lease.encounterId)) coordinator.mobNavigation.closeMobMove(lease, reason);
    }

    void close() {
        RuntimeException releaseFailure = null;
        try {
            for (var lease : List.copyOf(coordinator.mobNavigation.mobMoves.values())) {
                try { coordinator.mobNavigation.revokeMobLease(lease); }
                catch (RuntimeException failure) {
                    if (releaseFailure == null) releaseFailure = failure;
                    else releaseFailure.addSuppressed(failure);
                }
            }
            if (releaseFailure != null) throw releaseFailure;
        } finally { coordinator.playerMovement.playerMoves.clear(); coordinator.forcedMovement.forcedMovements.clear(); }
    }

    private final List<cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence> restoredLeaseEvidence = new ArrayList<>();

    void restoreLeaseEvidence(List<cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence> leases) {
        restoredLeaseEvidence.addAll(leases);
    }

    List<cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence> leaseEvidence() {
        var result = new ArrayList<cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence>(restoredLeaseEvidence);
        for (var lease : coordinator.playerMovement.playerMoves.values()) result.add(new cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence(
                lease.encounterId, lease.operationId, lease.playerId, "PLAYER_MOVE", lease.nextStep, lease.spentTicks));
        for (var lease : coordinator.mobNavigation.mobMoves.values()) result.add(new cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope.LeaseEvidence(
                lease.encounterId, lease.operationId, lease.mobId, "MOB_MOVE", lease.step, lease.spent));
        return List.copyOf(result);
    }
}

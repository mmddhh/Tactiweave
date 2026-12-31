package cc.sighs.dndturn.platform.server.movement;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator.*;

final class ForcedMovement {
    private final MovementExecutionCoordinator coordinator;

    ForcedMovement(MovementExecutionCoordinator owner) { this.coordinator = owner; }

    /** Short-lived observed force events; vanilla's impulse grace is not proof of movement. */
    final Map<UUID, ForcedMovementEvidence> forcedMovements = new HashMap<>();

    void noteKnockbackImpulse(LivingEntity target, UUID sourceOperation) {
        coordinator.requireThread();
        UUID encounterId = coordinator.engine.encounterOf(target.getUUID());
        if (encounterId == null) return;
        long tick = coordinator.host.clock();
        forcedMovements.put(target.getUUID(), new ForcedMovementEvidence(
            UUID.randomUUID(), encounterId, sourceOperation, "vanilla knockback impulse", tick));
        PlayerMoveLease lease = coordinator.playerMovement.playerMoves.get(target.getUUID());
        if (lease != null && lease.moved && lease.observedTick == tick) {
            lease.mixedTick = true;
            lease.forcedCause = forcedMovements.get(target.getUUID()).description();
        }
    }

    ForcedMovementEvidence availableForce(UUID entityId, long tick) {
        ForcedMovementEvidence evidence = forcedMovements.get(entityId);
        return evidence != null && evidence.encounterId.equals(coordinator.engine.encounterOf(entityId))
            && evidence.available(tick) ? evidence : null;
    }

    void forgetForce(UUID owner) { forcedMovements.remove(owner); }
}

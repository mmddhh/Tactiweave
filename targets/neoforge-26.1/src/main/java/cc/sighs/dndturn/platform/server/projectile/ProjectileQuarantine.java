package cc.sighs.dndturn.platform.server.projectile;

import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class ProjectileQuarantine {
    private final ProjectileExecutionCoordinator coordinator;

    ProjectileQuarantine(ProjectileExecutionCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, CombatPersistenceEnvelope.QuarantinedProjectile> quarantinedProjectiles = new HashMap<>();

    void quarantineProjectile(UUID projectile, UUID encounter, UUID target, String reason) {
        quarantinedProjectiles.putIfAbsent(projectile, new CombatPersistenceEnvelope.QuarantinedProjectile(
            ArrowCollisions.arrowOperationId(projectile, target), encounter, target, reason));
        coordinator.persistence.changed();
    }

    boolean isProjectileQuarantined(UUID projectile) {
        coordinator.requireThread();
        return quarantinedProjectiles.containsKey(projectile);
    }

    Map<UUID, CombatPersistenceEnvelope.QuarantinedProjectile> quarantines() { return Map.copyOf(quarantinedProjectiles); }
}

package cc.sighs.dndturn.platform.server.projectile;

import cc.sighs.dndturn.platform.server.action.AbilityExecutors;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import cc.sighs.dndturn.platform.server.projectile.ProjectileExecutionCoordinator.*;

final class ProjectileRecovery {
    private final ProjectileExecutionCoordinator coordinator;

    ProjectileRecovery(ProjectileExecutionCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, PendingProjectileAttack> pendingProjectileAttacks = new HashMap<>();

    void noteArrowLeave(Entity arrow) {
        coordinator.requireThread();
        UUID projectileId = arrow.getUUID();
        Entity.RemovalReason reason = arrow.getRemovalReason();
        if (reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
            || reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER) return;
        UUID recorded = coordinator.projectileDomains.projectileSimulationDomains.remove(projectileId);
        PendingProjectileAttack waiting = pendingProjectileAttacks.remove(projectileId);
        if (recorded != null || waiting != null) coordinator.persistence.changed();
        if (waiting != null) {
            // The collision target can still belong to B while the arrow is simulated by A.
            // Removing the arrow before the merge must settle that pending collision in B.
            UUID encounterId = coordinator.engine.encounterOf(waiting.targetId());
            if (encounterId != null && coordinator.engine.encounterIds().contains(encounterId)) {
                ProjectileOrigin origin = coordinator.projectileSources.projectileOrigins.get(projectileId);
                UUID owner = origin == null || origin.ownerId() == null
                    ? projectileId : origin.ownerId();
                coordinator.engine.recordRestoredUnknown(encounterId,
                    ArrowCollisions.arrowOperationId(projectileId, waiting.targetId()), owner,
                    projectileId, waiting.targetId(), coordinator.host.clock(),
                    "projectile removed before pending cross-domain collision settled");
                coordinator.host.sync(coordinator.engine.stateView(encounterId));
            }
        }
        // A revoked scheduler lease is not evidence that the arrow never participated.
        // Launch history is retained for causal retries and reference-aware archival.
        ProjectileOrigin origin = coordinator.projectileSources.projectileOrigins.get(projectileId);
        if (recorded == null && !coordinator.projectileSources.retainedProjectileHistory.contains(projectileId)
            && (origin == null || origin.sourceEncounterId() == null)) {
            if (coordinator.projectileSources.projectileOrigins.remove(projectileId) != null) coordinator.persistence.changed();
        }
    }

    void restore(CombatPersistenceEnvelope saved) {
            coordinator.projectileSources.projectileOrigins.putAll(saved.projectileOrigins());
            coordinator.projectileDomains.projectileSimulationDomains.putAll(saved.projectileDomains());
            coordinator.projectileQuarantine.quarantinedProjectiles.putAll(saved.quarantinedProjectiles());
            for (var encounter : saved.rules().encounters()) {
                for (var operation : encounter.pending().values()) {
                    if (operation.source() != null && saved.projectileOrigins().containsKey(operation.source()))
                        coordinator.projectileQuarantine.quarantinedProjectiles.putIfAbsent(operation.source(),
                            new CombatPersistenceEnvelope.QuarantinedProjectile(operation.operationId(),
                                encounter.id(), operation.target(), "restored executing projectile effect cannot be replayed"));
                }
            }
            // Existing saved launch records may already be referenced by an ended domain.
            // Retention never grants scheduling or effect authorization.
            coordinator.projectileSources.retainedProjectileHistory.addAll(saved.projectileOrigins().keySet());
            for (var entry : saved.pendingProjectileAttacks().entrySet()) {
                pendingProjectileAttacks.put(entry.getKey(), new PendingProjectileAttack(
                    entry.getValue().targetId(), entry.getValue().sourceEncounterId()));
                coordinator.projectileQuarantine.quarantineProjectile(entry.getKey(), entry.getValue().sourceEncounterId(),
                    entry.getValue().targetId(), "restored pending collision requires evidence; replay forbidden");
            }
            coordinator.projectileSources.projectileAbilities.putAll(saved.projectileAbilities());
    }

    void auditAbilityRecovery(UUID encounter) {
        for (var entry : coordinator.projectileSources.projectileAbilities.entrySet()) {
            var origin = coordinator.projectileSources.projectileOrigins.get(entry.getKey());
            if (origin == null || origin.sourceEncounterId() == null
                || !coordinator.engine.canonicalEncounterId(origin.sourceEncounterId()).equals(encounter)) continue;
            try { AbilityExecutors.resolve(entry.getValue().invocation()); }
            catch (RuntimeException unavailable) {
                coordinator.projectileQuarantine.quarantineProjectile(entry.getKey(), encounter, entry.getValue().invocation().target().entity(),
                    "launch ability version unavailable; delayed effect cannot be replayed");
            }
        }
    }

    int reconcilePending(UUID encounterId) {
        int unknown = 0;
        for (var entry : Map.copyOf(pendingProjectileAttacks).entrySet()) {
            UUID projectileId = entry.getKey();
            UUID target = entry.getValue().targetId();
            // Before the merge the scheduler can be in A while the contact belongs to B.
            // The receipt must be filed in the target's ledger, as on live projectile removal.
            UUID ledger = coordinator.engine.encounterOf(target);
            if (ledger == null) {
                ledger = coordinator.engine.canonicalEncounterId(entry.getValue().sourceEncounterId());
                target = null;
            }
            if (!encounterId.equals(ledger)) continue;
            var origin = coordinator.projectileSources.projectileOrigins.get(projectileId);
            UUID owner = origin == null || origin.ownerId() == null ? projectileId : origin.ownerId();
            UUID operation = ArrowCollisions.arrowOperationId(projectileId, entry.getValue().targetId());
            var settled = coordinator.engine.resultFor(encounterId, operation);
            if (settled == null) {
                coordinator.engine.recordRestoredUnknown(encounterId, operation, owner, projectileId, target,
                        coordinator.host.clock(), "pending collision effects cannot be reconciled after restart; not replayed");
                unknown++;
            } else if (!projectileId.equals(settled.snapshot().source())
                    || !entry.getValue().targetId().equals(settled.snapshot().target())) {
                throw new IllegalStateException("pending projectile receipt conflicts with contact");
            }
            pendingProjectileAttacks.remove(projectileId);
            coordinator.persistence.changed();
        }
        return unknown;
    }

    Map<UUID, CombatPersistenceEnvelope.PendingProjectileAttack> pendingSnapshot() {
        Map<UUID, CombatPersistenceEnvelope.PendingProjectileAttack> pendingArrows = new HashMap<>();
        for (var entry : pendingProjectileAttacks.entrySet())
            pendingArrows.put(entry.getKey(), new CombatPersistenceEnvelope.PendingProjectileAttack(
                entry.getValue().targetId(), entry.getValue().sourceEncounterId()));
        return Map.copyOf(pendingArrows);
    }

    boolean hasPendingContact(UUID id) { return pendingProjectileAttacks.containsKey(id); }
}

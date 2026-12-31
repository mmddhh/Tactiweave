package cc.sighs.dndturn.platform.server.encounter;

import java.util.ArrayList;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;

final class EncounterCleanup {
    private final EncounterLifecycleCoordinator coordinator;

    EncounterCleanup(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    final Set<UUID> stopping = new HashSet<>();

    final Set<UUID> pendingStops = new HashSet<>();

    Set<UUID> stop(UUID encounterId) {
        coordinator.requireThread();
        if (!stopping.add(encounterId)) return Set.of();
        try { return stopOwned(encounterId); }
        finally { stopping.remove(encounterId); }
    }

    private Set<UUID> stopOwned(UUID encounterId) {
        var closedBefore = coordinator.engine.closedView(encounterId);
        Set<UUID> owners = coordinator.engine.encounterIds().contains(encounterId)
            ? Set.copyOf(coordinator.engine.stateView(encounterId).members().keySet())
            : closedBefore == null ? Set.of() : Set.copyOf(closedBefore.members().keySet());
        List<RuntimeException> failures = new ArrayList<>();
        for (UUID owner : owners) releaseStep(failures, () -> {
            UUID current = coordinator.engine.encounterOf(owner);
            if (current == null || current.equals(encounterId)) coordinator.host.cancelAction(owner, "encounter stopped");
        });
        releaseStep(failures, () -> coordinator.movement.finishEncounters(Set.of(encounterId), "encounter stopped"));
        for (UUID owner : owners) releaseStep(failures, () -> {
            UUID current = coordinator.engine.encounterOf(owner);
            if (current != null && !current.equals(encounterId)) return;
            if (coordinator.host.active() && coordinator.resolve(owner) instanceof LivingEntity living) coordinator.vanillaEffects.release(living);
            else coordinator.vanillaEffects.forget(owner);
        });
        Set<UUID> released;
        try { released = coordinator.engine.end(encounterId); }
        catch (RuntimeException failure) {
            pendingStops.add(encounterId);
            coordinator.persistence.changed();
            failures.forEach(failure::addSuppressed);
            throw failure; // Rule ownership remains; do not expose its world as unowned.
        }
        coordinator.recoveryAudit.recoveryPending.remove(encounterId);
        releaseStep(failures, coordinator.projectiles::revokeEndedProjectileDomains);
        for (UUID owner : owners) releaseStep(failures, () -> {
            if (coordinator.engine.encounterOf(owner) == null) coordinator.movement.forgetForce(owner);
        });
        coordinator.world.unbind(encounterId);
        coordinator.capturedSettings.remove(encounterId);
        coordinator.turnStartedAt.remove(encounterId);
        coordinator.mergeMigration.discardMergesContaining(encounterId);
        coordinator.mergeMigration.mergeFailures.remove(encounterId);
        coordinator.damageResolution.forget(encounterId);
        coordinator.actorStates.content().release(encounterId);
        releaseStep(failures, () -> coordinator.world.scheduledTicks().releaseEncounter(encounterId));
        EncounterAuthority.View closed = coordinator.engine.closedView(encounterId);
        if (closed != null) for (UUID member : owners)
            releaseStep(failures, () -> coordinator.clear(member, encounterId, closed.version()));
        releaseStep(failures, coordinator.host::syncBodyStateTransitions);
        coordinator.persistence.changed();
        if (!failures.isEmpty()) {
            pendingStops.add(encounterId);
            RuntimeException failure = new IllegalStateException("encounter stopped with incomplete owner releases");
            failures.forEach(failure::addSuppressed);
            throw failure;
        }
        pendingStops.remove(encounterId);
        return released;
    }

    private static void releaseStep(List<RuntimeException> failures, Runnable release) {
        try { release.run(); }
        catch (RuntimeException failure) { failures.add(failure); }
    }
}

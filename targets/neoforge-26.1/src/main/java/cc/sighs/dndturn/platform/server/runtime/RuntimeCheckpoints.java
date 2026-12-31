package cc.sighs.dndturn.platform.server.runtime;

import cc.sighs.dndturn.domain.encounter.EncounterStateSnapshot;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime.*;

final class RuntimeCheckpoints {
    private final EncounterRuntime coordinator;

    RuntimeCheckpoints(EncounterRuntime owner) { this.coordinator = owner; }

    void persistIfChanged() {
        coordinator.requireThread();
        coordinator.actorStates.persist();
        if (coordinator.persistence.recoveryFailed()) return;
        if (ServerRuntime.existingEncounter(coordinator.server)==coordinator) for (UUID id:coordinator.engine.encounterIds()) {
            if(coordinator.lifecycle.recovering(id)) continue;
            for(UUID member:coordinator.engine.stateView(id).members().keySet())
                if(coordinator.resolve(member) instanceof LivingEntity living) coordinator.vanillaEffects.capture(living);
            if (coordinator.projections.effectsChanged(coordinator.engine.stateView(id), coordinator.vanillaEffects::display)) coordinator.sync(coordinator.engine.stateView(id));
        }
        coordinator.persistence.persistIfChanged(coordinator.engine, coordinator.cumulativeServerTicks, this::captureCheckpoint);
        coordinator.actorStates.content()
            .retain(coordinator.engine.encounterIds());
    }

    private CombatPersistenceEnvelope captureCheckpoint(EncounterStateSnapshot rules) {
        var pendingArrows = coordinator.projectiles.pendingSnapshot();
        var starts = coordinator.lifecycle.startReceipts();
        var exits = coordinator.lifecycle.exitReceipts();
        var leases = coordinator.movement.leaseEvidence();
        return new CombatPersistenceEnvelope(rules, coordinator.cumulativeServerTicks, coordinator.projections.lastSequence(),
            coordinator.projections.sessions(), coordinator.lifecycle.capturedSettings(), coordinator.projectiles.origins(),
            coordinator.projectiles.domains(), pendingArrows,
            coordinator.lifecycle.pendingMerges().values().stream()
                .map(EncounterStateSnapshot.MergePlanState::capture).toList(),
            starts, exits, leases, coordinator.projectiles.quarantines(), coordinator.lifecycle.exitAuthorizations().snapshot(), coordinator.persistence.checkpoints(), coordinator.lifecycle.mergeBindings(), coordinator.projectiles.abilities(), coordinator.persistence.audits(),
            coordinator.vanillaEffects.owners(),coordinator.vanillaEffects.settlements(), coordinator.processes.snapshot(),
            coordinator.actorStates.content().snapshot(), coordinator.runtimeDecisions.mobDecisions.snapshot(coordinator.engine));
    }

    void persistNow() {
        coordinator.persistence.changed();
        persistIfChanged();
    }

    void advancePersistenceClock() {
        coordinator.requireThread();
        coordinator.cumulativeServerTicks = Math.addExact(coordinator.cumulativeServerTicks, 1);
        coordinator.actorStates.endServerTick(coordinator.cumulativeServerTicks);
        coordinator.world.advanceClock();
        if (coordinator.cumulativeServerTicks % 20 == 0) coordinator.lifecycle.expireHistory();
    }
}

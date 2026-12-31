package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.domain.encounter.StateView;
import java.util.ArrayList;
import static cc.sighs.dndturn.platform.server.world.WorldSimulationCoordinator.exactRegionChunks;
import static cc.sighs.dndturn.platform.server.world.WorldSimulationCoordinator.regionChunksLoaded;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

final class MergeMigration {
    private final EncounterLifecycleCoordinator coordinator;

    MergeMigration(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, CombatPersistenceEnvelope.MergeBinding> mergeBindings = new HashMap<>();

    final Map<UUID, EncounterAuthority.MergePlan> pendingMerges = new HashMap<>();

    final Map<UUID, String> mergeFailures = new HashMap<>();

    void scheduleMerge(UUID seed) {
        queueMerge(coordinator.engine.planMerge(seed));
    }

    void queueMerge(EncounterAuthority.MergePlan plan) {
        pendingMerges.entrySet().removeIf(entry -> {
            boolean replaced = entry.getValue().encounters().stream().anyMatch(plan.encounters()::contains);
            if (replaced) mergeFailures.remove(entry.getKey());
            return replaced;
        });
        pendingMerges.put(plan.primary(), plan);
        mergeFailures.remove(plan.primary());
    }

    void discardMergesContaining(UUID encounterId) {
        pendingMerges.entrySet().removeIf(entry -> {
            boolean removed = entry.getValue().encounters().contains(encounterId);
            if (removed) mergeFailures.remove(entry.getKey());
            return removed;
        });
    }

    private void repairMergeBindings(ServerLevel level) {
        for (var binding : List.copyOf(mergeBindings.values())) {
            // The recovery audit binds committed merges only after all participants are ready.
            if (coordinator.recoveryAudit.recoveryPending.contains(binding.primary())) continue;
            if (binding.phase() == CombatPersistenceEnvelope.MergePhase.BOUND || !coordinator.engine.encounterIds().contains(binding.primary())) continue;
            // PREPARED is not proof that the rules committed. Only aliases/result evidence can establish that.
            boolean committed = binding.sources().stream().allMatch(id -> coordinator.engine.canonicalEncounterId(id).equals(binding.primary()));
            if (!committed) continue;
            var region = coordinator.engine.stateView(binding.primary()).region();
            if (!region.dimension().equals(level.dimension().identifier().toString())) continue;
            if (!regionChunksLoaded(level, exactRegionChunks(region)) || !coordinator.world.scheduledTicks().canRebindMerge(binding.sources(), region))
                throw new IllegalStateException("committed merge awaits loaded owner bindings; simulation cannot advance");
            bindMergedOwners(level, binding, region);
        }
    }

    void bindMergedOwners(ServerLevel level, CombatPersistenceEnvelope.MergeBinding binding, EncounterRegion region) {
        coordinator.projections.bind(binding.primary(), binding.sequence());
        for (UUID id : binding.sources()) {
            if (id.equals(binding.primary())) continue;
            EncounterAuthority.View closed = coordinator.engine.closedView(id);
            coordinator.world.unbind(id); coordinator.capturedSettings.remove(id);
            coordinator.damageResolution.forget(id);
            if (closed != null) for (UUID member : closed.members().keySet()) coordinator.clear(member, id, closed.version());
        }
        coordinator.world.bind(binding.primary(), region);
        coordinator.world.scheduledTicks().rebindMerge(binding.sources(), binding.primary(), region);
        coordinator.encounterDepartures.exitAuthorizations.reconcile(coordinator.engine, coordinator::resolve);
        pendingMerges.remove(binding.primary());
        mergeFailures.remove(binding.primary());
        mergeBindings.put(binding.primary(), binding.at(CombatPersistenceEnvelope.MergePhase.BOUND));
        coordinator.host.persistNow();
    }

    /** Runs before any scheduled queue or world callback sees the newly merged projection. */
    void attemptPendingMerges(ServerLevel level) {
        repairMergeBindings(level);
        for (EncounterAuthority.MergePlan plan : List.copyOf(pendingMerges.values())) {
            if (plan.encounters().stream().anyMatch(coordinator::recovering)) continue;
            if (!plan.equals(pendingMerges.get(plan.primary()))) continue;
            if (!coordinator.engine.encounterIds().containsAll(plan.encounters())) {
                pendingMerges.remove(plan.primary());
                mergeFailures.remove(plan.primary());
                continue;
            }
            StateView primary = coordinator.engine.stateView(plan.primary());
            if (!primary.region().dimension().equals(level.dimension().identifier().toString())) continue;
            if (coordinator.engine.mergeWindowExpired(plan)) {
                try {
                    pendingMerges.put(plan.primary(), coordinator.engine.renewMergePlan(plan));
                } catch (IllegalStateException changed) {
                    scheduleMerge(plan.primary());
                }
                continue;
            }
            if (primary.phase() != EncounterPhase.ENVIRONMENT
                || primary.round() != plan.targetEnvironmentRound()) continue;
            EncounterAuthority.MergePlan working = plan;
            boolean ruleCommitted = false;
            boolean projectionCommitted = false;
            try {
                EncounterRegion sampled = null;
                boolean closureStable = false;
                for (int expansion = 0; expansion < coordinator.engine.encounterIds().size(); expansion++) {
                    sampled = sampleMergedRegion(level, working);
                    EncounterAuthority.MergePlan discovered = coordinator.engine.planMergeProjected(working.primary(), sampled);
                    if (discovered.encounters().equals(working.encounters())) {
                        closureStable = true;
                        break;
                    }
                    if (!discovered.encounters().containsAll(working.encounters()))
                        throw new IllegalStateException("resampling no longer covers a captured merge participant");
                    queueMerge(discovered);
                    working = discovered;
                }
                if (!closureStable) throw new IllegalStateException("merge overlap closure did not stabilize");
                StateView ready = coordinator.engine.stateView(working.primary());
                if (ready.phase() != EncounterPhase.ENVIRONMENT
                    || ready.round() != working.targetEnvironmentRound()
                    || coordinator.engine.mergeWindowExpired(working)) continue;
                coordinator.movement.finishEncounters(Set.copyOf(working.encounters()), "movement settled before merge boundary");
                Set<Long> chunks = exactRegionChunks(sampled);
                if (!regionChunksLoaded(level, chunks)
                    || !coordinator.world.scheduledTicks().canRebindMerge(working.encounters(), sampled))
                    throw new IllegalStateException("merged region or held tick chunks are not loaded and ticking");
                long mergedProjectionSequence = coordinator.projections.nextSequence();
                UUID mergeOperation = UUID.randomUUID();
                var binding = new CombatPersistenceEnvelope.MergeBinding(mergeOperation, working.primary(), working.encounters(),
                    CombatPersistenceEnvelope.MergePhase.PREPARED, mergedProjectionSequence);
                mergeBindings.put(working.primary(), binding);
                coordinator.host.persistNow();
                var contentMembers = new java.util.HashSet<UUID>();
                for (UUID source : working.encounters()) contentMembers.addAll(coordinator.engine.stateView(source).members().keySet());
                var mergedContent = coordinator.actorStates.content().prepareMerge(working.primary(),
                        Set.copyOf(working.encounters()), contentMembers);
                coordinator.engine.commitMerge(working, sampled,
                    mergeOperation, coordinator.host.clock());
                ruleCommitted = true;
                coordinator.actorStates.content().commitMerge(working.primary(), Set.copyOf(working.encounters()), mergedContent);
                mergeBindings.put(working.primary(), binding.at(CombatPersistenceEnvelope.MergePhase.RULES_COMMITTED));
                coordinator.host.persistNow();
                bindMergedOwners(level, binding, sampled);
                projectionCommitted = true;
                pendingMerges.remove(working.primary());
                mergeFailures.remove(working.primary());
                coordinator.sync(coordinator.engine.stateView(working.primary()));
                coordinator.host.syncBodyStateTransitions();
            } catch (RuntimeException failure) {
                if (ruleCommitted && !projectionCommitted)
                    throw new IllegalStateException("merge rules committed but world projection did not; "
                        + "refusing to advance a world tick with conflicting owners", failure);
                if (projectionCommitted) {
                    EncounterLifecycleCoordinator.LOGGER.error("Merge {} committed, but client synchronization failed",
                        working.primary(), failure);
                    continue;
                }
                String reason = failure.getClass().getSimpleName() + ": " + failure.getMessage();
                if (!reason.equals(mergeFailures.put(working.primary(), reason)))
                    EncounterLifecycleCoordinator.LOGGER.warn("Encounter merge {} is waiting: {}", working.primary(), reason);
            }
        }
    }

    private EncounterRegion sampleMergedRegion(ServerLevel level, EncounterAuthority.MergePlan plan) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        long version = 0;
        for (UUID id : plan.encounters()) {
            EncounterRegion region = coordinator.engine.stateView(id).region();
            var area = region.discovery();
            minX = Math.min(minX, area.minX()); minY = Math.min(minY, area.minY());
            minZ = Math.min(minZ, area.minZ());
            maxX = Math.max(maxX, area.maxX()); maxY = Math.max(maxY, area.maxY());
            maxZ = Math.max(maxZ, area.maxZ());
            version = Math.max(version, region.version());
        }
        var discovery = new EncounterRegion.Discovery(minX, minY, minZ, maxX, maxY, maxZ);
        // Only participating players anchor the merged field.
        List<Entity> anchors = new ArrayList<>();
        for (UUID id : plan.encounters()) {
            for (UUID member : coordinator.engine.stateView(id).members().keySet()) {
                Entity found = level.getEntity(member);
                if (found == null || !discovery.contains(EncounterLifecycleCoordinator.pointOf(found))) continue;
                if (found instanceof ServerPlayer) anchors.add(found);
            }
        }
        if (anchors.isEmpty()) throw new IllegalStateException("no loaded anchor in merged discovery");
        CombatPersistenceEnvelope.CapturedSettings settings = coordinator.settingsFor(plan.primary());
        return MinecraftRegionSampler.capturePlayers(level, anchors.get(0), discovery, anchors,
            settings.regionRadius(), Math.addExact(version, 1), settings.maxSampledChunks(), settings.maxAnchors());
    }

    Map<UUID, CombatPersistenceEnvelope.MergeBinding> mergeBindings() { return Map.copyOf(mergeBindings); }

    Map<UUID, EncounterAuthority.MergePlan> pendingMerges() { return Map.copyOf(pendingMerges); }
}

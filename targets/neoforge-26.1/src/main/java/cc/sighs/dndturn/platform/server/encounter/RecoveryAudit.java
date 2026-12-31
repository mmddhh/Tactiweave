package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.domain.encounter.StateView;
import net.minecraft.core.BlockPos;
import java.util.ArrayList;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.action.AbilityExecutors;
import static cc.sighs.dndturn.platform.server.world.WorldSimulationCoordinator.regionChunksLoaded;
import cc.sighs.dndturn.domain.ability.ProcessState;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.projection.PresentationIdentity;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;

final class RecoveryAudit {
    private final EncounterLifecycleCoordinator coordinator;

    RecoveryAudit(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    final Set<UUID> recoveryPending = new HashSet<>();

    /** Appends evidence without rewriting old results, acquiring leases or invoking behavior hooks. */
    private void auditAbilityRecovery(ServerLevel level, UUID encounter) {
        for (var process : coordinator.processes.snapshot().values()) {
            if (process.terminal() != null || !coordinator.engine.canonicalEncounterId(process.encounter()).equals(encounter)) continue;
            coordinator.processes.observe(process.id(), "TERMINAL", process.steps(), process.nativePending(),
                    ProcessState.Release.RELEASED, OperationRecord.Outcome.UNKNOWN,
                    "restart revoked old controls; semantic state retained; native callback not replayed");
        }
        for (var evidence : coordinator.persistence.checkpoints().values()) {
            if (!coordinator.engine.canonicalEncounterId(evidence.encounter()).equals(encounter)
                || evidence.phase() == AbilityCheckpoint.Phase.TERMINAL) continue;
            ActionFailure.Code code = ActionFailure.Code.UNKNOWN_EFFECT;
            String reason = "captured effects retained; old execution control revoked; action not replayed";
            try {
                AbilityExecutors.resolve(evidence.invocation());
                if (!(level.getEntity(evidence.owner()) instanceof LivingEntity body)) {
                    code = ActionFailure.Code.SOURCE_INVALID; reason = "actor unavailable; no chunks loaded; action not replayed";
                } else if (!evidence.ownerInstance().equals(((PresentationIdentity)body).dndturn$presentationInstance())) {
                    code = ActionFailure.Code.SOURCE_INVALID; reason = "actor instance replaced; old lease not restored";
                } else {
                    var owned = AbilityAdapterRegistry.facts(evidence.invocation()).source(coordinator.actorStates.context(body), evidence.invocation().hand());
                    if (!java.util.Objects.equals(owned, evidence.invocation().source())) {
                        code = ActionFailure.Code.SOURCE_INVALID; reason = "source changed; confirmed effects retained; action not replayed";
                    }
                }
            } catch (RuntimeException unavailable) {
                code = ActionFailure.Code.ABILITY_UNAVAILABLE; reason = "ability version or source adapter unavailable; action not replayed";
            }
            // RECONCILE_NATIVE: compare the recorded pre-state with the live world. This only
            // narrows the evidence; it never replays the callback or grants a new effect.
            if (code == ActionFailure.Code.UNKNOWN_EFFECT && evidence.before() != null) {
                int changed = 0;
                for (var block : evidence.before().blocks()) {
                    BlockPos pos = new BlockPos(block.cell().x(), block.cell().y(), block.cell().z());
                    if (!level.hasChunkAt(pos)) continue;
                    if (!level.getBlockState(pos).toString().equals(block.state())) changed++;
                }
                reason = changed == 0
                    ? "native reconciliation: recorded pre-state unchanged; no effect confirmed; not replayed"
                    : "native reconciliation: world differs from pre-state; effect unverified; not replayed";
            }
            coordinator.persistence.appendAudit(new CombatPersistenceEnvelope.RecoveryAudit(evidence.operation(), coordinator.generation,
                coordinator.host.clock(), code, reason));
        }
        coordinator.projectiles.auditAbilityRecovery(encounter);
        coordinator.persistence.changed();
    }

    void auditRestoredEncounters(ServerLevel level) {
        // A frozen/debug world has no environment scheduling opportunity. Candidate saves
        // must also be audited once simulation resumes: recoveryPending blocks their inputs.
        if (!level.tickRateManager().runsNormally() || level.isDebug()) return;
        String dimension = level.dimension().identifier().toString();
        for (UUID encounterId : Set.copyOf(recoveryPending)) {
            if (!coordinator.engine.encounterIds().contains(encounterId)) {
                recoveryPending.remove(encounterId);
                continue;
            }
            StateView state = coordinator.engine.stateView(encounterId);
            if (!dimension.equals(state.region().dimension())) continue;
            boolean regionLoaded = regionChunksLoaded(level, coordinator.world.chunks(encounterId));
            boolean allMembersPresent = state.members().keySet().stream()
                .allMatch(id -> level.getEntity(id) instanceof LivingEntity member && member.isAlive());
            // Availability is not evidence of a failed effect. Wait for natural loading/login;
            // recoveryPending keeps every execution path closed without advancing simulation.
            if (!regionLoaded || !allMembersPresent) continue;
            if (!state.members().keySet().stream().allMatch(id -> coordinator.actorStates.content()
                    .matchesMember(encounterId, (LivingEntity) level.getEntity(id), coordinator.actorStates))) continue;
            for (var id : state.members().keySet())
                coordinator.actorStates.content().bindRestored(encounterId, (LivingEntity)level.getEntity(id));
            var binding = coordinator.mergeMigration.mergeBindings.get(encounterId);
            if (binding != null && binding.phase() != CombatPersistenceEnvelope.MergePhase.BOUND
                && binding.sources().stream().allMatch(id -> coordinator.engine.canonicalEncounterId(id).equals(encounterId))) {
                if (!coordinator.world.scheduledTicks().canRebindMerge(binding.sources(), state.region())) continue;
                coordinator.mergeMigration.bindMergedOwners(level, binding, state.region());
            }
            String behaviorRecovery = coordinator.engine.exportSnapshot().encounters().stream().filter(e -> e.id().equals(encounterId))
                .flatMap(e -> e.pending().values().stream()).filter(e -> e.intent() != null)
                .map(e -> AbilityExecutors.recoveryReason(e.intent())).distinct().collect(java.util.stream.Collectors.joining("; "));
            auditAbilityRecovery(level, encounterId);
            resolveRestoredWork(encounterId);
            int unknown = coordinator.engine.failRestoredWork(encounterId, coordinator.host.clock(),
                behaviorRecovery.isEmpty() ? "restart evidence could not prove previous world effect" : behaviorRecovery);
            for(UUID owner:state.members().keySet()) if(level.getEntity(owner) instanceof LivingEntity living
                && !coordinator.vanillaEffects.reconcile(living)) {
                coordinator.engine.recordRestoredUnknown(encounterId,UUID.randomUUID(),owner,owner,owner,coordinator.host.clock(),
                    "participant effect/native save order mismatch; prior settlement is not replayed");
                unknown++;
            }
            // These contacts have durable quarantine records, revoked scheduling and a terminal
            // UNKNOWN receipt. They cannot run again or spend any participant's resources.
            int isolated = coordinator.projectiles.reconcilePending(encounterId);
            if (isolated > 0) EncounterLifecycleCoordinator.LOGGER.warn(
                    "Restored encounter {} isolated {} pending projectile contacts", encounterId, isolated);
            if (unknown > 0) {
                EncounterLifecycleCoordinator.LOGGER.warn("Restored encounter {} released: membersPresent={} unknownOperations={}",
                    encounterId, allMembersPresent, unknown);
                coordinator.encounterCleanup.stop(encounterId);
            } else {
                coordinator.projections.nextRevision(encounterId);
                if (coordinator.host.active()) coordinator.world.scheduledTicks().captureAll(level);
                coordinator.turnStartedAt.put(encounterId, coordinator.host.clock());
                coordinator.sync(coordinator.engine.stateView(encounterId));
            }
            recoveryPending.remove(encounterId);
        }
    }

    private void resolveRestoredWork(UUID encounterId) {
        for (var evidence : List.copyOf(coordinator.persistence.checkpoints().values())) {
            if (!coordinator.engine.canonicalEncounterId(evidence.encounter()).equals(encounterId)
                || evidence.phase() == AbilityCheckpoint.Phase.TERMINAL) continue;
            if (coordinator.engine.pendingOperation(encounterId, evidence.operation()) == null) continue;
            if (evidence.phase() == AbilityCheckpoint.Phase.APPROACH
                || evidence.phase() == AbilityCheckpoint.Phase.PREPARE) {
                terminalizeRestored(encounterId, evidence, OperationRecord.Outcome.INTERRUPTED,
                    "movement/approach terminated by restart; not replayed");
            } else if (observablyApplied(evidence)) {
                terminalizeRestored(encounterId, evidence, OperationRecord.Outcome.COMPLETED,
                    "restart completed from recorded observation; effect not re-applied");
            }
        }
    }

    private void terminalizeRestored(UUID encounterId, AbilityCheckpoint evidence,
                                     OperationRecord.Outcome outcome, String reason) {
        List<UUID> operations = new ArrayList<>();
        if (evidence.action() != null) operations.add(evidence.action());
        if (evidence.movement() != null) operations.add(evidence.movement());
        operations.add(evidence.operation());
        for (UUID operation : operations) {
            if (coordinator.engine.pendingOperation(encounterId, operation) == null) continue;
            try { coordinator.engine.finishRestoredOperation(encounterId, operation, outcome, reason); }
            catch (RuntimeException failure) {
                DebugDiagnostics.log("RESTORED_TERMINAL_FAILED", () -> "op=" + operation
                    + " outcome=" + outcome + " reason=" + failure.getMessage());
            }
        }
    }

    private static boolean observablyApplied(AbilityCheckpoint evidence) {
        var before = evidence.before();
        var observed = evidence.observed();
        if (before == null || observed == null) return false;
        for (var previous : before.blocks())
            for (var current : observed.blocks())
                if (current.cell().equals(previous.cell()) && !current.state().equals(previous.state())) return true;
        for (var previous : before.items())
            for (var current : observed.items())
                if (current.slot() == previous.slot()
                    && (current.count() != previous.count() || current.damage() != previous.damage()
                        || !current.revision().equals(previous.revision()))) return true;
        for (var previous : before.bodies())
            for (var current : observed.bodies())
                if (current.entity().equals(previous.entity())
                    && (current.health() != previous.health()
                        || current.absorption() != previous.absorption())) return true;
        return before.spawned().isEmpty() && !observed.spawned().isEmpty();
    }
}

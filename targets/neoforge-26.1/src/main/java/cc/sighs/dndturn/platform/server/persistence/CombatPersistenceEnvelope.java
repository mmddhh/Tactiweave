package cc.sighs.dndturn.platform.server.persistence;

import cc.sighs.dndturn.domain.ability.ProcessState;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.EncounterStateSnapshot;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.dndturn.platform.server.control.ExitAuthorizations;
import cc.sighs.dndturn.platform.server.checkpoint.VanillaEffectSettlementState;
import cc.sighs.dndturn.platform.server.encounter.ServerCombatConfig;
import cc.sighs.dndturn.platform.server.character.EncounterContent;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Target-owned execution metadata saved beside the common rule snapshot. */
public record CombatPersistenceEnvelope(EncounterStateSnapshot rules,
                                        long cumulativeServerTicks, long nextSessionSequence,
                                        Map<UUID, Long> sessionSequences,
                                        Map<UUID, CapturedSettings> capturedSettings,
                                        Map<UUID, ProjectileOrigin> projectileOrigins,
                                        Map<UUID, UUID> projectileDomains,
                                        Map<UUID, PendingProjectileAttack> pendingProjectileAttacks,
                                        List<EncounterStateSnapshot.MergePlanState> pendingMerges,
                                        Map<UUID, StartReceipt> startReceipts,
                                        Map<UUID, ExitReceipt> exitReceipts,
                                        List<LeaseEvidence> leases,
                                        Map<UUID, QuarantinedProjectile> quarantinedProjectiles,
                                        List<ExitAuthorizations.Grant> exitAuthorizations,
                                        Map<UUID, AbilityCheckpoint> abilities,
                                        Map<UUID, MergeBinding> mergeBindings,
                                        Map<UUID, ProjectileAbility> projectileAbilities,
                                        Map<UUID, RecoveryAudit> recoveryAudits,
                                        Map<UUID, VanillaEffectSettlementState.Owner> participantEffects,
                                        Map<UUID, VanillaEffectSettlementState.Settlement> turnSettlements,
                                        Map<UUID, ProcessState> processes,
                                        Map<UUID, EncounterContent> encounterContent,
                                        Map<UUID, cc.sighs.dndturn.platform.server.ai.MobTurnStrategies.Knowledge> knowledge) {

    public CombatPersistenceEnvelope {
        if (cumulativeServerTicks < 0 || nextSessionSequence < 0)
            throw new IllegalArgumentException("invalid execution save clock");
        Objects.requireNonNull(rules);
        sessionSequences = Map.copyOf(sessionSequences);
        capturedSettings = Map.copyOf(capturedSettings);
        projectileOrigins = Map.copyOf(projectileOrigins);
        projectileDomains = Map.copyOf(projectileDomains);
        pendingProjectileAttacks = Map.copyOf(pendingProjectileAttacks);
        pendingMerges = List.copyOf(pendingMerges);
        startReceipts = Map.copyOf(startReceipts);
        exitReceipts = Map.copyOf(exitReceipts);
        leases = List.copyOf(leases);
        quarantinedProjectiles = Map.copyOf(quarantinedProjectiles);
        exitAuthorizations = List.copyOf(exitAuthorizations);
        abilities = Map.copyOf(abilities);
        mergeBindings = Map.copyOf(mergeBindings);
        projectileAbilities = Map.copyOf(projectileAbilities);
        recoveryAudits = Map.copyOf(recoveryAudits);
        participantEffects = Map.copyOf(participantEffects);
        turnSettlements = Map.copyOf(turnSettlements);
        processes = Map.copyOf(processes);
        encounterContent = Map.copyOf(encounterContent);
        knowledge = Map.copyOf(knowledge);
        if (knowledge.size() > 4096) throw new IllegalArgumentException("AI memory bound");
        for (var entry : knowledge.entrySet()) {
            boolean valid = encounterContent.values().stream().map(c -> c.participants().get(entry.getKey()))
                    .anyMatch(member -> member != null && member.continuity().equals(entry.getValue().continuity()));
            if (!valid) throw new IllegalArgumentException("unbound perception memory");
        }
        if (processes.size() > 16384 || processes.entrySet().stream().anyMatch(e -> !e.getKey().equals(e.getValue().id())))
            throw new IllegalArgumentException("process checkpoint bounds");
        if (exitAuthorizations.stream().map(ExitAuthorizations.Grant::owner).distinct().count() != exitAuthorizations.size())
            throw new IllegalArgumentException("duplicate exit authorization");
        for (long sequence : sessionSequences.values())
            if (sequence < 0 || sequence > nextSessionSequence)
                throw new IllegalArgumentException("invalid session sequence");
    }

    /** Values that a live encounter will still consult after the server restarts. */
    public record CapturedSettings(double discoveryHorizontal, double discoveryVertical,
                                   double regionRadius, int maxSampledChunks,
                                   int maxAnchors, boolean tacticalKnockbackEnabled, double escapeDistance) {
        public CapturedSettings {
            if (!Double.isFinite(discoveryHorizontal) || discoveryHorizontal <= 0
                || !Double.isFinite(discoveryVertical) || discoveryVertical <= 0
                || !Double.isFinite(regionRadius) || regionRadius <= 0
                || !Double.isFinite(escapeDistance) || escapeDistance <= 0
                || maxSampledChunks < 1 || maxSampledChunks > 4096
                || maxAnchors < 1 || maxAnchors > 4096)
                throw new IllegalArgumentException("invalid captured combat settings");
        }

        public static CapturedSettings from(ServerCombatConfig config) {
            return new CapturedSettings(config.discoveryHorizontal(), config.discoveryVertical(),
                config.regionRadius(), config.maxSampledChunks(),
                config.maxAnchors(), config.tacticalKnockbackEnabled(), config.escapeDistance());
        }
    }

    public record RecoveryAudit(UUID operation, UUID generation, long tick, ActionFailure.Code code, String reason) {
        public RecoveryAudit {
            Objects.requireNonNull(operation); Objects.requireNonNull(generation); Objects.requireNonNull(code); Objects.requireNonNull(reason);
            if (tick < 0 || reason.length() > 512) throw new IllegalArgumentException("recovery audit");
        }
    }
    public record MobShot(UUID continuity, UUID ownerContinuity, UUID target, UUID targetContinuity, String action, UUID deflection) {
        public MobShot {
            Objects.requireNonNull(continuity);
            Objects.requireNonNull(ownerContinuity);
            Objects.requireNonNull(target);
            Objects.requireNonNull(targetContinuity);
            if (deflection != null && !"fireball".equals(action)) throw new IllegalArgumentException("invalid deflection");
            if (action.isBlank() || action.length() > 100) throw new IllegalArgumentException("invalid projectile action");
        }
    }
    public record ProjectileAbility(UUID root, ActionIntent invocation, MobShot shot) {
        public ProjectileAbility { Objects.requireNonNull(root); Objects.requireNonNull(invocation); }
    }
    public enum MergePhase { PREPARED, RULES_COMMITTED, BOUND }
    public record MergeBinding(UUID operation, UUID primary, Set<UUID> sources, MergePhase phase, long sequence) {
        public MergeBinding {
            Objects.requireNonNull(operation); Objects.requireNonNull(primary); Objects.requireNonNull(phase);
            sources = Set.copyOf(sources);
            if (!sources.contains(primary) || sources.size() < 2 || sequence < 0) throw new IllegalArgumentException("merge binding evidence");
        }
        public MergeBinding at(MergePhase next) { return new MergeBinding(operation, primary, sources, next, sequence); }
    }
    public record PendingProjectileAttack(UUID targetId, UUID sourceEncounterId) {}
    public record QuarantinedProjectile(UUID operationId, UUID encounterId, UUID targetId, String reason) {
        public QuarantinedProjectile {
            Objects.requireNonNull(operationId);
            Objects.requireNonNull(reason);
            if (reason.isBlank()) throw new IllegalArgumentException("quarantine requires evidence reason");
        }
    }
    public record StartReceipt(UUID owner, UUID encounterId) {}
    public record ExitReceipt(UUID owner, UUID encounterId, long expectedVersion) {}
    public record LeaseEvidence(UUID encounterId, UUID operationId, UUID ownerId,
                                String kind, int nextStep, int spentTicks) {}
}

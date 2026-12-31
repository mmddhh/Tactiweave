package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority.*;

final class EncounterMerge {
    private final EncounterAuthority coordinator;

    EncounterMerge(EncounterAuthority owner) { this.coordinator = owner; }

    MergePlan planMerge(UUID seedId) {
        return planMergeWithProjection(seedId, null);
    }

    MergePlan requestCausalMerge(UUID sourceId, UUID targetId) {
        Encounter source = coordinator.require(coordinator.canonicalEncounterId(sourceId));
        Encounter target = coordinator.require(coordinator.canonicalEncounterId(targetId));
        if (source == target
            || !source.region.dimension().equals(target.region.dimension()))
            throw new IllegalArgumentException("causal merge requires two encounters in one dimension");
        if (!source.causalMergeNeighbors.contains(target.id)) {
            long sourceRevision = Math.addExact(source.structuralRevision, 1);
            long targetRevision = Math.addExact(target.structuralRevision, 1);
            source.causalMergeNeighbors.add(target.id);
            target.causalMergeNeighbors.add(source.id);
            source.structuralRevision = sourceRevision;
            target.structuralRevision = targetRevision;
        }
        return planMerge(source.id);
    }

    MergePlan planMergeProjected(UUID seedId, EncounterRegion projectedRegion) {
        Objects.requireNonNull(projectedRegion);
        return planMergeWithProjection(seedId, projectedRegion);
    }

    private MergePlan planMergeWithProjection(UUID seedId, EncounterRegion projectedRegion) {
        Encounter seed = coordinator.require(seedId);
        if (projectedRegion != null && !seed.region.dimension().equals(projectedRegion.dimension()))
            throw new IllegalArgumentException("projected region dimension differs from seed");
        Set<UUID> component = new HashSet<>();
        component.add(seedId);
        boolean changed;
        do {
            changed = false;
            for (Encounter candidate : coordinator.encounters.values()) {
                if (component.contains(candidate.id)) continue;
                boolean adjacent = false;
                for (UUID memberId : component) {
                    EncounterRegion memberRegion = memberId.equals(seedId) && projectedRegion != null
                        ? projectedRegion : coordinator.encounters.get(memberId).region;
                    if (memberRegion.overlaps(candidate.region)
                        || coordinator.encounters.get(memberId).causalMergeNeighbors.contains(candidate.id)) {
                        adjacent = true;
                        break;
                    }
                }
                if (adjacent) {
                    component.add(candidate.id);
                    changed = true;
                }
            }
        } while (changed);
        if (component.size() < 2) throw new IllegalStateException("no overlapping encounter");
        Map<UUID, Long> versions = new HashMap<>();
        Map<UUID, Long> structuralRevisions = new HashMap<>();
        UUID primary = null;
        for (UUID id : component) {
            Encounter candidate = coordinator.encounters.get(id);
            versions.put(id, candidate.version);
            structuralRevisions.put(id, candidate.structuralRevision);
            if (primary == null || comparePriority(candidate, coordinator.encounters.get(primary)) > 0) primary = id;
        }
        Encounter primaryEncounter = coordinator.encounters.get(primary);
        long targetRound = primaryEncounter.phase == EncounterPhase.ENVIRONMENT
            && primaryEncounter.environmentStepAuthorized
            ? Math.addExact(primaryEncounter.round, 1) : primaryEncounter.round;
        return new MergePlan(component, versions, structuralRevisions, primary, targetRound,
            projectedRegion);
    }

    boolean mergeWindowExpired(MergePlan plan) {
        Objects.requireNonNull(plan);
        Encounter primary = coordinator.require(plan.primary());
        return primary.round > plan.targetEnvironmentRound()
            || primary.round == plan.targetEnvironmentRound() && primary.environmentStepAuthorized;
    }

    MergePlan renewMergePlan(MergePlan plan) {
        if (!mergeWindowExpired(plan)) throw new IllegalStateException("merge window has not expired");
        if (!planMergeWithProjection(plan.primary(), plan.projectedRegion())
            .encounters().equals(plan.encounters()))
            throw new IllegalStateException("merge component changed");
        Map<UUID, Long> versions = new HashMap<>();
        for (UUID id : plan.encounters()) {
            Encounter participant = coordinator.require(id);
            if (!Objects.equals(plan.structuralRevisions().get(id), participant.structuralRevision))
                throw new IllegalStateException("merge participant changed");
            versions.put(id, participant.version);
        }
        Encounter primary = coordinator.require(plan.primary());
        long nextEntry = primary.phase == EncounterPhase.ENVIRONMENT && primary.environmentStepAuthorized
            ? Math.addExact(primary.round, 1) : primary.round;
        return new MergePlan(plan.encounters(), versions, plan.structuralRevisions(),
            plan.primary(), nextEntry, plan.projectedRegion());
    }

    OperationRecord.Result commitMerge(MergePlan plan, EncounterRegion sampledRegion,
                                              UUID operationId, long serverTick) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(sampledRegion);
        Objects.requireNonNull(operationId);
        MergeReceipt previous = coordinator.committedMerges.get(operationId);
        if (previous != null) {
            if (!previous.plan().equals(plan) || !sameRegion(previous.region(), sampledRegion)
                || previous.serverTick() != serverTick)
                throw new IllegalStateException("merge operation ID payload conflict");
            return coordinator.resultFor(previous.primary(), operationId);
        }
        Encounter primary = coordinator.require(plan.primary());
        if (!planMergeProjected(plan.primary(), sampledRegion).encounters().equals(plan.encounters())
            || primary.phase != EncounterPhase.ENVIRONMENT || primary.environmentRemaining < 1
            || primary.round != plan.targetEnvironmentRound() || primary.environmentStepAuthorized)
            throw new IllegalStateException("merge is not at the captured environment boundary");
        long nextVersion = Math.addExact(primary.version, 1);
        long nextStructuralRevision = Math.addExact(primary.structuralRevision, 1);
        long migratedEligibleRound = Math.addExact(primary.round, 1);
        Map<UUID, Member> members = new LinkedHashMap<>(primary.members);
        Set<Relation> hostile = new HashSet<>(primary.hostile);
        Set<UUID> firstAttempts = new HashSet<>(primary.attackersWithRegisteredAttempt);
        Map<UUID, OperationRecord.Result> finalResults = new HashMap<>(primary.operations.finalResults);
        Map<UUID, Map<Integer, OperationRecord.Result>> stepResults = new HashMap<>(primary.operations.stepResults);
        Map<UUID, OperationRecord.Snapshot> causes = new HashMap<>(primary.operations.causes);
        Map<UUID, PermitState> permits = new HashMap<>(primary.permits);
        Map<UUID, Integer> childrenByRoot = new HashMap<>(primary.operations.childrenByRoot);
        Set<UUID> completedSteps = new HashSet<>(primary.completedEnvironmentSteps);
        List<OperationRecord.Result> history = new ArrayList<>(primary.operations.history);
        List<Encounter> sources = plan.encounters().stream().filter(id -> !id.equals(primary.id))
            .sorted().map(coordinator::require).toList();
        long greatestRegionVersion = primary.region.version();
        for (UUID id : plan.encounters()) {
            Encounter participant = coordinator.require(id);
            if (!Objects.equals(plan.structuralRevisions().get(id), participant.structuralRevision)
                || !participant.region.dimension().equals(primary.region.dimension())
                || participant.authorizedEnvironmentStep != null || !participant.operations.pending.isEmpty())
                throw new IllegalStateException("merge participant changed or has executing work");
            greatestRegionVersion = Math.max(greatestRegionVersion, participant.region.version());
        }
        if (!sampledRegion.dimension().equals(primary.region.dimension())
            || sampledRegion.version() <= greatestRegionVersion)
            throw new IllegalArgumentException("merge requires a new region version in the same dimension");
        if (causes.containsKey(operationId) || finalResults.containsKey(operationId)
            || completedSteps.contains(operationId) || permits.containsKey(operationId))
            throw new IllegalStateException("merge operation ID already used");
        Map<UUID, Long> sourceVersions = new HashMap<>();
        for (Encounter source : sources) {
            sourceVersions.put(source.id, Math.addExact(source.version, 1));
            for (var entry : source.members.entrySet())
                if (members.putIfAbsent(entry.getKey(), entry.getValue()) != null)
                    throw new IllegalStateException("member belongs to two merge participants");
            hostile.addAll(source.hostile);
            firstAttempts.addAll(source.attackersWithRegisteredAttempt);
            mergeUnique(finalResults, source.operations.finalResults);
            mergeUnique(stepResults, source.operations.stepResults);
            mergeUnique(causes, source.operations.causes);
            Map<UUID, PermitState> translatedPermits = new HashMap<>();
            for (var entry : source.permits.entrySet()) {
                PermitState original = entry.getValue();
                PermitState translated = new PermitState(original.permit);
                translated.used = original.used;
                translated.effectiveValidThroughRound = original.effectiveValidThroughRound < source.round
                    ? -1 : Math.addExact(primary.round, original.effectiveValidThroughRound - source.round);
                translatedPermits.put(entry.getKey(), translated);
            }
            mergeUnique(permits, translatedPermits);
            mergeUnique(childrenByRoot, source.operations.childrenByRoot);
            for (UUID step : source.completedEnvironmentSteps)
                if (!completedSteps.add(step)) throw new IllegalStateException("duplicate environment step ID");
            history.addAll(source.operations.history);
        }
        if (causes.containsKey(operationId) || finalResults.containsKey(operationId)
            || completedSteps.contains(operationId) || permits.containsKey(operationId))
            throw new IllegalStateException("merge operation ID already used");
        OperationRecord.Snapshot snapshot = new OperationRecord.Snapshot(operationId, null,
            primary.id, primary.id, primary.id, null, serverTick, primary.version,
            null, null, OperationRecord.Kind.MERGE, coordinator.observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            OperationRecord.Outcome.COMPLETED, "connected encounters merged", 0, 0, nextVersion, true);
        for (Encounter source : sources) {
            View closed = new View(source.id, EncounterPhase.ENDED,
                sourceVersions.get(source.id), null, source.order, null,
                EncounterAuthority.memberViews(source), source.operations.history, source.region, source.round);
            for (Member member : source.members.values()) member.eligibleRound = migratedEligibleRound;
            coordinator.closedEncounters.put(source.id, closed);
            coordinator.encounters.remove(source.id);
            coordinator.mergedInto.put(source.id, primary.id);
            for (UUID member : source.members.keySet()) coordinator.membership.put(member, primary.id);
        }
        for (Encounter participant : coordinator.encounters.values())
            participant.causalMergeNeighbors.removeAll(plan.encounters());
        primary.causalMergeNeighbors.clear();
        primary.members.clear(); primary.members.putAll(members);
        primary.hostile.clear(); primary.hostile.addAll(hostile);
        primary.attackersWithRegisteredAttempt.clear();
        primary.attackersWithRegisteredAttempt.addAll(firstAttempts);
        primary.operations.finalResults.clear(); primary.operations.finalResults.putAll(finalResults);
        primary.operations.stepResults.clear(); primary.operations.stepResults.putAll(stepResults);
        primary.operations.causes.clear(); primary.operations.causes.putAll(causes);
        primary.permits.clear(); primary.permits.putAll(permits);
        primary.operations.childrenByRoot.clear(); primary.operations.childrenByRoot.putAll(childrenByRoot);
        primary.completedEnvironmentSteps.clear(); primary.completedEnvironmentSteps.addAll(completedSteps);
        primary.operations.history.clear(); primary.operations.history.addAll(history);
        primary.operations.recordTerminal(result);
        primary.region = sampledRegion;
        primary.version = nextVersion;
        primary.structuralRevision = nextStructuralRevision;
        coordinator.committedMerges.put(operationId, new MergeReceipt(plan, sampledRegion, serverTick, primary.id));
        return result;
    }

    private static <T> void mergeUnique(Map<UUID, T> destination, Map<UUID, T> source) {
        for (var entry : source.entrySet())
            if (destination.putIfAbsent(entry.getKey(), entry.getValue()) != null)
                throw new IllegalStateException("duplicate operation identity in merge participants");
    }

    private static boolean sameRegion(EncounterRegion first, EncounterRegion second) {
        return first.dimension().equals(second.dimension()) && first.discovery().equals(second.discovery())
            && first.anchors().equals(second.anchors()) && first.radius() == second.radius()
            && first.version() == second.version();
    }

    int comparePriority(Encounter first, Encounter second) {
        InitiativeRoll firstCurrent = priorityOf(first);
        InitiativeRoll secondCurrent = priorityOf(second);
        if (firstCurrent == null || secondCurrent == null) {
            if (firstCurrent != null) return 1;
            if (secondCurrent != null) return -1;
        } else {
            int initiative = Integer.compare(firstCurrent.initiative(), secondCurrent.initiative());
            if (initiative != 0) return initiative;
            int tieBreak = Integer.compare(secondCurrent.tieBreak(), firstCurrent.tieBreak());
            if (tieBreak != 0) return tieBreak;
        }
        return second.id.compareTo(first.id);
    }

    private Member currentMember(Encounter encounter) {
        if (encounter.phase == EncounterPhase.ENVIRONMENT || encounter.order.isEmpty()) return null;
        return encounter.members.get(encounter.order.get(encounter.cursor));
    }

    private InitiativeRoll priorityOf(Encounter encounter) {
        Member current = currentMember(encounter);
        return current == null ? encounter.boundaryPriority
            : new InitiativeRoll(current.initiative, current.tieBreak);
    }
}

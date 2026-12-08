package cc.sighs.tactiweave.domain.encounter;

import cc.sighs.tactiweave.domain.action.ActionIntent;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.AbilityRegistry;
import cc.sighs.tactiweave.domain.ability.ActionCost;
import cc.sighs.tactiweave.domain.action.ExecutionRequest;
import cc.sighs.tactiweave.domain.encounter.operation.ActionFailure;
import cc.sighs.tactiweave.domain.encounter.operation.DamageTrace;
import cc.sighs.tactiweave.domain.encounter.operation.ExecutionConclusion;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.tactiweave.domain.encounter.time.RoundTime;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.domain.mob.ModeMovement;
import cc.sighs.tactiweave.domain.mob.MovementMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/** Single server-thread owner of encounter rules and immutable operation results. */
public final class EncounterAuthority {
    public record TurnBoundary(UUID encounter, long round, UUID actor) {}
    private java.util.function.Consumer<TurnBoundary> actorTurnObserver = boundary -> {};
    /** Runs after the turn commit; may re-anchor its field, but must not advance another turn. */
    public void bindActorTurnObserver(java.util.function.Consumer<TurnBoundary> observer) {
        actorTurnObserver = Objects.requireNonNull(observer);
    }
    public enum DomainKind { WORLD, ENCOUNTER }
    public record Domain(DomainKind kind, UUID encounterId) {
        public Domain {
            Objects.requireNonNull(kind);
            if ((kind == DomainKind.ENCOUNTER) != (encounterId != null)) throw new IllegalArgumentException("domain id");
        }
        public static Domain world() { return new Domain(DomainKind.WORLD, null); }
        public static Domain encounter(UUID id) { return new Domain(DomainKind.ENCOUNTER, id); }
    }
    /** Search envelope for the unfinished tactical prototype, not the final encounter area. */
    public record Bounds(String dimension, GridCell min, GridCell max) {
        public Bounds {
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(min);
            Objects.requireNonNull(max);
            if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) throw new IllegalArgumentException("bounds");
        }
        public boolean contains(GridCell cell) {
            return cell.x() >= min.x() && cell.x() <= max.x()
                && cell.y() >= min.y() && cell.y() <= max.y()
                && cell.z() >= min.z() && cell.z() <= max.z();
        }
    }

    public record View(UUID id, EncounterPhase phase, long version, Bounds bounds, List<UUID> order,
                       UUID current, Map<UUID, MemberView> members, List<OperationRecord.Result> results,
                       EncounterRegion region, long round) {
        public View { order = List.copyOf(order); members = Map.copyOf(members); results = List.copyOf(results); }
    }
    /** Turn state without copying the ever-growing result history. */

    public record ResultPage(int fromIndex, int nextIndex, int total, List<OperationRecord.Result> results) {
        public ResultPage { results = List.copyOf(results); }
    }
    /** Captured choice for a connected overlap component; never recompute it after turns advance. */
    public record MergePlan(Set<UUID> encounters, Map<UUID, Long> versions,
                            Map<UUID, Long> structuralRevisions, UUID primary,
                            long targetEnvironmentRound, EncounterRegion projectedRegion) {
        public MergePlan {
            encounters = Set.copyOf(encounters);
            versions = Map.copyOf(versions);
            structuralRevisions = Map.copyOf(structuralRevisions);
            Objects.requireNonNull(primary);
            if (encounters.size() < 2 || !encounters.equals(versions.keySet())
                || !encounters.equals(structuralRevisions.keySet()) || !encounters.contains(primary)
                || targetEnvironmentRound < 0)
                throw new IllegalArgumentException("merge plan participants");
        }
    }
    static final class Member {
        final UUID id;
        final int movementBudget;
        final ActionEconomy economy;
        int initiative;
        int tieBreak;
        long eligibleRound;
        boolean dodging;
        boolean disengaged;
        boolean preserveSpentActionOnNextTurn;
        Member(UUID id, int movementTicks, TurnAllowance allowance) { this.id = id; this.movementBudget = movementTicks; economy = new ActionEconomy(movementTicks, allowance); }
        MemberView view() { return new MemberView(id, initiative, tieBreak, economy.movementTicks(),
            economy.hasAction(), economy.hasReaction(), dodging, disengaged, eligibleRound, economy.balance()); }
    }
    static final class Encounter {
        final UUID id;
        final TurnParticipant environment;
        final int movementTicksPerTurn;
        final int environmentTicks;
        EncounterRegion region;
        EncounterPhase phase = EncounterPhase.CANDIDATE;
        long version;
        long structuralRevision;
        long round;
        int cursor;
        int environmentRemaining;
        long environmentTime;
        UUID authorizedEnvironmentStep;
        /** Once any simulation step is authorized, this entry can no longer accept a merge. */
        boolean environmentStepAuthorized;
        InitiativeRoll boundaryPriority;
        final Map<UUID, Member> members = new LinkedHashMap<>();
        final Set<Relation> hostile = new HashSet<>();
        /** A projectile attack can connect sessions before their fixed regions overlap. */
        final Set<UUID> causalMergeNeighbors = new HashSet<>();
        final List<UUID> order = new ArrayList<>();
        final OperationLedger operations = new OperationLedger();
        /** Accepted identities survive completion so delayed effects keep their original cause. */
        /** The first accepted attack consumes this Encounter-scoped entitlement, even on a miss. */
        final Set<UUID> attackersWithRegisteredAttempt = new HashSet<>();
        final Map<UUID, PermitState> permits = new HashMap<>();
        final Set<UUID> completedEnvironmentSteps = new HashSet<>();
        Encounter(UUID id, EncounterRegion region, int movementTicksPerTurn, int environmentTicks) {
            this.id = id; this.region = Objects.requireNonNull(region, "active encounter requires an exact region");
            this.environment = TurnParticipant.environment(id);
            if (movementTicksPerTurn < 1 || environmentTicks < 1) throw new IllegalArgumentException("tick budget");
            this.movementTicksPerTurn = movementTicksPerTurn;
            this.environmentTicks = environmentTicks;
        }
    }
    record Relation(UUID source, UUID target) {}
    record InitiativeRoll(int initiative, int tieBreak) {}
    static final class PermitState {
        final OutcomePermit permit;
        int used;
        long effectiveValidThroughRound;
        PermitState(OutcomePermit permit) {
            this.permit = permit;
            this.effectiveValidThroughRound = permit.validThroughRound();
        }
    }

    /** A server-issued capability for a particular causal effect, never a client intent. */
    public record OutcomePermit(UUID id, UUID encounterId, UUID parentId, UUID source,
                               Set<UUID> targets, Set<EncounterPhase> phases, int maxUses, long validThroughRound, boolean capturedWorldTargets) {
        public OutcomePermit {
            Objects.requireNonNull(id);
            Objects.requireNonNull(encounterId);
            Objects.requireNonNull(parentId);
            Objects.requireNonNull(source);
            targets = Set.copyOf(targets);
            phases = Set.copyOf(phases);
            if (targets.isEmpty() || phases.isEmpty() || maxUses < 1 || validThroughRound < 0
                || phases.contains(EncounterPhase.ENDED)) throw new IllegalArgumentException("effect permit scope");
        }
    }
    private AbilityRegistry abilities = new AbilityRegistry();
    private boolean definitionsBound;
    /** Bind once before installing the live server epoch. A registry is frozen for this engine lifetime. */
    public void bindAbilityDefinitions(AbilityRegistry definitions) {
        if (definitionsBound || observationEpoch != null) throw new IllegalStateException("ability definitions already bound");
        abilities = Objects.requireNonNull(definitions);
        abilities.freeze();
        definitionsBound = true;
    }
    private final Map<UUID, Encounter> encounters = new LinkedHashMap<>();
    private final Map<UUID, View> closedEncounters = new HashMap<>();
    private final Map<UUID, UUID> membership = new HashMap<>();
    record MergeReceipt(MergePlan plan, EncounterRegion region, long serverTick, UUID primary) {}
    private final Map<UUID, MergeReceipt> committedMerges = new HashMap<>();
    private final Map<UUID, UUID> mergedInto = new HashMap<>();
    private final Random random;
    private UUID observationEpoch;

    /** Bind this live engine to one server session; previously published snapshots stay unchanged. */
    public void bindObservationEpoch(UUID epoch) {
        Objects.requireNonNull(epoch);
        if (observationEpoch != null) throw new IllegalStateException("observation epoch already bound");
        observationEpoch = epoch;
    }
    private final int movementTicksPerTurn;
    private final int environmentTicks;

    public EncounterAuthority(Random random, int movementTicksPerTurn, int environmentTicks) {
        this.random = Objects.requireNonNull(random);
        if (movementTicksPerTurn < 1 || environmentTicks < 1) throw new IllegalArgumentException("tick budget");
        this.movementTicksPerTurn = movementTicksPerTurn;
        this.environmentTicks = environmentTicks;
    }

    public int movementTicksPerTurn() { return movementTicksPerTurn; }
    public int environmentTicks() { return environmentTicks; }
    public int movementTicksPerTurn(UUID encounterId) { return require(encounterId).movementTicksPerTurn; }
    public int environmentTicks(UUID encounterId) { return require(encounterId).environmentTicks; }
    /** Unified-time targets use the two existing persisted budget fields as equal projections.
     * Legacy targets retain their explicit independent budgets and do not acquire this policy. */
    public RoundTime roundTime(UUID encounterId) {
        Encounter encounter = require(encounterId);
        if (encounter.movementTicksPerTurn != encounter.environmentTicks)
            throw new IllegalStateException("encounter has no unified round time policy");
        return new RoundTime(encounter.environmentTicks);
    }
    public UUID encounterOf(UUID member) { return membership.get(member); }
    public UUID canonicalEncounterId(UUID id) {
        Objects.requireNonNull(id);
        UUID current = id;
        while (mergedInto.containsKey(current)) current = mergedInto.get(current);
        return current;
    }

    public Set<UUID> encounterIds() { return Set.copyOf(encounters.keySet()); }
    public View closedView(UUID id) { return closedEncounters.get(id); }

    public record Revision(Map<UUID, Long> versions, Map<UUID, Long> structures,
                           int closedCount, int aliasCount, int receiptCount) {}

    private long changeToken;
    private Revision cachedRevision;

    public long changeToken() { return changeToken; }

    private void invalidateRevision() {
        changeToken++;
        cachedRevision = null;
    }

    private void setVersion(Encounter encounter, long value) {
        encounter.version = value;
        invalidateRevision();
    }

    private void setStructure(Encounter encounter, long value) {
        encounter.structuralRevision = value;
        invalidateRevision();
    }

    public Revision revision() {
        if (cachedRevision != null) return cachedRevision;
        Map<UUID, Long> versions = new HashMap<>(), structures = new HashMap<>();
        for (Encounter encounter : encounters.values()) {
            versions.put(encounter.id, encounter.version);
            structures.put(encounter.id, encounter.structuralRevision);
        }
        return cachedRevision = new Revision(Map.copyOf(versions), Map.copyOf(structures),
            closedEncounters.size(), mergedInto.size(), committedMerges.size());
    }

    public EncounterStateSnapshot exportSnapshot() {
        return EncounterSnapshots.exportSnapshot(movementTicksPerTurn, environmentTicks, encounters, closedEncounters, committedMerges, mergedInto);
    }

    /** Rebuild indexes from detached values; no platform action or pending effect is replayed. */
    public static EncounterAuthority restoreSnapshot(EncounterStateSnapshot saved, Random random) {
        var restored = EncounterSnapshots.restoreSnapshot(saved);
        var engine = new EncounterAuthority(random, saved.movementTicksPerTurn(), saved.environmentTicks());
        engine.encounters.putAll(restored.encounters()); engine.closedEncounters.putAll(restored.closedEncounters());
        engine.membership.putAll(restored.membership()); engine.committedMerges.putAll(restored.committedMerges());
        engine.mergedInto.putAll(restored.mergedInto());
        return engine;
    }

    public OperationRecord.Result resultFor(UUID encounterId, UUID operationId) {
        Objects.requireNonNull(encounterId);
        Objects.requireNonNull(operationId);
        Encounter active = encounters.get(encounterId);
        if (active != null) return active.operations.finalResults.get(operationId);
        View closed = closedEncounters.get(encounterId);
        if (closed == null) return null;
        List<OperationRecord.Result> results = closed.results();
        for (int i = results.size() - 1; i >= 0; i--) {
            OperationRecord.Result result = results.get(i);
            if (result.snapshot().operationId().equals(operationId)) return result;
        }
        return null;
    }

    /** Read-only status for an executing cross-tick operation; does not authorize a retry. */
    public boolean hasPendingOperations(UUID encounterId) { return !require(encounterId).operations.pending.isEmpty(); }

    public OperationRecord.Snapshot pendingOperation(UUID encounterId, UUID operationId) {
        Objects.requireNonNull(operationId);
        Encounter encounter = require(encounterId);
        return encounter.operations.pending.get(operationId);
    }
    public int nextResultStep(UUID encounterId, UUID operationId) {
        var encounter = require(encounterId);
        if (!encounter.operations.pending.containsKey(operationId)) throw new IllegalStateException("operation not pending");
        return encounter.operations.stepResults.getOrDefault(operationId, Map.of()).size();
    }
    /** Tests only persisted admission evidence. A world observation alone does not accept a cost. */
    public boolean acceptedResourceStep(UUID encounterId, UUID root, UUID child) {
        var encounter = require(encounterId);
        var step = encounter.operations.causes.get(child);
        if (step == null) return false;
        if (!root.equals(step.parentId())) throw new IllegalStateException("resource step parent mismatch");
        if (operationCost(encounter, step).commitPoint() == ActionCost.CommitPoint.LEGAL_ATTACK) return true;
        var first = encounter.operations.stepResults.getOrDefault(child, Map.of()).get(0);
        return first != null && first.failure().code() != ActionFailure.Code.UNCONFIRMED_ADMISSION && commitsAcceptedEffect(first.outcome());
    }

    private static boolean commitsAcceptedEffect(OperationRecord.Outcome outcome) {
        return switch (outcome) {
            case ACCEPTED, COMPLETED, PARTIAL, UNKNOWN -> true;
            default -> false;
        };
    }

    public UUID operationRoot(UUID encounterId, UUID operationId) {
        if (closedEncounters.containsKey(encounterId)) {
            var results = closedEncounters.get(encounterId).results();
            var byId = new java.util.HashMap<UUID, OperationRecord.Snapshot>();
            results.forEach(result -> byId.put(result.snapshot().operationId(), result.snapshot()));
            var current = Objects.requireNonNull(byId.get(operationId), "unknown cause");
            int depth = 0;
            while (current.parentId() != null) {
                if (++depth > 64) throw new IllegalStateException("causal depth");
                current = Objects.requireNonNull(byId.get(current.parentId()), "missing ancestor");
            }
            return current.operationId();
        }
        var encounter = require(encounterId);
        return rootOf(encounter, Objects.requireNonNull(encounter.operations.causes.get(operationId), "unknown cause"));
    }
    public ActionIntent operationIntent(UUID encounterId, UUID operationId) {
        var encounter = require(encounterId);
        var operation = encounter.operations.causes.get(operationId);
        for (int depth = 0; operation != null && depth <= 64; depth++) {
            if (operation.intent() != null) return operation.intent();
            operation = encounter.operations.causes.get(operation.parentId());
        }
        return null;
    }

    /** Old epoch capabilities cannot authorize a newly started server process. */
    public int revokeRestoredPermits(UUID encounterId) {
        Encounter encounter = require(encounterId);
        int count = encounter.permits.size();
        if (count > 0) {
            setVersion(encounter, Math.addExact(encounter.version, 1));
            encounter.permits.clear();
        }
        return count;
    }

    /** Settle work whose world effects cannot be proven after restart, without replaying it. */
    public int failRestoredWork(UUID encounterId, long serverTick, String reason) {
        return failRestoredWork(encounterId, serverTick, reason, Set.of());
    }

    public int failRestoredWork(UUID encounterId, long serverTick, String reason, Set<UUID> resumed) {
        Objects.requireNonNull(reason);
        Encounter encounter = require(encounterId);
        int count = 0;
        for (UUID operationId : pendingChildrenFirst(encounter).stream().map(OperationRecord.Snapshot::operationId).toList()) {
            if (resumed.contains(operationId)) continue;
            int step = encounter.operations.stepResults.getOrDefault(operationId, Map.of()).size();
            var snapshot = encounter.operations.pending.get(operationId);
            boolean admissionUnknown = step == 0 && operationCost(encounter, snapshot).commitPoint() == ActionCost.CommitPoint.ACCEPTED_EFFECT;
            var failure = admissionUnknown
                ? new ActionFailure.Details(ActionFailure.Code.UNCONFIRMED_ADMISSION, ActionFailure.Retry.RECOVERY_REVIEW)
                : ActionFailure.Details.UNKNOWN;
            publish(encounterId, operationId, step, OperationRecord.Outcome.UNKNOWN,
                reason, 0, 0, true, null, null, failure);
            count++;
        }
        if (encounter.authorizedEnvironmentStep != null) {
            failEnvironmentStep(encounterId, encounter.authorizedEnvironmentStep, serverTick, reason);
            count++;
        }
        return count;
    }

    /** Publish unverified recovery evidence. A null target denotes encounter-wide uncertainty,
     * not an attack authorization; a supplied target must still belong to the encounter. */
    public OperationRecord.Result recordRestoredUnknown(UUID encounterId, UUID operationId,
                                                        UUID ownerId, UUID sourceId, UUID targetId,
                                                        long serverTick, String reason) {
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(ownerId);
        Objects.requireNonNull(sourceId);
        Objects.requireNonNull(reason);
        Encounter encounter = require(canonicalEncounterId(encounterId));
        OperationRecord.Result previous = encounter.operations.finalResults.get(operationId);
        if (previous != null) {
            OperationRecord.Snapshot old = previous.snapshot();
            if (previous.outcome() != OperationRecord.Outcome.UNKNOWN
                || !previous.reason().equals(reason) || !old.owner().equals(ownerId)
                || !sourceId.equals(old.source()) || !Objects.equals(targetId, old.target())
                || old.serverTick() != serverTick)
                throw new IllegalStateException("restored effect operation ID payload conflict");
            return previous;
        }
        if (encounter.operations.causes.containsKey(operationId)
            || targetId != null && !encounter.members.containsKey(targetId))
            throw new IllegalStateException("lost effect identity or target conflicts with save");
        long nextVersion = Math.addExact(encounter.version, 1);
        OperationRecord.Snapshot snapshot = new OperationRecord.Snapshot(operationId, null,
            encounterId, ownerId, sourceId, targetId, serverTick, encounter.version,
            null, null, OperationRecord.Kind.ATTACK, observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            OperationRecord.Outcome.UNKNOWN, reason, 0, 0, nextVersion, true);
        encounter.operations.causes.put(operationId, snapshot);
        encounter.operations.finalResults.put(operationId, result);
        encounter.operations.stepResults.put(operationId, Map.of(0, result));
        encounter.operations.history.add(result);
        setVersion(encounter, nextVersion);
        return result;
    }

    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members) {
        Objects.requireNonNull(region);
        return beginCandidate(id, region, members, movementTicksPerTurn, environmentTicks);
    }

    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members,
                               int movementBudget, int environmentBudget) {
        Objects.requireNonNull(region);
        Map<UUID, Integer> budgets = new HashMap<>();
        for (UUID member : members) budgets.put(member, movementBudget);
        return createCandidate(id, region, members, movementBudget, budgets, environmentBudget, Map.of(), Map.of());
    }

    /** Candidate creation with per-member movement budgets; encounter round time stays the session budget. */
    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members,
                               Map<UUID, Integer> movementBudgets, int environmentBudget) {
        Objects.requireNonNull(region);
        Objects.requireNonNull(movementBudgets);
        return createCandidate(id, region, members, environmentBudget, movementBudgets, environmentBudget, Map.of(), Map.of());
    }

    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members, Map<UUID, Integer> movementBudgets,
                               int environmentBudget, Map<UUID, TurnAllowance> allowances) {
        return beginCandidate(id, region, members, movementBudgets, environmentBudget, allowances, Map.of());
    }

    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members, Map<UUID, Integer> movementBudgets,
                               int environmentBudget, Map<UUID, TurnAllowance> allowances, Map<UUID, ModeMovement> modes) {
        if (!members.containsAll(modes.keySet())) throw new IllegalArgumentException("unknown movement owner");
        if (!members.equals(allowances.keySet())) throw new IllegalArgumentException("missing turn allowance");
        return createCandidate(id, region, members, environmentBudget, movementBudgets, environmentBudget, allowances, modes);
    }

    private UUID createCandidate(UUID id, EncounterRegion region, Set<UUID> members,
                                 int movementBudget, Map<UUID, Integer> movementBudgets, int environmentBudget, Map<UUID, TurnAllowance> allowances, Map<UUID, ModeMovement> modes) {
        Objects.requireNonNull(id); Objects.requireNonNull(members);
        if (members.isEmpty() || encounters.containsKey(id) || closedEncounters.containsKey(id))
            throw new IllegalArgumentException("candidate id/members");
        for (UUID member : members) if (member == null || membership.containsKey(member)
            || member.equals(TurnParticipant.environment(id).id())) throw new IllegalStateException("member occupied or reserved");
        Encounter encounter = new Encounter(id, region, movementBudget, environmentBudget);
        members.stream().sorted().forEach(member -> encounter.members.put(member,
            new Member(member, movementBudgets.getOrDefault(member, encounter.movementTicksPerTurn), allowances.getOrDefault(member, TurnAllowance.LEGACY))));
        modes.forEach((actor, value) -> encounter.members.get(actor).economy.bind(value));
        reroll(encounter);
        encounters.put(id, encounter);
        invalidateRevision();
        for (UUID member : members) membership.put(member, id);
        actorTurnObserver.accept(new TurnBoundary(id, encounter.round, currentId(encounter)));
        return id;
    }

    public boolean join(UUID encounterId, UUID member) {
        Encounter encounter = require(encounterId);
        return join(encounterId, member, encounter.movementTicksPerTurn);
    }

    public boolean join(UUID encounterId, UUID member, int movementBudget) {
        return join(encounterId, member, movementBudget, TurnAllowance.LEGACY);
    }
    public boolean join(UUID encounterId, UUID member, int movementBudget, TurnAllowance allowance) {
        return join(encounterId, member, movementBudget, allowance, null);
    }
    public boolean join(UUID encounterId, UUID member, int movementBudget, TurnAllowance allowance, ModeMovement modes) {
        Objects.requireNonNull(member);
        Encounter encounter = require(encounterId);
        if (member.equals(encounter.environment.id())) throw new IllegalArgumentException("environment is not an entity member");
        if (membership.containsKey(member)) return false;
        long eligibleRound = Math.addExact(encounter.round, 1);
        long nextVersion = Math.addExact(encounter.version, 1);
        long nextStructuralRevision = Math.addExact(encounter.structuralRevision, 1);
        Member joined = new Member(member, movementBudget, allowance);
        joined.economy.bind(modes);
        joined.eligibleRound = eligibleRound;
        applyRoll(joined, sampleRoll());
        encounter.members.put(member, joined);
        membership.put(member, encounterId);
        setVersion(encounter, nextVersion);
        setStructure(encounter, nextStructuralRevision);
        return true;
    }

    public ModeMovement movementModes(UUID encounterId, UUID actor) {
        return require(encounterId).members.get(actor).economy.modes();
    }

    public int movementSpeed(UUID encounterId, UUID actor) {
        Member member = require(encounterId).members.get(actor);
        return member.economy.speed(member.movementBudget);
    }

    public boolean selectMovementMode(UUID encounterId, UUID actor, MovementMode mode) {
        var encounter = require(encounterId);
        var economy = encounter.members.get(actor).economy;
        if (economy.modes() == null) return false;
        if (economy.modes().mode() != mode) {
            economy.bind(economy.modes().select(mode));
            setVersion(encounter, Math.addExact(encounter.version, 1));
        }
        return true;
    }

    public boolean leave(UUID encounterId, UUID memberId) {
        Objects.requireNonNull(memberId);
        Encounter encounter = require(encounterId);
        if (!encounter.members.containsKey(memberId)) return false;
        Math.addExact(encounter.version, (long) encounter.operations.pending.size() + 1);
        long nextStructuralRevision = Math.addExact(encounter.structuralRevision, 1);
        for (OperationRecord.Snapshot snapshot : pendingChildrenFirst(encounter)) {
            OperationRecord.Snapshot root = encounter.operations.causes.get(rootOf(encounter, snapshot));
            if (!memberId.equals(snapshot.owner()) && !memberId.equals(snapshot.target())
                && (root == null || !memberId.equals(root.target()))) continue;
            int step = encounter.operations.stepResults.getOrDefault(snapshot.operationId(), Map.of()).size();
            boolean unstartedPlan = snapshot.kind() == OperationRecord.Kind.PLAN
                && encounter.operations.causes.values().stream().noneMatch(child -> snapshot.operationId().equals(child.parentId())
                    && child.kind() != OperationRecord.Kind.MOVE);
            publish(encounterId, snapshot.operationId(), step,
                unstartedPlan ? OperationRecord.Outcome.INTERRUPTED : OperationRecord.Outcome.UNKNOWN,
                unstartedPlan ? "member left before behavior execution" : "member left before world outcome was confirmed", 0, 0, true);
        }
        int index = encounter.order.indexOf(memberId);
        boolean wasCurrent = index == encounter.cursor && encounter.phase != EncounterPhase.ENVIRONMENT;
        encounter.members.remove(memberId);
        membership.remove(memberId);
        setStructure(encounter, nextStructuralRevision);
        encounter.hostile.removeIf(relation -> relation.source().equals(memberId) || relation.target().equals(memberId));
        // A later join with the same UUID is a new membership, not the old target scope.
        encounter.permits.values().removeIf(state -> state.permit.targets().contains(memberId));
        if (index >= 0) {
            encounter.order.remove(index);
            if (index < encounter.cursor) encounter.cursor--;
        }
        if (encounter.members.isEmpty()) {
            end(encounterId);
        } else if (encounter.phase == EncounterPhase.ENVIRONMENT) {
            // Roster changes do not start a new simulation cycle.
            setVersion(encounter, encounter.version + 1);
        } else if (encounter.order.isEmpty() || encounter.cursor >= encounter.order.size() - 1) {
            enterEnvironment(encounter);
            setVersion(encounter, encounter.version + 1);
        } else {
            setVersion(encounter, encounter.version + 1);
            if (wasCurrent) beginMemberTurn(encounter, encounter.members.get(encounter.order.get(encounter.cursor)));
        }
        return true;
    }

    /**
     * Re-anchor the encounter's continuous field, used when the field follows its participants.
     * The caller supplies a freshly sampled region; its version must advance past the current one.
     */
    public void updateRegion(UUID encounterId, EncounterRegion region) {
        Objects.requireNonNull(region);
        Encounter encounter = require(encounterId);
        if (encounter.region == null || !encounter.region.dimension().equals(region.dimension()))
            throw new IllegalArgumentException("region dimension changed");
        if (region.version() <= encounter.region.version())
            throw new IllegalArgumentException("region version must advance");
        long nextVersion = Math.addExact(encounter.version, 1);
        long nextStructuralRevision = Math.addExact(encounter.structuralRevision, 1);
        encounter.region = region;
        setVersion(encounter, nextVersion);
        setStructure(encounter, nextStructuralRevision);
    }

    public void setHostile(UUID encounterId, UUID source, UUID target, boolean hostile) {
        Encounter encounter = require(encounterId);
        if (!encounter.members.containsKey(source) || !encounter.members.containsKey(target) || source.equals(target))
            throw new IllegalArgumentException("relation members");
        Relation relation = new Relation(source, target);
        boolean changed = hostile != encounter.hostile.contains(relation);
        if (changed) {
            long nextVersion = Math.addExact(encounter.version, 1);
            if (hostile) encounter.hostile.add(relation);
            else encounter.hostile.remove(relation);
            setVersion(encounter, nextVersion);
        }
    }

    public boolean isHostile(UUID encounterId, UUID source, UUID target) {
        return require(encounterId).hostile.contains(new Relation(source, target));
    }
    public boolean pendingActionDebt(UUID encounterId, UUID actor) {
        var member = require(encounterId).members.get(actor);
        if (member == null) throw new IllegalArgumentException("not a member");
        return member.preserveSpentActionOnNextTurn;
    }

    /** Captured, current-instance platform facts. Missing entries mean unknown, never dead. */
    public record ExitPosition(boolean alive, double x, double z) {
        public ExitPosition {
            if (!Double.isFinite(x) || !Double.isFinite(z)) throw new IllegalArgumentException("exit position");
        }
    }
    public record ExitAssessment(ActionFailure.Code code, double nearestEnemyDistance, double requiredDistance) {
        public boolean allowed() { return code == ActionFailure.Code.NONE; }
    }

    /** Read-only rule decision; the caller must capture fresh facts again at submission. */
    public ExitAssessment assessExit(UUID encounterId, UUID actor, double distance,
                                     Map<UUID, ExitPosition> positions) {
        if (!Double.isFinite(distance) || distance <= 0) throw new IllegalArgumentException("exit distance");
        Encounter encounter = require(encounterId);
        if (!encounter.members.containsKey(actor) || !actor.equals(currentId(encounter))
            || encounter.phase != EncounterPhase.CANDIDATE && encounter.phase != EncounterPhase.ACTIVE)
            return new ExitAssessment(ActionFailure.Code.EXIT_NOT_TURN, Double.NaN, distance);
        if (!encounter.operations.pending.isEmpty())
            return new ExitAssessment(ActionFailure.Code.EXIT_BUSY, Double.NaN, distance);
        ExitPosition origin = positions.get(actor);
        if (origin == null || !origin.alive())
            return new ExitAssessment(ActionFailure.Code.EXIT_POSITION_UNKNOWN, Double.NaN, distance);
        double nearest = Double.POSITIVE_INFINITY;
        for (UUID member : encounter.members.keySet()) {
            if (member.equals(actor) || !isHostile(encounterId, actor, member) && !isHostile(encounterId, member, actor)) continue;
            ExitPosition position = positions.get(member);
            if (position == null)
                return new ExitAssessment(ActionFailure.Code.EXIT_POSITION_UNKNOWN, Double.NaN, distance);
            if (position.alive()) nearest = Math.min(nearest, Math.hypot(position.x() - origin.x(), position.z() - origin.z()));
        }
        return new ExitAssessment(nearest < distance ? ActionFailure.Code.EXIT_TOO_CLOSE : ActionFailure.Code.NONE,
            nearest, distance);
    }

    public boolean hasAttemptedAttack(UUID encounterId, UUID attacker) {
        Encounter encounter = require(encounterId);
        if (!encounter.members.containsKey(attacker)) throw new IllegalArgumentException("attacker is not a member");
        return encounter.attackersWithRegisteredAttempt.contains(attacker);
    }

    public View view(UUID encounterId) {
        Encounter encounter = require(encounterId);
        Map<UUID, MemberView> members = memberViews(encounter);
        return new View(encounter.id, encounter.phase, encounter.version, null,
            encounter.order, currentId(encounter), members, encounter.operations.history, encounter.region, encounter.round);
    }

    public StateView stateView(UUID encounterId) {
        Encounter encounter = require(encounterId);
        return new StateView(encounter.id, encounter.phase, encounter.version, encounter.order,
            currentId(encounter), memberViews(encounter), encounter.round, encounter.environmentRemaining, encounter.region);
    }

    private static Map<UUID, MemberView> memberViews(Encounter encounter) {
        Map<UUID, MemberView> members = new LinkedHashMap<>();
        encounter.members.forEach((id, member) -> members.put(id, member.view()));
        return members;
    }

    private static UUID currentId(Encounter encounter) {
        return encounter.phase == EncounterPhase.ENDED
            || encounter.order.isEmpty() ? null : encounter.order.get(encounter.cursor);
    }

    /** Page immutable results by sequence index for ordered network or debug consumers. */
    public ResultPage resultPage(UUID encounterId, int fromIndex, int limit) {
        if (fromIndex < 0 || limit < 1) throw new IllegalArgumentException("result page");
        Encounter active = encounters.get(encounterId);
        List<OperationRecord.Result> history = active == null
            ? (closedEncounters.containsKey(encounterId) ? closedEncounters.get(encounterId).results() : null)
            : active.operations.history;
        if (history == null) throw new IllegalArgumentException("unknown encounter " + encounterId);
        if (fromIndex > history.size()) throw new IllegalArgumentException("result cursor beyond history");
        int nextIndex = fromIndex + Math.min(limit, history.size() - fromIndex);
        return new ResultPage(fromIndex, nextIndex, history.size(), history.subList(fromIndex, nextIndex));
    }

    /**
     * Drop closed-encounter archives older than the retention horizon unless a caller-supplied
     * reference still needs them. The clock is injected so aging can be tested without waiting;
     * aliases and merge receipts for removed encounters are dropped with them.
     */
    public Set<UUID> expireClosedHistory(long now, long retentionTicks, Set<UUID> referenced) {
        Objects.requireNonNull(referenced);
        if (now < 0 || retentionTicks < 1) throw new IllegalArgumentException("history retention");
        Set<UUID> removed = new HashSet<>();
        for (var entry : List.copyOf(closedEncounters.entrySet())) {
            UUID id = entry.getKey();
            if (referenced.contains(id)) continue;
            long newest = 0;
            for (OperationRecord.Result result : entry.getValue().results())
                newest = Math.max(newest, result.snapshot().serverTick());
            // No timestamp means the archive cannot be aged safely; keep it.
            if (newest == 0 || now - newest < retentionTicks) continue;
            closedEncounters.remove(id);
            invalidateRevision();
            removed.add(id);
        }
        if (removed.isEmpty()) return Set.of();
        mergedInto.entrySet().removeIf(entry -> removed.contains(entry.getKey())
            || removed.contains(entry.getValue()));
        committedMerges.values().removeIf(receipt -> removed.contains(receipt.primary())
            || receipt.plan().encounters().stream().anyMatch(removed::contains));
        return Set.copyOf(removed);
    }

    public boolean containsPoint(UUID encounterId, double x, double y, double z) {
        EncounterRegion region = require(encounterId).region;
        if (region == null) throw new IllegalStateException("legacy encounter has no continuous region");
        return region.containsPoint(x, y, z);
    }

    /** Chooses the canonical domain for two presently overlapping region snapshots. */
    public UUID primaryDomain(UUID firstId, UUID secondId) {
        Encounter first = require(firstId);
        Encounter second = require(secondId);
        if (first == second) return firstId;
        if (first.region == null || second.region == null || !first.region.overlaps(second.region))
            throw new IllegalArgumentException("encounters do not have overlapping continuous regions");
        return comparePriority(first, second) >= 0 ? firstId : secondId;
    }

    /** Finds the whole connected component before choosing a primary from one snapshot. */
    public MergePlan planMerge(UUID seedId) {
        return planMergeWithProjection(seedId, null);
    }

    public MergePlan requestCausalMerge(UUID sourceId, UUID targetId) {
        Encounter source = require(canonicalEncounterId(sourceId));
        Encounter target = require(canonicalEncounterId(targetId));
        if (source == target || source.region == null || target.region == null
            || !source.region.dimension().equals(target.region.dimension()))
            throw new IllegalArgumentException("causal merge requires two encounters in one dimension");
        if (!source.causalMergeNeighbors.contains(target.id)) {
            long sourceRevision = Math.addExact(source.structuralRevision, 1);
            long targetRevision = Math.addExact(target.structuralRevision, 1);
            source.causalMergeNeighbors.add(target.id);
            target.causalMergeNeighbors.add(source.id);
            setStructure(source, sourceRevision);
            setStructure(target, targetRevision);
        }
        return planMerge(source.id);
    }

    /** Detect additional sessions reached by a newly sampled, still provisional region. */
    public MergePlan planMergeProjected(UUID seedId, EncounterRegion projectedRegion) {
        Objects.requireNonNull(projectedRegion);
        return planMergeWithProjection(seedId, projectedRegion);
    }

    private MergePlan planMergeWithProjection(UUID seedId, EncounterRegion projectedRegion) {
        Encounter seed = require(seedId);
        if (seed.region == null) throw new IllegalArgumentException("legacy encounter has no continuous region");
        if (projectedRegion != null && !seed.region.dimension().equals(projectedRegion.dimension()))
            throw new IllegalArgumentException("projected region dimension differs from seed");
        Set<UUID> component = new HashSet<>();
        component.add(seedId);
        boolean changed;
        do {
            changed = false;
            for (Encounter candidate : encounters.values()) {
                if (candidate.region == null || component.contains(candidate.id)) continue;
                boolean adjacent = false;
                for (UUID memberId : component) {
                    EncounterRegion memberRegion = memberId.equals(seedId) && projectedRegion != null
                        ? projectedRegion : encounters.get(memberId).region;
                    if (memberRegion.overlaps(candidate.region)
                        || encounters.get(memberId).causalMergeNeighbors.contains(candidate.id)) {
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
            Encounter candidate = encounters.get(id);
            versions.put(id, candidate.version);
            structuralRevisions.put(id, candidate.structuralRevision);
            if (primary == null || comparePriority(candidate, encounters.get(primary)) > 0) primary = id;
        }
        Encounter primaryEncounter = encounters.get(primary);
        long targetRound = primaryEncounter.phase == EncounterPhase.ENVIRONMENT
            && primaryEncounter.environmentStepAuthorized
            ? Math.addExact(primaryEncounter.round, 1) : primaryEncounter.round;
        return new MergePlan(component, versions, structuralRevisions, primary, targetRound,
            projectedRegion);
    }

    /** A canceled reservation also closes the captured entry: the world may already have run. */
    public boolean mergeWindowExpired(MergePlan plan) {
        Objects.requireNonNull(plan);
        Encounter primary = require(plan.primary());
        return primary.round > plan.targetEnvironmentRound()
            || primary.round == plan.targetEnvironmentRound() && primary.environmentStepAuthorized;
    }

    /** Retain the originally captured primary when only its environment entry was missed. */
    public MergePlan renewMergePlan(MergePlan plan) {
        if (!mergeWindowExpired(plan)) throw new IllegalStateException("merge window has not expired");
        if (!planMergeWithProjection(plan.primary(), plan.projectedRegion())
            .encounters().equals(plan.encounters()))
            throw new IllegalStateException("merge component changed");
        Map<UUID, Long> versions = new HashMap<>();
        for (UUID id : plan.encounters()) {
            Encounter participant = require(id);
            if (!Objects.equals(plan.structuralRevisions().get(id), participant.structuralRevision))
                throw new IllegalStateException("merge participant changed");
            versions.put(id, participant.version);
        }
        Encounter primary = require(plan.primary());
        long nextEntry = primary.phase == EncounterPhase.ENVIRONMENT && primary.environmentStepAuthorized
            ? Math.addExact(primary.round, 1) : primary.round;
        return new MergePlan(plan.encounters(), versions, plan.structuralRevisions(),
            plan.primary(), nextEntry, plan.projectedRegion());
    }

    /** Commit a captured connected component at its primary environment boundary. */
    public OperationRecord.Result commitMerge(MergePlan plan, EncounterRegion sampledRegion,
                                              UUID operationId, long serverTick) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(sampledRegion);
        Objects.requireNonNull(operationId);
        MergeReceipt previous = committedMerges.get(operationId);
        if (previous != null) {
            if (!previous.plan().equals(plan) || !sameRegion(previous.region(), sampledRegion)
                || previous.serverTick() != serverTick)
                throw new IllegalStateException("merge operation ID payload conflict");
            return resultFor(previous.primary(), operationId);
        }
        Encounter primary = require(plan.primary());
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
            .sorted().map(this::require).toList();
        long greatestRegionVersion = primary.region.version();
        for (UUID id : plan.encounters()) {
            Encounter participant = require(id);
            if (!Objects.equals(plan.structuralRevisions().get(id), participant.structuralRevision)
                || participant.region == null || !participant.region.dimension().equals(primary.region.dimension())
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
            null, null, OperationRecord.Kind.MERGE, observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            OperationRecord.Outcome.COMPLETED, "connected encounters merged", 0, 0, nextVersion, true);
        for (Encounter source : sources) {
            View closed = new View(source.id, EncounterPhase.ENDED,
                sourceVersions.get(source.id), null, source.order, null,
                memberViews(source), source.operations.history, source.region, source.round);
            for (Member member : source.members.values()) member.eligibleRound = migratedEligibleRound;
            closedEncounters.put(source.id, closed);
            encounters.remove(source.id);
            mergedInto.put(source.id, primary.id);
            for (UUID member : source.members.keySet()) membership.put(member, primary.id);
        }
        for (Encounter participant : encounters.values())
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
        primary.operations.causes.put(operationId, snapshot);
        primary.operations.finalResults.put(operationId, result);
        primary.operations.stepResults.put(operationId, Map.of(0, result));
        primary.operations.history.add(result);
        primary.region = sampledRegion;
        setVersion(primary, nextVersion);
        setStructure(primary, nextStructuralRevision);
        committedMerges.put(operationId, new MergeReceipt(plan, sampledRegion, serverTick, primary.id));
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

    private int comparePriority(Encounter first, Encounter second) {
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

    /** Issue a bounded damage capability while its causal operation is executing. */
    public void issueOutcomePermit(OutcomePermit permit) {
        Objects.requireNonNull(permit);
        UUID canonicalId = canonicalEncounterId(permit.encounterId());
        Encounter encounter = require(canonicalId);
        PermitState previous = encounter.permits.get(permit.id());
        if (previous != null) {
            if (!previous.permit.equals(permit)) throw new IllegalStateException("permit payload conflict");
            return;
        }
        if (!canonicalId.equals(permit.encounterId()))
            throw new IllegalStateException("merged source cannot issue a new permit");
        OperationRecord.Snapshot parent = encounter.operations.pending.get(permit.parentId());
        if (parent == null || (parent.kind() != OperationRecord.Kind.ATTACK
            && parent.kind() != OperationRecord.Kind.DAMAGE
            && parent.kind() != OperationRecord.Kind.INTERRUPT && parent.kind() != OperationRecord.Kind.END_TURN
            && parent.kind() != OperationRecord.Kind.TRIGGERED && parent.kind() != OperationRecord.Kind.NATIVE_EFFECT
            && parent.kind() != OperationRecord.Kind.USE_ITEM && parent.kind() != OperationRecord.Kind.ENVIRONMENT))
            throw new IllegalStateException("permit requires an executing cause");
        if (parent.kind() == OperationRecord.Kind.END_TURN
            && (!permit.source().equals(parent.owner()) || !permit.targets().equals(Set.of(parent.owner()))))
            throw new IllegalArgumentException("turn settlement permits only the finishing participant");
        if (permit.capturedWorldTargets() && (parent.kind() != OperationRecord.Kind.USE_ITEM
                || !parent.owner().equals(permit.source()) || permit.targets().size() > 64
                || permit.targets().stream().anyMatch(target -> membership.containsKey(target)
                    && !canonicalId.equals(membership.get(target)))))
            throw new IllegalArgumentException("world effect permit scope");
        if (!permit.capturedWorldTargets() && !encounter.members.keySet().containsAll(permit.targets()))
            throw new IllegalArgumentException("permit target is not a member");
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.permits.put(permit.id(), new PermitState(permit));
        setVersion(encounter, nextVersion);
    }

    public boolean revokeEffectPermit(UUID encounterId, UUID permitId) {
        Encounter encounter = require(canonicalEncounterId(encounterId));
        if (!encounter.permits.containsKey(permitId)) return false;
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.permits.remove(permitId);
        setVersion(encounter, nextVersion);
        return true;
    }

    /** Capture before world execution. Duplicate IDs never authorize a second execution. */
    public boolean beginOperation(OperationRecord.Snapshot snapshot) {
        return beginOperation(snapshot, null);
    }

    /** Finite child admission after server-owned reaction evidence has been resolved. No root-action bypass. */
    public boolean beginTriggeredOperation(OperationRecord.Snapshot snapshot, ExecutionRequest request) {
        Objects.requireNonNull(request);
        if (closedEncounters.containsKey(snapshot.encounterId())) {
            var result = resultFor(snapshot.encounterId(), snapshot.operationId());
            if (result == null || !result.snapshot().equals(snapshot))
                throw new IllegalStateException("closed encounter trigger payload conflict");
            return false;
        }
        var encounter = require(snapshot.encounterId());
        var previous = encounter.operations.causes.get(snapshot.operationId());
        if (previous != null) {
            if (!previous.equals(snapshot)) throw new IllegalArgumentException("trigger operation payload conflict");
            return false;
        }
        var parent = encounter.operations.pending.get(snapshot.parentId());
        var definition = abilities.require(snapshot.intent());
        boolean reaction = definition.cost().requiresReaction() || definition.cost().equals(ActionCost.FREE);
        if (snapshot.kind() != OperationRecord.Kind.TRIGGERED || parent == null
                || definition.activation() != AbilityDefinition.Activation.TRIGGERED
                || !snapshot.operationId().equals(request.operation()) || !snapshot.owner().equals(request.actor())
                || !snapshot.intent().equals(request.intent()) || !definition.cost().equals(request.cost())
                || !definition.executor().equals(request.executor()) || !snapshot.intent().source().equals(request.evidence())
                || !snapshot.encounterId().equals(request.encounter()) || request.encounterVersion() != encounter.version
                || snapshot.encounterVersion() != encounter.version
                || !Objects.equals(snapshot.observationEpoch(), parent.observationEpoch())
                || observationEpoch != null && !observationEpoch.equals(snapshot.observationEpoch())
                || !reaction && (!snapshot.owner().equals(parent.owner()) || !snapshot.owner().equals(currentId(encounter)))
                || reaction && !snapshot.owner().equals(parent.owner()) && !snapshot.owner().equals(parent.target())
                || !snapshot.owner().equals(snapshot.source())
                || childDepth(encounter, parent) >= 8
                || encounter.operations.childrenByRoot.getOrDefault(rootOf(encounter, parent), 0) >= 64) return false;
        var member = encounter.members.get(snapshot.owner());
        if (member == null || definition.cost().requiresAction() && !member.economy.hasAction()
                || definition.cost().requiresBonus() && !member.economy.hasBonus()
                || definition.cost().requiresReaction() && !member.economy.hasReaction()
                || resourcePending(encounter, snapshot.owner(), definition.cost().resource())) return false;
        long nextVersion = Math.addExact(encounter.version, 1);
        if (definition.cost().commitPoint() == ActionCost.CommitPoint.LEGAL_ATTACK
                && !member.economy.spendAbilityCost(definition.cost(), null, snapshot.operationId())) return false;
        encounter.operations.childrenByRoot.merge(rootOf(encounter, parent), 1, Integer::sum);
        encounter.operations.pending.put(snapshot.operationId(), snapshot); encounter.operations.causes.put(snapshot.operationId(), snapshot);
        setVersion(encounter, nextVersion);
        return true;
    }

    /** Pending accepted-effect operations retain their claim without maintaining a second balance. */
    private boolean resourcePending(Encounter encounter, UUID actor, ActionCost.Resource resource) {
        if (resource != ActionCost.Resource.ACTION && resource != ActionCost.Resource.REACTION && resource != ActionCost.Resource.BONUS) return false;
        return encounter.operations.pending.values().stream().anyMatch(operation -> operation.owner().equals(actor)
                && operationCost(encounter, operation).resource() == resource
                && operationCost(encounter, operation).commitPoint() == ActionCost.CommitPoint.ACCEPTED_EFFECT
                && encounter.operations.stepResults.getOrDefault(operation.operationId(), Map.of()).isEmpty());
    }

    /** Apply only within an admitted self-targeted feature, once at its accepted child boundary. */
    public void acceptTurnBenefit(UUID encounterId, UUID childId, boolean grantAction, boolean dodge,
                                  boolean disengage, boolean oncePerTurn) {
        var encounter = require(encounterId);
        var child = encounter.operations.pending.get(childId);
        var plan = child == null ? null : encounter.operations.pending.get(child.parentId());
        if (plan == null || plan.kind() != OperationRecord.Kind.PLAN || !plan.owner().equals(currentId(encounter))
                || plan.intent().target().kind() != cc.sighs.tactiweave.domain.action.ActionIntent.TargetKind.SELF
                || !encounter.operations.stepResults.getOrDefault(childId, Map.of()).isEmpty())
            throw new IllegalStateException("feature is outside its accepted turn");
        var member = encounter.members.get(plan.owner());
        String ability = plan.intent().behaviorId();
        if (oncePerTurn && member.economy.used(ability) || grantAction && member.economy.balance().actions() >= 64)
            throw new IllegalStateException("turn benefit unavailable");
        publish(encounterId, childId, 0, OperationRecord.Outcome.ACCEPTED, ability, 0, 0, false);
        if (oncePerTurn) member.economy.markUsed(ability);
        if (grantAction) member.economy.addAction();
        if (dodge) member.dodging = true;
        if (disengage) member.disengaged = true;
    }

    /** Refund the action of a sustained use interrupted before it produced an effect. */
    public void interruptRangedStep(UUID encounterId, UUID child, int step, String reason,
                                    boolean stillCharging, boolean releasedCleanly, boolean observedUnchanged) {
        var encounter = require(encounterId);
        var snapshot = encounter.operations.causes.get(child);
        if (snapshot == null || snapshot.kind() != OperationRecord.Kind.ATTACK || snapshot.parentId() == null)
            throw new IllegalStateException("ranged attack step required");
        String detail = stillCharging && releasedCleanly && observedUnchanged
            ? "Cancelled before projectile release: " + reason : reason;
        publish(encounterId, child, step, OperationRecord.Outcome.INTERRUPTED, detail, 0, 0, true);
        var member = encounter.members.get(snapshot.owner());
        if (stillCharging && releasedCleanly && observedUnchanged && member != null && member.economy.refund(child)
                && member.economy.clearOpeningCost(child))
            member.preserveSpentActionOnNextTurn = false;
    }

    /** A launched attack remains pending until its own projectile reaches a terminal outcome. */
    public boolean beginTurnProjectileAttack(ProjectileOrigin origin, OperationRecord.Snapshot snapshot) {
        Encounter encounter = require(snapshot.encounterId());
        var launch = encounter.operations.pending.get(origin.rootOperationId());
        if (launch == null || (launch.kind() != OperationRecord.Kind.ATTACK && launch.kind() != OperationRecord.Kind.USE_ITEM)
                || launch.parentId() == null || !encounter.operations.pending.containsKey(launch.parentId())
                || !origin.launchVerified()
                || !snapshot.encounterId().equals(origin.sourceEncounterId())
                || !launch.owner().equals(origin.ownerId()) || !launch.owner().equals(snapshot.owner())
                || origin.launchTrace() == null || !origin.launchTrace().targetId().equals(snapshot.target())
                || !Objects.equals(launch.target(), snapshot.target()) || !encounter.members.containsKey(snapshot.target())
                || !origin.projectileId().equals(snapshot.source()) || snapshot.parentId() != null
                || snapshot.kind() != OperationRecord.Kind.ATTACK || snapshot.encounterVersion() != encounter.version
                || (encounter.phase != EncounterPhase.ACTIVE && encounter.phase != EncounterPhase.CANDIDATE)
                || encounter.operations.causes.containsKey(snapshot.operationId())) return false;
        encounter.operations.pending.put(snapshot.operationId(), snapshot);
        encounter.operations.causes.put(snapshot.operationId(), snapshot);
        setVersion(encounter, Math.addExact(encounter.version, 1));
        return true;
    }

    /** Register a projectile's first causal attack during an authorized environment step. */
    public boolean beginCausalProjectileAttack(ProjectileOrigin origin, OperationRecord.Snapshot snapshot) {
        Objects.requireNonNull(origin);
        Objects.requireNonNull(snapshot);
        Encounter encounter = require(snapshot.encounterId());
        OperationRecord.Snapshot previous = encounter.operations.causes.get(snapshot.operationId());
        if (previous != null) {
            if (!previous.equals(snapshot)) throw new IllegalStateException("projectile operation payload conflict");
            return false;
        }
        UUID principal = origin.ownerId() == null ? origin.projectileId() : origin.ownerId();
        if (encounter.phase != EncounterPhase.ENVIRONMENT || encounter.authorizedEnvironmentStep == null
            || snapshot.encounterVersion() != encounter.version || snapshot.parentId() != null
            || snapshot.kind() != OperationRecord.Kind.ATTACK
            || !principal.equals(snapshot.owner()) || !origin.projectileId().equals(snapshot.source())
            || snapshot.target() == null || !encounter.members.containsKey(snapshot.target())
            || snapshot.target().equals(principal) || !encounter.operations.pending.isEmpty()) return false;
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.operations.pending.put(snapshot.operationId(), snapshot);
        encounter.operations.causes.put(snapshot.operationId(), snapshot);
        if (encounter.members.containsKey(principal))
            encounter.attackersWithRegisteredAttempt.add(principal);
        setVersion(encounter, nextVersion);
        return true;
    }

    /**
     * A just-admitted out-of-encounter attacker resolves one immediate root ATTACK outside its own
     * turn. The owner need not be the current actor; instead of spending now, its next own turn is
     * charged one action, so the intrusion is never free and never queue-jumps the initiative order.
     */
    public boolean beginIntrusionAttack(OperationRecord.Snapshot snapshot) {
        Objects.requireNonNull(snapshot);
        if (closedEncounters.containsKey(snapshot.encounterId())) return false;
        Encounter encounter = require(snapshot.encounterId());
        OperationRecord.Snapshot previous = encounter.operations.causes.get(snapshot.operationId());
        if (previous != null) {
            if (!previous.equals(snapshot)) throw new IllegalStateException("intrusion operation payload conflict");
            return false;
        }
        if (snapshot.encounterVersion() != encounter.version
            || snapshot.parentId() != null
            || snapshot.kind() != OperationRecord.Kind.ATTACK
            || snapshot.source() == null || !snapshot.source().equals(snapshot.owner())
            || snapshot.target() == null || snapshot.target().equals(snapshot.owner())
            || !encounter.members.containsKey(snapshot.owner())
            || !encounter.members.containsKey(snapshot.target())
            || !encounter.operations.pending.isEmpty()
            || (encounter.phase != EncounterPhase.ACTIVE && encounter.phase != EncounterPhase.CANDIDATE)) return false;
        Member member = encounter.members.get(snapshot.owner());
        long nextVersion = Math.addExact(encounter.version, 1);
        Map<UUID, InitiativeRoll> rolls = encounter.phase == EncounterPhase.CANDIDATE
            ? sampleInitiatives(encounter) : Map.of();
        member.economy.openingCost(ActionCost.Resource.ACTION, snapshot.operationId());
        member.preserveSpentActionOnNextTurn = true;
        boolean activated = encounter.phase == EncounterPhase.CANDIDATE;
        if (encounter.phase == EncounterPhase.CANDIDATE) {
            encounter.hostile.add(new Relation(snapshot.owner(), snapshot.target()));
            activate(encounter, rolls);
        }
        encounter.operations.pending.put(snapshot.operationId(), snapshot);
        encounter.operations.causes.put(snapshot.operationId(), snapshot);
        encounter.attackersWithRegisteredAttempt.add(snapshot.owner());
        setVersion(encounter, nextVersion);
        if (activated) notifyActorTurn(encounter);
        return true;
    }

    /** Charge one action to a member's next own turn; used by immediate out-of-turn settlements. */
    public void preserveActionOnNextTurn(UUID encounterId, UUID member) {
        Member target = require(encounterId).members.get(member);
        if (target != null) {
            target.economy.openingCost(ActionCost.Resource.ACTION, null);
            target.preserveSpentActionOnNextTurn = true;
        }
    }

    /** A verified item launch may produce one bounded causal effect in an authorized environment step.
     * This grants no new action and does not debit the shooter's next turn. */
    public boolean beginCausalItemImpact(ProjectileOrigin origin, OperationRecord.Snapshot snapshot) {
        Objects.requireNonNull(origin); Objects.requireNonNull(snapshot);
        Encounter encounter = require(snapshot.encounterId());
        var previous = encounter.operations.causes.get(snapshot.operationId());
        if (previous != null) {
            if (!previous.equals(snapshot)) throw new IllegalStateException("item impact payload conflict");
            return false;
        }
        var launch = encounter.operations.finalResults.get(origin.rootOperationId());
        if (!origin.launchVerified() || launch == null || launch.outcome() != OperationRecord.Outcome.COMPLETED
            || launch.snapshot().kind() != OperationRecord.Kind.USE_ITEM
            || !Objects.equals(origin.ownerId(),launch.snapshot().owner())
            || !Objects.equals(snapshot.owner(),origin.ownerId())
            || !Objects.equals(snapshot.source(),origin.projectileId())
            || !Objects.equals(snapshot.parentId(),origin.rootOperationId())
            || snapshot.kind() != OperationRecord.Kind.ENVIRONMENT
            || snapshot.encounterVersion() != encounter.version
            || encounter.phase != EncounterPhase.ENVIRONMENT || encounter.authorizedEnvironmentStep == null
            || !encounter.operations.pending.isEmpty()) return false;
        UUID root = rootOf(encounter,launch.snapshot());
        if (root == null || encounter.operations.childrenByRoot.getOrDefault(root,0)>=64) return false;
        long nextVersion = Math.addExact(encounter.version,1);
        encounter.operations.pending.put(snapshot.operationId(),snapshot);
        encounter.operations.causes.put(snapshot.operationId(),snapshot);
        encounter.operations.childrenByRoot.merge(root,1,Integer::sum);
        encounter.version=nextVersion;
        return true;
    }

    /** Record an arrow collision that cannot be authorized, before vanilla applies its impact. */
    public OperationRecord.Result rejectCausalProjectileEffect(UUID encounterId, UUID operationId,
                                                                UUID ownerId, UUID projectileId,
                                                                UUID targetId, long serverTick,
                                                                String reason) {
        return recordCausalProjectileContact(encounterId, operationId, ownerId, projectileId, targetId, serverTick,
            OperationRecord.Outcome.REJECTED, reason);
    }

    /** A contact with no permitted world mutation still has an explicit observed outcome. */
    public OperationRecord.Result recordCausalProjectileContact(UUID encounterId, UUID operationId,
            UUID ownerId, UUID projectileId, UUID targetId, long serverTick, OperationRecord.Outcome outcome, String reason) {
        if (outcome != OperationRecord.Outcome.COMPLETED && outcome != OperationRecord.Outcome.REJECTED)
            throw new IllegalArgumentException("contact outcome");
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(ownerId);
        Objects.requireNonNull(projectileId);
        Objects.requireNonNull(reason);
        if (reason.isBlank()) throw new IllegalArgumentException("empty rejection reason");
        Encounter encounter = require(encounterId);
        OperationRecord.Result previous = encounter.operations.finalResults.get(operationId);
        if (previous != null) {
            OperationRecord.Snapshot prior = previous.snapshot();
            if (prior.kind() != OperationRecord.Kind.ENVIRONMENT
                || !prior.owner().equals(ownerId) || !projectileId.equals(prior.source())
                || !Objects.equals(targetId, prior.target())
                || previous.outcome() != outcome
                || !previous.reason().equals(reason))
                throw new IllegalStateException("projectile effect ID payload conflict");
            return previous;
        }
        if (encounter.phase != EncounterPhase.ENVIRONMENT || encounter.authorizedEnvironmentStep == null
            || !encounter.operations.pending.isEmpty() || encounter.operations.causes.containsKey(operationId))
            throw new IllegalStateException("projectile rejection requires an environment step");
        long nextVersion = Math.addExact(encounter.version, 1);
        OperationRecord.Snapshot snapshot = new OperationRecord.Snapshot(operationId, null,
            encounterId, ownerId, projectileId, targetId, serverTick, encounter.version,
            null, null, OperationRecord.Kind.ENVIRONMENT, observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            outcome, reason, 0, 0, nextVersion, true);
        encounter.operations.causes.put(operationId, snapshot);
        encounter.operations.finalResults.put(operationId, result);
        encounter.operations.stepResults.put(operationId, Map.of(0, result));
        encounter.operations.history.add(result);
        setVersion(encounter, nextVersion);
        return result;
    }

    /** Effect operations must present a server-issued capability. */
    public boolean beginOperation(OperationRecord.Snapshot snapshot, UUID permitId) {
        return beginOperation(snapshot, permitId, false);
    }

    /** A plan may run one movement step, then its exact selected capability, sequentially. */
    public boolean beginPlanStep(OperationRecord.Snapshot snapshot) {
        return beginOperation(snapshot, null, true);
    }

    private boolean beginOperation(OperationRecord.Snapshot snapshot, UUID permitId, boolean planStep) {
        Objects.requireNonNull(snapshot);
        if (closedEncounters.containsKey(snapshot.encounterId())) {
            OperationRecord.Result previousResult = resultFor(snapshot.encounterId(), snapshot.operationId());
            if (previousResult == null) throw new IllegalStateException("closed encounter has no such operation");
            if (!previousResult.snapshot().equals(snapshot)) throw new IllegalStateException("operation payload conflict");
            return false;
        }
        Encounter encounter = require(snapshot.encounterId());
        OperationRecord.Snapshot previous = encounter.operations.causes.get(snapshot.operationId());
        if (previous != null) {
            if (!previous.equals(snapshot)) throw new IllegalStateException("operation payload conflict");
            return false;
        }
        if (snapshot.encounterVersion() != encounter.version) return false;
        OperationRecord.Snapshot plan = planStep ? encounter.operations.pending.get(snapshot.parentId()) : null;
        if (planStep) {
            if (plan == null || plan.kind() != OperationRecord.Kind.PLAN || permitId != null
                || !plan.owner().equals(snapshot.owner()) || !plan.source().equals(snapshot.source())
                || encounter.operations.pending.size() != 1
                || snapshot.kind() != OperationRecord.Kind.MOVE && snapshot.kind() != abilities.require(plan.intent()).executionKind()
                || !Objects.equals(snapshot.target(), snapshot.kind() == OperationRecord.Kind.MOVE ? null : plan.target())
                || snapshot.kind() != OperationRecord.Kind.MOVE && !Objects.equals(snapshot.targetCell(), plan.targetCell()))
                return false;
            for (OperationRecord.Snapshot cause : encounter.operations.causes.values()) {
                if (!plan.operationId().equals(cause.parentId())) continue;
                if (cause.kind() != OperationRecord.Kind.MOVE || snapshot.kind() == OperationRecord.Kind.MOVE)
                    return false;
            }
        }
        if (snapshot.parentId() != null && !planStep) {
            OperationRecord.Snapshot parent = encounter.operations.causes.get(snapshot.parentId());
            UUID rootId = parent == null ? null : rootOf(encounter, parent);
            PermitState permit = encounter.permits.get(permitId);
            boolean damage = parent != null && permit != null
                && (snapshot.kind() == OperationRecord.Kind.DAMAGE || snapshot.kind() == OperationRecord.Kind.NATIVE_EFFECT)
                && (parent.kind() == OperationRecord.Kind.ATTACK || parent.kind() == OperationRecord.Kind.DAMAGE
                    || parent.kind() == OperationRecord.Kind.INTERRUPT || parent.kind() == OperationRecord.Kind.TRIGGERED
                    || (parent.kind() == OperationRecord.Kind.NATIVE_EFFECT || parent.kind() == OperationRecord.Kind.USE_ITEM
                        || parent.kind() == OperationRecord.Kind.ENVIRONMENT) && encounter.operations.pending.containsKey(parent.operationId())
                    || parent.kind() == OperationRecord.Kind.END_TURN && encounter.operations.pending.containsKey(parent.operationId())
                        && snapshot.owner().equals(snapshot.source()) && snapshot.owner().equals(snapshot.target()))
                && (snapshot.kind() != OperationRecord.Kind.NATIVE_EFFECT || encounter.operations.pending.containsKey(parent.operationId()))
                && snapshot.owner().equals(parent.owner())
                && permit.permit.parentId().equals(snapshot.parentId())
                && permit.permit.source().equals(snapshot.source())
                && permit.permit.targets().contains(snapshot.target())
                && permit.permit.phases().contains(encounter.phase)
                && encounter.round <= permit.effectiveValidThroughRound
                && permit.used < permit.permit.maxUses()
                && (encounter.members.containsKey(snapshot.target()) || permit.permit.capturedWorldTargets()
                    && !membership.containsKey(snapshot.target()));
            boolean reaction = parent != null && snapshot.kind() == OperationRecord.Kind.INTERRUPT
                && encounter.phase == EncounterPhase.ACTIVE && encounter.operations.pending.containsKey(parent.operationId())
                && (parent.kind() == OperationRecord.Kind.ATTACK || parent.kind() == OperationRecord.Kind.DAMAGE)
                && snapshot.owner().equals(parent.target()) && Objects.equals(snapshot.target(), parent.owner())
                && encounter.members.containsKey(snapshot.owner())
                && snapshot.owner().equals(snapshot.source())
                && encounter.members.get(snapshot.owner()).economy.hasReaction()
                && !resourcePending(encounter, snapshot.owner(), ActionCost.Resource.REACTION);
            if ((!damage && !reaction) || (reaction && permitId != null)
                || childDepth(encounter, parent) >= 8 || rootId == null
                || encounter.operations.childrenByRoot.getOrDefault(rootId, 0) >= 64) return false;
            long nextVersion = Math.addExact(encounter.version, 1);
            if (reaction) encounter.members.get(snapshot.owner()).economy.spendReaction();
            if (damage) permit.used++;
            encounter.operations.childrenByRoot.merge(rootId, 1, Integer::sum);
            encounter.operations.pending.put(snapshot.operationId(), snapshot);
            encounter.operations.causes.put(snapshot.operationId(), snapshot);
            setVersion(encounter, nextVersion);
            return true;
        }
        if (permitId != null || !encounter.members.containsKey(snapshot.owner())) return false;
        if (encounter.phase != EncounterPhase.ACTIVE && encounter.phase != EncounterPhase.CANDIDATE) return false;
        if (encounter.phase == EncounterPhase.CANDIDATE && snapshot.kind() != OperationRecord.Kind.ATTACK
            && snapshot.kind() != OperationRecord.Kind.END_TURN && snapshot.kind() != OperationRecord.Kind.MOVE
            && snapshot.kind() != OperationRecord.Kind.DASH
            && snapshot.kind() != OperationRecord.Kind.PLAN && !planStep) return false;
        if ((!planStep && !encounter.operations.pending.isEmpty()) || snapshot.source() == null || !snapshot.source().equals(snapshot.owner())
            || snapshot.kind() == OperationRecord.Kind.DAMAGE || snapshot.kind() == OperationRecord.Kind.NATIVE_EFFECT || snapshot.kind() == OperationRecord.Kind.INTERRUPT
            || snapshot.kind() == OperationRecord.Kind.ENVIRONMENT || snapshot.kind() == OperationRecord.Kind.MERGE
            || snapshot.kind() == OperationRecord.Kind.START || snapshot.kind() == OperationRecord.Kind.JOIN) return false;
        if (!planStep && (snapshot.kind() == OperationRecord.Kind.PLACE || snapshot.kind() == OperationRecord.Kind.BREAK
            || snapshot.kind() == OperationRecord.Kind.USE_ITEM || snapshot.kind() == OperationRecord.Kind.USE_BLOCK)) return false;
        UUID current = encounter.order.get(encounter.cursor);
        if (!snapshot.owner().equals(current)) return false;
        Member member = encounter.members.get(current);
        if (snapshot.kind() == OperationRecord.Kind.ATTACK
            && (snapshot.target() == null || !encounter.members.containsKey(snapshot.target())
                || snapshot.target().equals(snapshot.owner()))) return false;
        var requestedCost = snapshot.kind() == OperationRecord.Kind.PLAN ? abilities.require(snapshot.intent()).cost() : operationCost(encounter, snapshot);
        if (requestedCost.requiresBonus() && !member.economy.hasBonus()) return false;
        String stepAbility = null;
        if (plan != null && snapshot.kind() == OperationRecord.Kind.ATTACK) stepAbility = plan.intent().behaviorId();
        else if (snapshot.kind() == OperationRecord.Kind.ATTACK) stepAbility = "minecraft:attack";
        if (operationCost(encounter, snapshot).requiresAction() && !member.economy.canStart(stepAbility)) return false;
        if (snapshot.kind() == OperationRecord.Kind.PLAN && abilities.require(snapshot.intent()).cost().requiresAction()
            && !member.economy.canStart(snapshot.intent().behaviorId())) return false;
        if (snapshot.kind() == OperationRecord.Kind.DASH)
            Math.addExact(member.economy.movementTicks(), member.movementBudget);
        long nextVersion = Math.addExact(encounter.version, 1);
        Map<UUID, InitiativeRoll> initiativeRolls = encounter.phase == EncounterPhase.CANDIDATE
            && snapshot.kind() == OperationRecord.Kind.ATTACK ? sampleInitiatives(encounter) : Map.of();
        var stepCost = operationCost(encounter, snapshot);
        if (stepCost.commitPoint() == ActionCost.CommitPoint.LEGAL_ATTACK
            && !member.economy.spendManualCost(stepCost, stepAbility, snapshot.operationId())) return false;
        if (snapshot.kind() == OperationRecord.Kind.DODGE) member.dodging = true;
        if (snapshot.kind() == OperationRecord.Kind.DISENGAGE) member.disengaged = true;
        if (snapshot.kind() == OperationRecord.Kind.DASH) member.economy.addMovement(member.movementBudget);
        boolean activated = encounter.phase == EncounterPhase.CANDIDATE && snapshot.kind() == OperationRecord.Kind.ATTACK;
        if (activated) {
            encounter.hostile.add(new Relation(snapshot.owner(), snapshot.target()));
            activate(encounter, initiativeRolls);
            if (!snapshot.owner().equals(currentId(encounter)) && stepCost.commitPoint() == ActionCost.CommitPoint.LEGAL_ATTACK) {
                member.economy.openingCost(stepCost.resource(), snapshot.operationId());
                member.preserveSpentActionOnNextTurn = true;
            }
        }
        encounter.operations.pending.put(snapshot.operationId(), snapshot);
        encounter.operations.causes.put(snapshot.operationId(), snapshot);
        if (snapshot.kind() == OperationRecord.Kind.ATTACK)
            encounter.attackersWithRegisteredAttempt.add(snapshot.owner());
        setVersion(encounter, nextVersion);
        if (activated) notifyActorTurn(encounter);
        return true;
    }

    /** Durable pre-start rejection. It grants no operation permission and consumes no resource. */
    public OperationRecord.Result rejectPlan(OperationRecord.Snapshot snapshot, String reason) {
        return rejectPlan(snapshot, reason, ActionFailure.Details.REJECTED);
    }
    public OperationRecord.Result rejectPlan(OperationRecord.Snapshot snapshot, String reason, ActionFailure.Details failure) {
        Objects.requireNonNull(snapshot);
        if (snapshot.kind() != OperationRecord.Kind.PLAN || snapshot.parentId() != null)
            throw new IllegalArgumentException("root plan required");
        Encounter encounter = require(snapshot.encounterId());
        if (!encounter.members.containsKey(snapshot.owner()) || !snapshot.owner().equals(snapshot.source()))
            throw new IllegalArgumentException("member identity required");
        var existing = encounter.operations.finalResults.get(snapshot.operationId());
        if (existing != null) {
            if (!existing.snapshot().equals(snapshot)) throw new IllegalStateException("operation payload conflict");
            return existing;
        }
        if (encounter.operations.causes.containsKey(snapshot.operationId())) throw new IllegalStateException("operation already registered");
        long version = Math.addExact(encounter.version, 1);
        var result = new OperationRecord.Result(snapshot, 0, OperationRecord.Outcome.REJECTED, reason, 0, 0, version, true, null, null, failure);
        encounter.operations.causes.put(snapshot.operationId(), snapshot);
        encounter.operations.history.add(result);
        encounter.operations.stepResults.put(snapshot.operationId(), new HashMap<>(Map.of(0, result)));
        encounter.operations.finalResults.put(snapshot.operationId(), result);
        setVersion(encounter, version);
        return result;
    }

    public OperationRecord.Result publish(UUID encounterId, UUID operationId, int step,
                                          OperationRecord.Outcome outcome, String reason, int movementTicks, float damage,
                                          boolean terminal) {
        return publish(encounterId, operationId, step, outcome, reason, movementTicks, damage, terminal, null);
    }

    public OperationRecord.Result publish(UUID encounterId, UUID operationId, int step,
                                          OperationRecord.Outcome outcome, String reason, int movementTicks, float damage,
                                          boolean terminal, DamageTrace trace) {
        return publish(encounterId, operationId, step, outcome, reason, movementTicks, damage, terminal, trace, null);
    }

    public OperationRecord.Result publish(UUID encounterId, UUID operationId, int step,
                                          OperationRecord.Outcome outcome, String reason, int movementTicks, float damage,
                                          boolean terminal, DamageTrace trace, ExecutionConclusion conclusion) {
        return publish(encounterId, operationId, step, outcome, reason, movementTicks, damage, terminal, trace, conclusion,
            outcome == OperationRecord.Outcome.UNKNOWN ? ActionFailure.Details.UNKNOWN
                : outcome == OperationRecord.Outcome.REJECTED ? ActionFailure.Details.REJECTED : ActionFailure.Details.NONE);
    }

    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members, RoundTime time) {
        Objects.requireNonNull(time);
        return beginCandidate(id, region, members, time.ticks(), time.ticks());
    }

    public OperationRecord.Result publish(UUID encounterId, UUID operationId, int step,
                                          OperationRecord.Outcome outcome, String reason, int movementTicks, float damage,
                                          boolean terminal, DamageTrace trace, ExecutionConclusion conclusion,
                                          ActionFailure.Details failure) {
        Objects.requireNonNull(failure);
        if (closedEncounters.containsKey(encounterId)) {
            for (OperationRecord.Result previous : closedEncounters.get(encounterId).results()) {
                if (previous.snapshot().operationId().equals(operationId) && previous.step() == step)
                    return matchingResult(previous, outcome, reason, movementTicks, damage, terminal, trace, conclusion, failure);
            }
            throw new IllegalStateException("closed encounter has no such step");
        }
        Encounter encounter = require(encounterId);
        OperationRecord.Result existingStep = encounter.operations.stepResults.getOrDefault(operationId, Map.of()).get(step);
        if (existingStep != null) return matchingResult(existingStep, outcome, reason, movementTicks, damage, terminal, trace, conclusion, failure);
        if (encounter.operations.finalResults.containsKey(operationId)) throw new IllegalStateException("operation already terminal");
        if (step != encounter.operations.stepResults.getOrDefault(operationId, Map.of()).size())
            throw new IllegalStateException("out-of-order operation step");
        OperationRecord.Snapshot snapshot = encounter.operations.pending.get(operationId);
        if (snapshot == null) throw new IllegalStateException("unregistered operation");
        Member member = encounter.members.get(snapshot.owner());
        if (movementTicks < 0 || movementTicks > (member == null ? 0 : member.economy.movementTicks()))
            throw new IllegalStateException("movement budget exceeded");
        boolean finishTurn = terminal && outcome == OperationRecord.Outcome.COMPLETED
            && snapshot.kind() == OperationRecord.Kind.END_TURN;
        if (finishTurn && (!snapshot.owner().equals(encounter.order.get(encounter.cursor))
            || encounter.operations.pending.size() != 1)) throw new IllegalStateException("turn changed during operation");
        long nextVersion = Math.addExact(encounter.version, 1);
        Map<UUID, InitiativeRoll> rolls = finishTurn && encounter.phase == EncounterPhase.CANDIDATE
            && !encounter.hostile.isEmpty() ? sampleInitiatives(encounter) : Map.of();
        OperationRecord.Result result = new OperationRecord.Result(snapshot, step, outcome, reason,
            movementTicks, damage, nextVersion, terminal, trace, conclusion, failure);
        boolean commitAction = failure.code() != ActionFailure.Code.UNCONFIRMED_ADMISSION && snapshot.kind() != OperationRecord.Kind.PLAN
            && operationCost(encounter, snapshot).commitPoint() == ActionCost.CommitPoint.ACCEPTED_EFFECT && step == 0
            && commitsAcceptedEffect(outcome);
        boolean reactionCost = operationCost(encounter, snapshot).requiresReaction();
        boolean bonusCost = operationCost(encounter, snapshot).requiresBonus();
        if (commitAction && (member == null || (bonusCost ? !member.economy.hasBonus() : reactionCost ? !member.economy.hasReaction() : !member.economy.hasAction())))
            throw new IllegalStateException("reserved action unavailable");
        if (terminal
            && encounter.operations.pending.values().stream().anyMatch(child -> operationId.equals(child.parentId())
                && (snapshot.kind() == OperationRecord.Kind.PLAN || child.kind() == OperationRecord.Kind.TRIGGERED)))
            throw new IllegalStateException("child operation still executing");
        if (commitAction && !member.economy.spendAbilityCost(operationCost(encounter, snapshot), null, operationId))
            throw new IllegalStateException("reserved action unavailable");
        if (commitAction && snapshot.kind() == OperationRecord.Kind.ATTACK && !snapshot.owner().equals(currentId(encounter))) {
            member.economy.openingCost(operationCost(encounter, snapshot).resource(), operationId);
            member.preserveSpentActionOnNextTurn = true;
        }
        if (member != null) member.economy.spendMovement(movementTicks);
        setVersion(encounter, nextVersion);
        encounter.operations.history.add(result);
        encounter.operations.stepResults.computeIfAbsent(operationId, ignored -> new HashMap<>()).put(step, result);
        if (terminal) {
            encounter.operations.pending.remove(operationId);
            encounter.operations.finalResults.put(operationId, result);
            if (finishTurn) finishMemberTurnState(encounter, rolls);
        }
        return result;
    }

    private static OperationRecord.Result matchingResult(OperationRecord.Result previous,
                                                          OperationRecord.Outcome outcome, String reason,
                                                          int movementTicks, float damage, boolean terminal,
                                                          DamageTrace trace, ExecutionConclusion conclusion, ActionFailure.Details failure) {
        if (previous.outcome() != outcome || !previous.reason().equals(reason)
            || previous.actualMovementTicks() != movementTicks
            || Float.compare(previous.actualDamage(), damage) != 0 || previous.terminal() != terminal
            || !Objects.equals(previous.damageTrace(), trace) || !Objects.equals(previous.conclusion(), conclusion)
            || !previous.failure().equals(failure))
            throw new IllegalStateException("operation step payload conflict");
        return previous;
    }

    /** Completes one member turn, including candidate hostility review; returns true on activation. */
    boolean endTurn(UUID encounterId, UUID owner) {
        Encounter encounter = require(encounterId);
        if (encounter.phase != EncounterPhase.CANDIDATE && encounter.phase != EncounterPhase.ACTIVE)
            throw new IllegalStateException("not a member turn");
        if (!owner.equals(encounter.order.get(encounter.cursor))) throw new IllegalStateException("not owner");
        if (!encounter.operations.pending.isEmpty()) throw new IllegalStateException("action still executing");
        long nextVersion = Math.addExact(encounter.version, 1);
        Map<UUID, InitiativeRoll> rolls = encounter.phase == EncounterPhase.CANDIDATE
            && !encounter.hostile.isEmpty() ? sampleInitiatives(encounter) : Map.of();
        setVersion(encounter, nextVersion);
        boolean activated = finishMemberTurnState(encounter, rolls);
        return activated;
    }

    /** Number of committed environment steps, independent of wall time and completed-ID archives. */
    public long environmentTime(UUID encounterId) { return require(encounterId).environmentTime; }

    /** The currently reserved environment step, if any; used by the execution-deadline backstop. */
    public UUID authorizedEnvironmentStep(UUID encounterId) { return require(encounterId).authorizedEnvironmentStep; }

    /** One observed environmental callback. The scheduler step, not its original actor, is the authority. */
    public boolean beginEnvironmentEffect(OperationRecord.Snapshot snapshot, UUID step) {
        Objects.requireNonNull(snapshot); Objects.requireNonNull(step);
        var encounter = require(snapshot.encounterId());
        var prior = encounter.operations.causes.get(snapshot.operationId());
        if (prior != null) {
            if (!prior.equals(snapshot)) throw new IllegalStateException("environment effect payload conflict");
            return false;
        }
        if (snapshot.kind() != OperationRecord.Kind.ENVIRONMENT || snapshot.parentId() != null
            || snapshot.source() == null || snapshot.sourceCell() == null
            || encounter.phase != EncounterPhase.ENVIRONMENT || !step.equals(encounter.authorizedEnvironmentStep)
            || !snapshot.owner().equals(currentId(encounter)) || encounter.members.containsKey(snapshot.owner())
            || snapshot.encounterVersion() != encounter.version || !encounter.operations.pending.isEmpty()) return false;
        long version = Math.addExact(encounter.version, 1);
        encounter.operations.pending.put(snapshot.operationId(), snapshot);
        encounter.operations.causes.put(snapshot.operationId(), snapshot);
        setVersion(encounter, version);
        return true;
    }

    /** Reserve one named simulation step; only one may execute at a time. */
    public boolean authorizeEnvironmentStep(UUID encounterId, UUID stepId) {
        Objects.requireNonNull(stepId);
        Encounter encounter = require(encounterId);
        if (encounter.completedEnvironmentSteps.contains(stepId)) return false;
        if (encounter.phase != EncounterPhase.ENVIRONMENT || encounter.environmentRemaining < 1
            || !encounter.operations.pending.isEmpty()) throw new IllegalStateException("not ready for environment simulation");
        if (encounter.authorizedEnvironmentStep != null) {
            if (encounter.authorizedEnvironmentStep.equals(stepId)) return false;
            throw new IllegalStateException("another environment step is executing");
        }
        Math.addExact(encounter.environmentTime, 1); // Reject exhausted clocks before world authorization.
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.authorizedEnvironmentStep = stepId;
        encounter.environmentStepAuthorized = true;
        setVersion(encounter, nextVersion);
        return true;
    }

    /** Abort a reserved step when no simulation was performed. */
    public boolean cancelEnvironmentStep(UUID encounterId, UUID stepId) {
        Objects.requireNonNull(stepId);
        Encounter encounter = require(encounterId);
        if (!Objects.equals(encounter.authorizedEnvironmentStep, stepId)) return false;
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.authorizedEnvironmentStep = null;
        setVersion(encounter, nextVersion);
        return true;
    }

    /** A world tick may already have changed the world when it fails. Keep that uncertainty
     *  under the reserved step ID without charging an environment budget. */
    public OperationRecord.Result failEnvironmentStep(UUID encounterId, UUID stepId,
                                                      long serverTick, String reason) {
        Objects.requireNonNull(stepId);
        Objects.requireNonNull(reason);
        Encounter encounter = require(encounterId);
        OperationRecord.Result previous = encounter.operations.finalResults.get(stepId);
        if (previous != null) {
            if (previous.outcome() != OperationRecord.Outcome.UNKNOWN || !previous.reason().equals(reason))
                throw new IllegalStateException("environment step result conflict");
            return previous;
        }
        if (!stepId.equals(encounter.authorizedEnvironmentStep)
            || encounter.completedEnvironmentSteps.contains(stepId))
            throw new IllegalStateException("environment step was not reserved");
        long nextVersion = Math.addExact(encounter.version, 1);
        // The encounter ID is the stable environment principal; no member owned this step.
        OperationRecord.Snapshot snapshot = new OperationRecord.Snapshot(stepId, null,
            encounterId, encounterId, null, null, serverTick, encounter.version,
            null, null, OperationRecord.Kind.ENVIRONMENT, observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            OperationRecord.Outcome.UNKNOWN, reason, 0, 0, nextVersion, true);
        encounter.authorizedEnvironmentStep = null;
        encounter.completedEnvironmentSteps.add(stepId);
        encounter.operations.causes.put(stepId, snapshot);
        encounter.operations.finalResults.put(stepId, result);
        encounter.operations.stepResults.computeIfAbsent(stepId, ignored -> new HashMap<>()).put(0, result);
        encounter.operations.history.add(result);
        setVersion(encounter, nextVersion);
        return result;
    }

    /** Caller supplies a stable ID for the simulation step it actually completed. */
    public boolean commitEnvironmentStep(UUID encounterId, UUID stepId) {
        Objects.requireNonNull(stepId);
        Encounter encounter = require(encounterId);
        if (encounter.completedEnvironmentSteps.contains(stepId)) return false;
        if (encounter.phase != EncounterPhase.ENVIRONMENT || encounter.environmentRemaining < 1)
            throw new IllegalStateException("not an environment turn");
        if (!stepId.equals(encounter.authorizedEnvironmentStep) || !encounter.operations.pending.isEmpty())
            throw new IllegalStateException("environment step was not authorized or is still executing");
        long nextVersion = Math.addExact(encounter.version, 1);
        long nextRound = encounter.environmentRemaining == 1 ? Math.addExact(encounter.round, 1) : encounter.round;
        long nextEnvironmentTime = Math.addExact(encounter.environmentTime, 1);
        List<UUID> nextOrder = null;
        if (encounter.environmentRemaining == 1) {
            nextOrder = new ArrayList<>();
            for (Member member : encounter.members.values())
                if (member.eligibleRound <= nextRound) nextOrder.add(member.id);
            nextOrder.sort(Comparator.<UUID>comparingInt(id -> encounter.members.get(id).initiative).reversed()
                .thenComparingInt(id -> encounter.members.get(id).tieBreak).thenComparing(UUID::compareTo));
            if (nextOrder.isEmpty()) throw new IllegalStateException("no eligible member for next round");
            nextOrder.add(encounter.environment.id());
        }
        // The world step already executed. Commit the accounting and the version before the turn
        // transition, so a failing boundary observer cannot leave mutated budgets under the old
        // version (which a later abort would try to record as still-reserved and fail).
        encounter.completedEnvironmentSteps.add(stepId);
        encounter.authorizedEnvironmentStep = null;
        encounter.environmentTime = nextEnvironmentTime;
        setVersion(encounter, nextVersion);
        if (--encounter.environmentRemaining == 0) {
            encounter.phase = encounter.hostile.isEmpty() ? EncounterPhase.CANDIDATE : EncounterPhase.ACTIVE;
            encounter.round = nextRound;
            encounter.order.clear();
            encounter.order.addAll(nextOrder);
            encounter.cursor = 0;
            beginMemberTurn(encounter, encounter.members.get(encounter.order.get(encounter.cursor)));
        }
        return true;
    }

    public Set<UUID> end(UUID encounterId) {
        Encounter encounter = encounters.get(encounterId);
        if (encounter == null) return Set.of();
        Math.addExact(encounter.version, (long) encounter.operations.pending.size() + 1);
        for (UUID operationId : pendingChildrenFirst(encounter).stream().map(OperationRecord.Snapshot::operationId).toList()) {
            int step = encounter.operations.stepResults.getOrDefault(operationId, Map.of()).size();
            publish(encounterId, operationId, step, OperationRecord.Outcome.UNKNOWN,
                "encounter ended before world outcome was confirmed", 0, 0, true);
        }
        encounter.phase = EncounterPhase.ENDED;
        setVersion(encounter, encounter.version + 1);
        closedEncounters.put(encounterId, view(encounterId));
        encounters.remove(encounterId);
        for (Encounter remaining : encounters.values())
            if (remaining.causalMergeNeighbors.remove(encounterId))
                setStructure(remaining, Math.addExact(remaining.structuralRevision, 1));
        for (UUID member : encounter.members.keySet()) membership.remove(member);
        return Set.copyOf(encounter.members.keySet());
    }

    private Encounter require(UUID id) {
        Encounter encounter = encounters.get(id);
        if (encounter == null) throw new IllegalArgumentException("unknown encounter " + id);
        return encounter;
    }
    private void activate(Encounter encounter, Map<UUID, InitiativeRoll> rolls) {
        encounter.phase = EncounterPhase.ACTIVE;
        for (Member member : encounter.members.values()) applyRoll(member, rolls.get(member.id));
        buildOrder(encounter);
    }
    private void notifyActorTurn(Encounter encounter) {
        actorTurnObserver.accept(new TurnBoundary(encounter.id, encounter.round, currentId(encounter)));
    }
    private InitiativeRoll sampleRoll() { return new InitiativeRoll(1 + random.nextInt(20), random.nextInt()); }
    private Map<UUID, InitiativeRoll> sampleInitiatives(Encounter encounter) {
        Map<UUID, InitiativeRoll> rolls = new HashMap<>();
        for (Member member : encounter.members.values()) rolls.put(member.id, sampleRoll());
        return rolls;
    }
    private void applyRoll(Member member, InitiativeRoll roll) {
        member.initiative = roll.initiative();
        member.tieBreak = roll.tieBreak();
    }
    private void reroll(Encounter encounter) {
        Map<UUID, InitiativeRoll> rolls = sampleInitiatives(encounter);
        encounter.order.clear();
        for (Member member : encounter.members.values()) {
            applyRoll(member, rolls.get(member.id));
            encounter.order.add(member.id);
        }
        sortOrder(encounter);
        encounter.cursor = 0;
    }
    private void buildOrder(Encounter encounter) {
        encounter.order.clear();
        for (Member member : encounter.members.values())
            if (member.eligibleRound <= encounter.round) encounter.order.add(member.id);
        sortOrder(encounter);
        encounter.cursor = 0;
    }
    private void sortOrder(Encounter encounter) {
        encounter.order.remove(encounter.environment.id());
        encounter.order.sort(Comparator.<UUID>comparingInt(id -> encounter.members.get(id).initiative).reversed()
            .thenComparingInt(id -> encounter.members.get(id).tieBreak).thenComparing(UUID::compareTo));
        encounter.order.add(encounter.environment.id());
    }
    private boolean finishMemberTurnState(Encounter encounter, Map<UUID, InitiativeRoll> rolls) {
        if (encounter.phase == EncounterPhase.CANDIDATE && !encounter.hostile.isEmpty()) {
            activate(encounter, rolls);
            notifyActorTurn(encounter);
            return true;
        }
        advanceCursorState(encounter);
        return false;
    }
    private void advanceCursorState(Encounter encounter) {
        Member finishing = encounter.members.get(encounter.order.get(encounter.cursor));
        if (finishing != null) finishing.disengaged = false;
        encounter.cursor++;
        if (encounter.cursor >= encounter.order.size() - 1) {
            enterEnvironment(encounter);
        } else beginMemberTurn(encounter, encounter.members.get(encounter.order.get(encounter.cursor)));
    }
    private void enterEnvironment(Encounter encounter) {
        if (encounter.order.size() > 1) {
            Member previous = encounter.members.get(encounter.order.get(encounter.order.size() - 2));
            if (previous != null) encounter.boundaryPriority = new InitiativeRoll(previous.initiative, previous.tieBreak);
        }
        encounter.cursor = encounter.order.size() - 1;
        encounter.phase = EncounterPhase.ENVIRONMENT;
        encounter.environmentRemaining = encounter.environmentTicks;
        encounter.environmentStepAuthorized = false;
    }
    private void beginMemberTurn(Encounter encounter, Member member) {
        if (member.preserveSpentActionOnNextTurn) {
            member.economy.resetWithOpeningDebt(member.movementBudget);
            member.preserveSpentActionOnNextTurn = false;
        } else member.economy.reset(member.movementBudget);
        member.dodging = false;
        member.disengaged = false;
        actorTurnObserver.accept(new TurnBoundary(encounter.id, encounter.round, member.id));
    }
    private static List<OperationRecord.Snapshot> pendingChildrenFirst(Encounter encounter) {
        return encounter.operations.pending.values().stream()
            .sorted(Comparator.comparingInt((OperationRecord.Snapshot value) -> childDepth(encounter, value)).reversed())
            .toList();
    }

    private ActionCost operationCost(Encounter encounter, OperationRecord.Snapshot snapshot) {
        if (snapshot.kind() == OperationRecord.Kind.TRIGGERED) return abilities.require(snapshot.intent()).cost();
        if (snapshot.kind() == OperationRecord.Kind.PLAN) return ActionCost.FREE;
        if (snapshot.parentId() != null) {
            var parent = encounter.operations.causes.get(snapshot.parentId());
            if (parent != null && parent.kind() == OperationRecord.Kind.PLAN) {
                // Approach movement has its own measured cost, independent of the chosen ability.
                if (snapshot.kind() == OperationRecord.Kind.MOVE) return ActionCost.MOVE;
                if (snapshot.kind() == abilities.require(parent.intent()).executionKind()) return abilities.require(parent.intent()).cost();
                throw new IllegalStateException("plan step does not match ability definition");
            }
        }
        return switch (snapshot.kind()) {
            case ATTACK, DASH, DODGE, DISENGAGE, HELP -> ActionCost.ATTACK;
            case MOVE -> ActionCost.MOVE;
            case PLACE, BREAK, USE_ITEM -> ActionCost.USE;
            default -> ActionCost.FREE;
        };
    }

    private static int childDepth(Encounter encounter, OperationRecord.Snapshot parent) {
        int depth = 1;
        while (parent.parentId() != null) {
            parent = encounter.operations.causes.get(parent.parentId());
            if (parent == null) return Integer.MAX_VALUE;
            depth++;
        }
        return depth;
    }

    private static UUID rootOf(Encounter encounter, OperationRecord.Snapshot parent) {
        while (parent.parentId() != null) {
            parent = encounter.operations.causes.get(parent.parentId());
            if (parent == null) return null;
        }
        return parent.operationId();
    }
}

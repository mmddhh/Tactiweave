package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.action.ActionIntent;

import cc.sighs.dndturn.domain.ability.AbilityRegistry;
import cc.sighs.dndturn.domain.ability.ActionCost;
import cc.sighs.dndturn.domain.ability.BuiltinAbilities;
import cc.sighs.dndturn.domain.action.ExecutionRequest;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.ExecutionConclusion;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.domain.encounter.time.RoundTime;
import cc.sighs.dndturn.domain.spatial.GridCell;
import java.util.ArrayList;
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
    final TurnScheduler turnScheduler = new TurnScheduler(this);
    private final EncounterMembership encounterMembership = new EncounterMembership(this);
    private final EncounterMerge encounterMerge = new EncounterMerge(this);
    private final OutcomePermits outcomePermits = new OutcomePermits(this);
    private final OperationAdmission operationAdmission = new OperationAdmission(this);
    private final CausalAttacks causalAttacks = new CausalAttacks(this);
    private final EncounterRecovery encounterRecovery = new EncounterRecovery(this);

    public record TurnBoundary(UUID encounter, long round, UUID actor) {
        public UUID operation() {
            return UUID.nameUUIDFromBytes(("turn-start:" + encounter + ":" + round + ":" + actor)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    public void bindMovementPenalty(java.util.function.ToIntFunction<UUID> penalty) {
        turnScheduler.bindMovementPenalty(penalty);
    }

    /** Runs after the turn commit; may re-anchor its field, but must not advance another turn. */
    public void bindActorTurnObserver(java.util.function.Consumer<TurnBoundary> observer) {
        turnScheduler.bindActorTurnObserver(observer);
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
        UUID summoner;
        boolean dodging;
        boolean disengaged;
        boolean preserveSpentActionOnNextTurn;
        Member(UUID id, int movementTicks) { this.id = id; this.movementBudget = movementTicks; economy = new ActionEconomy(movementTicks); }
        MemberView view() { return new MemberView(id, initiative, tieBreak, economy.movementTicks(),
            economy.hasAction(), economy.hasBonus(), economy.hasReaction(), dodging, disengaged, eligibleRound); }
    }
    static final class Encounter {
        final UUID id;
        final TurnParticipant environment;
        final RoundTime time;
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
        Encounter(UUID id, EncounterRegion region, RoundTime time) {
            this.id = id; this.region = Objects.requireNonNull(region, "active encounter requires an exact region");
            this.environment = TurnParticipant.environment(id);
            this.time = Objects.requireNonNull(time);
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
                               Set<UUID> targets, Set<EncounterPhase> phases, int maxUses, long validThroughRound) {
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
    AbilityRegistry abilities = BuiltinAbilities.create();
    private boolean definitionsBound;

    /** Bind once before installing the live server epoch. A registry is frozen for this engine lifetime. */
    public void bindAbilityDefinitions(AbilityRegistry definitions) {
        if (definitionsBound || observationEpoch != null) throw new IllegalStateException("ability definitions already bound");
        abilities = Objects.requireNonNull(definitions);
        abilities.freeze();
        definitionsBound = true;
    }
    final Map<UUID, Encounter> encounters = new LinkedHashMap<>();
    final Map<UUID, View> closedEncounters = new HashMap<>();
    final Map<UUID, UUID> membership = new HashMap<>();
    record MergeReceipt(MergePlan plan, EncounterRegion region, long serverTick, UUID primary) {}
    final Map<UUID, MergeReceipt> committedMerges = new HashMap<>();
    final Map<UUID, UUID> mergedInto = new HashMap<>();
    final Random random;
    UUID observationEpoch;

    /** Bind this live engine to one server session; previously published snapshots stay unchanged. */
    public void bindObservationEpoch(UUID epoch) {
        Objects.requireNonNull(epoch);
        if (observationEpoch != null) throw new IllegalStateException("observation epoch already bound");
        observationEpoch = epoch;
    }
    final RoundTime defaultTime;

    public EncounterAuthority(Random random, RoundTime defaultTime) {
        this.random = Objects.requireNonNull(random);
        this.defaultTime = Objects.requireNonNull(defaultTime);
    }

    public RoundTime roundTime(UUID encounterId) { return require(encounterId).time; }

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

    public Revision revision() {
        Map<UUID, Long> versions = new HashMap<>(), structures = new HashMap<>();
        for (Encounter encounter : encounters.values()) {
            versions.put(encounter.id, encounter.version);
            structures.put(encounter.id, encounter.structuralRevision);
        }
        return new Revision(Map.copyOf(versions), Map.copyOf(structures),
            closedEncounters.size(), mergedInto.size(), committedMerges.size());
    }

    public EncounterStateSnapshot exportSnapshot() {
        return EncounterSnapshots.exportSnapshot(defaultTime.ticks(), encounters, closedEncounters, committedMerges, mergedInto);
    }

    /** Rebuild indexes from detached values; no platform action or pending effect is replayed. */
    public static EncounterAuthority restoreSnapshot(EncounterStateSnapshot saved, Random random) {
        var restored = EncounterSnapshots.restoreSnapshot(saved);
        var engine = new EncounterAuthority(random, new RoundTime(saved.roundTicks()));
        engine.encounters.putAll(restored.encounters()); engine.closedEncounters.putAll(restored.closedEncounters());
        engine.membership.putAll(restored.membership()); engine.committedMerges.putAll(restored.committedMerges());
        engine.mergedInto.putAll(restored.mergedInto());
        return engine;
    }

    /** Restored child receipts are immutable. Interrupt only the unexecuted suffix. */
    public void finishRestoredOperation(UUID encounterId, UUID operationId, OperationRecord.Outcome outcome, String reason) {
        var ledger = require(encounterId).operations;
        if (!ledger.pending.containsKey(operationId)) return;
        int next = ledger.stepResults.getOrDefault(operationId, Map.of()).size();
        publish(encounterId, operationId, next, outcome, reason, 0, 0, true);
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
        return encounter.operations.rootOf(Objects.requireNonNull(encounter.operations.causes.get(operationId), "unknown cause"));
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
        return outcomePermits.revokeRestoredPermits(encounterId);
    }

    /** Settle work whose world effects cannot be proven after restart, without replaying it. */
    public int failRestoredWork(UUID encounterId, long serverTick, String reason) {
        return encounterRecovery.failRestoredWork(encounterId, serverTick, reason);
    }

    /** Publish unverified recovery evidence. A null target denotes encounter-wide uncertainty,
     * not an attack authorization; a supplied target must still belong to the encounter. */
    public OperationRecord.Result recordRestoredUnknown(UUID encounterId, UUID operationId,
                                                        UUID ownerId, UUID sourceId, UUID targetId,
                                                        long serverTick, String reason) {
        return encounterRecovery.recordRestoredUnknown(encounterId, operationId, ownerId, sourceId, targetId, serverTick, reason);
    }

    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members) {
        return encounterMembership.beginCandidate(id, region, members);
    }

    /** Per-member mobility is independent of the encounter's single captured clock. */
    public UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members,
                               Map<UUID, Integer> movementBudgets, RoundTime time) {
        return encounterMembership.beginCandidate(id, region, members, movementBudgets, time);
    }

    public boolean join(UUID encounterId, UUID member) {
        return encounterMembership.join(encounterId, member);
    }

    public boolean join(UUID encounterId, UUID member, int movementBudget) {
        return encounterMembership.join(encounterId, member, movementBudget);
    }

    /** Admit a new summoned body once, while its creator's paid step is still pending. */
    public boolean joinSummon(UUID encounterId, UUID member, int movementBudget, UUID step, UUID enemy) {
        return encounterMembership.joinSummon(encounterId, member, movementBudget, step, enemy);
    }

    public boolean leave(UUID encounterId, UUID memberId) {
        return encounterMembership.leave(encounterId, memberId);
    }

    /**
     * Re-anchor the encounter's continuous field, used when the field follows its participants.
     * The caller supplies a freshly sampled region; its version must advance past the current one.
     */
    public void updateRegion(UUID encounterId, EncounterRegion region) {
        Objects.requireNonNull(region);
        Encounter encounter = require(encounterId);
        if (!encounter.region.dimension().equals(region.dimension()))
            throw new IllegalArgumentException("region dimension changed");
        if (region.version() <= encounter.region.version())
            throw new IllegalArgumentException("region version must advance");
        long nextVersion = Math.addExact(encounter.version, 1);
        long nextStructuralRevision = Math.addExact(encounter.structuralRevision, 1);
        encounter.region = region;
        encounter.version = nextVersion;
        encounter.structuralRevision = nextStructuralRevision;
    }

    public void setHostile(UUID encounterId, UUID source, UUID target, boolean hostile) {
        encounterMembership.setHostile(encounterId, source, target, hostile);
    }

    public boolean isHostile(UUID encounterId, UUID source, UUID target) {
        return encounterMembership.isHostile(encounterId, source, target);
    }

    public boolean pendingActionDebt(UUID encounterId, UUID actor) {
        return encounterMembership.pendingActionDebt(encounterId, actor);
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
        return encounterMembership.assessExit(encounterId, actor, distance, positions);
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

    static Map<UUID, MemberView> memberViews(Encounter encounter) {
        Map<UUID, MemberView> members = new LinkedHashMap<>();
        encounter.members.forEach((id, member) -> members.put(id, member.view()));
        return members;
    }

    static UUID currentId(Encounter encounter) {
        return encounter.phase == EncounterPhase.ENDED
            || encounter.order.isEmpty() ? null : encounter.order.get(encounter.cursor);
    }

    /** Page immutable results by sequence index for ordered network or debug consumers. */
    public record ChildOutcome(OperationRecord.Outcome outcome, float damage) {}

    /** Synchronous execution scope. Call before dispatch and summarize before releasing its parent. */
    public int resultCursor(UUID encounterId) { return require(encounterId).operations.history.size(); }

    public ChildOutcome childOutcome(OperationRecord.Snapshot parent, int cursor, OperationRecord.Outcome outcome) {
        var ledger = require(parent.encounterId()).operations;
        if (!parent.equals(ledger.pending.get(parent.operationId()))) throw new IllegalStateException("parent closed");
        return ledger.summarize(parent.operationId(), cursor, outcome);
    }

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
        return region.containsPoint(x, y, z);
    }

    /** Chooses the canonical domain for two presently overlapping region snapshots. */
    public UUID primaryDomain(UUID firstId, UUID secondId) {
        Encounter first = require(firstId);
        Encounter second = require(secondId);
        if (first == second) return firstId;
        if (!first.region.overlaps(second.region))
            throw new IllegalArgumentException("encounters do not have overlapping continuous regions");
        return encounterMerge.comparePriority(first, second) >= 0 ? firstId : secondId;
    }

    /** Finds the whole connected component before choosing a primary from one snapshot. */
    public MergePlan planMerge(UUID seedId) {
        return encounterMerge.planMerge(seedId);
    }

    public MergePlan requestCausalMerge(UUID sourceId, UUID targetId) {
        return encounterMerge.requestCausalMerge(sourceId, targetId);
    }

    /** Detect additional sessions reached by a newly sampled, still provisional region. */
    public MergePlan planMergeProjected(UUID seedId, EncounterRegion projectedRegion) {
        return encounterMerge.planMergeProjected(seedId, projectedRegion);
    }

    /** A canceled reservation also closes the captured entry: the world may already have run. */
    public boolean mergeWindowExpired(MergePlan plan) {
        return encounterMerge.mergeWindowExpired(plan);
    }

    /** Retain the originally captured primary when only its environment entry was missed. */
    public MergePlan renewMergePlan(MergePlan plan) {
        return encounterMerge.renewMergePlan(plan);
    }

    /** Commit a captured connected component at its primary environment boundary. */
    public OperationRecord.Result commitMerge(MergePlan plan, EncounterRegion sampledRegion,
                                              UUID operationId, long serverTick) {
        return encounterMerge.commitMerge(plan, sampledRegion, operationId, serverTick);
    }

    /** Issue a bounded damage capability while its causal operation is executing. */
    public void issueOutcomePermit(OutcomePermit permit) {
        outcomePermits.issueOutcomePermit(permit);
    }

    public boolean revokeEffectPermit(UUID encounterId, UUID permitId) {
        return outcomePermits.revokeEffectPermit(encounterId, permitId);
    }

    /** Capture before world execution. Duplicate IDs never authorize a second execution. */
    public boolean beginOperation(OperationRecord.Snapshot snapshot) {
        return operationAdmission.beginOperation(snapshot);
    }

    /** Finite child admission after server-owned reaction evidence has been resolved. No root-action bypass. */
    public boolean beginTriggeredOperation(OperationRecord.Snapshot snapshot, ExecutionRequest request) {
        return operationAdmission.beginTriggeredOperation(snapshot, request);
    }

    /** Refund the action of a sustained use interrupted before it produced an effect. */
    public boolean refundUseAction(UUID encounterId, UUID owner) {
        return operationAdmission.refundUseAction(encounterId, owner);
    }

    /** Register a projectile's first causal attack during an authorized environment step. */
    public boolean beginCausalProjectileAttack(ProjectileOrigin origin, OperationRecord.Snapshot snapshot) {
        return causalAttacks.beginCausalProjectileAttack(origin, snapshot);
    }

    /**
     * A just-admitted out-of-encounter attacker resolves one immediate root ATTACK outside its own
     * turn. The owner need not be the current actor; instead of spending now, its next own turn is
     * charged one action, so the intrusion is never free and never queue-jumps the initiative order.
     */
    public boolean beginIntrusionAttack(OperationRecord.Snapshot snapshot) {
        return causalAttacks.beginIntrusionAttack(snapshot);
    }

    /** Charge one action to a member's next own turn; used by immediate out-of-turn settlements. */
    public void preserveActionOnNextTurn(UUID encounterId, UUID member) {
        causalAttacks.preserveActionOnNextTurn(encounterId, member);
    }

    /** A verified item launch may produce one bounded causal effect in an authorized environment step.
     * This grants no new action and does not debit the shooter's next turn. */
    public boolean beginCausalItemImpact(ProjectileOrigin origin, OperationRecord.Snapshot snapshot) {
        return causalAttacks.beginCausalItemImpact(origin, snapshot);
    }

    /** Record an arrow collision that cannot be authorized, before vanilla applies its impact. */
    public OperationRecord.Result rejectCausalProjectileEffect(UUID encounterId, UUID operationId,
                                                                UUID ownerId, UUID projectileId,
                                                                UUID targetId, long serverTick,
                                                                String reason) {
        return causalAttacks.rejectCausalProjectileEffect(encounterId, operationId, ownerId, projectileId, targetId, serverTick, reason);
    }

    /** A contact with no permitted world mutation still has an explicit observed outcome. */
    public OperationRecord.Result recordCausalProjectileContact(UUID encounterId, UUID operationId,
            UUID ownerId, UUID projectileId, UUID targetId, long serverTick, OperationRecord.Outcome outcome, String reason) {
        return causalAttacks.recordCausalProjectileContact(encounterId, operationId, ownerId, projectileId, targetId, serverTick, outcome, reason);
    }

    /** Effect operations must present a server-issued capability. */
    public boolean beginOperation(OperationRecord.Snapshot snapshot, UUID permitId) {
        return operationAdmission.beginOperation(snapshot, permitId);
    }

    /** A plan may run one movement step, then its exact selected capability, sequentially. */
    public boolean beginPlanStep(OperationRecord.Snapshot snapshot) {
        return operationAdmission.beginPlanStep(snapshot);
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
        encounter.operations.recordTerminal(result);
        encounter.version = version;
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
        return encounterMembership.beginCandidate(id, region, members, time);
    }

    public OperationRecord.Result publish(UUID encounterId, UUID operationId, int step,
                                          OperationRecord.Outcome outcome, String reason, int movementTicks, float damage,
                                          boolean terminal, DamageTrace trace, ExecutionConclusion conclusion,
                                          ActionFailure.Details failure) {
        Objects.requireNonNull(failure);
        if (closedEncounters.containsKey(encounterId)) {
            for (OperationRecord.Result previous : closedEncounters.get(encounterId).results()) {
                if (previous.snapshot().operationId().equals(operationId) && previous.step() == step)
                    return OperationLedger.matchingResult(previous, outcome, reason, movementTicks, damage, terminal, trace, conclusion, failure);
            }
            throw new IllegalStateException("closed encounter has no such step");
        }
        Encounter encounter = require(encounterId);
        OperationRecord.Result existingStep = encounter.operations.stepResults.getOrDefault(operationId, Map.of()).get(step);
        if (existingStep != null) return OperationLedger.matchingResult(existingStep, outcome, reason, movementTicks, damage, terminal, trace, conclusion, failure);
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
            && !encounter.hostile.isEmpty() ? turnScheduler.sampleInitiatives(encounter) : Map.of();
        OperationRecord.Result result = new OperationRecord.Result(snapshot, step, outcome, reason,
            movementTicks, damage, nextVersion, terminal, trace, conclusion, failure);
        var cost = operationAdmission.operationCost(encounter, snapshot);
        boolean commitAction = snapshot.kind() != OperationRecord.Kind.PLAN
            && cost.commitPoint() == ActionCost.CommitPoint.ACCEPTED_EFFECT && step == 0
            && (outcome == OperationRecord.Outcome.ACCEPTED || outcome == OperationRecord.Outcome.COMPLETED
                || outcome == OperationRecord.Outcome.PARTIAL || outcome == OperationRecord.Outcome.UNKNOWN);
        if (commitAction && (member == null || !member.economy.available(cost)))
            throw new IllegalStateException("reserved action unavailable");
        if (terminal
            && encounter.operations.pending.values().stream().anyMatch(child -> operationId.equals(child.parentId())
                && (snapshot.kind() == OperationRecord.Kind.PLAN || child.kind() == OperationRecord.Kind.TRIGGERED)))
            throw new IllegalStateException("child operation still executing");
        if (commitAction) {
            member.economy.spend(cost);
        }
        if (member != null) member.economy.spendMovement(movementTicks);
        encounter.version = nextVersion;
        encounter.operations.append(result);
        if (finishTurn) turnScheduler.finishMemberTurnState(encounter, rolls);
        return result;
    }

    /** Completes one member turn, including candidate hostility review; returns true on activation. */
    boolean endTurn(UUID encounterId, UUID owner) {
        return turnScheduler.endTurn(encounterId, owner);
    }

    /** Number of committed environment steps, independent of wall time and completed-ID archives. */
    public long environmentTime(UUID encounterId) { return require(encounterId).environmentTime; }

    /** The currently reserved environment step, if any; used by the execution-deadline backstop. */
    public UUID authorizedEnvironmentStep(UUID encounterId) { return require(encounterId).authorizedEnvironmentStep; }

    /** One observed environmental callback. The scheduler step, not its original actor, is the authority. */
    public boolean beginEnvironmentEffect(OperationRecord.Snapshot snapshot, UUID step) {
        return turnScheduler.beginEnvironmentEffect(snapshot, step);
    }

    /** Reserve one named simulation step; only one may execute at a time. */
    public boolean authorizeEnvironmentStep(UUID encounterId, UUID stepId) {
        return turnScheduler.authorizeEnvironmentStep(encounterId, stepId);
    }

    /** Abort a reserved step when no simulation was performed. */
    public boolean cancelEnvironmentStep(UUID encounterId, UUID stepId) {
        return turnScheduler.cancelEnvironmentStep(encounterId, stepId);
    }

    /** A world tick may already have changed the world when it fails. Keep that uncertainty
     *  under the reserved step ID without charging an environment budget. */
    public OperationRecord.Result failEnvironmentStep(UUID encounterId, UUID stepId,
                                                      long serverTick, String reason) {
        return turnScheduler.failEnvironmentStep(encounterId, stepId, serverTick, reason);
    }

    /** Caller supplies a stable ID for the simulation step it actually completed. */
    public boolean commitEnvironmentStep(UUID encounterId, UUID stepId) {
        return turnScheduler.commitEnvironmentStep(encounterId, stepId);
    }

    public Set<UUID> end(UUID encounterId) {
        return encounterMembership.end(encounterId);
    }

    Encounter require(UUID id) {
        Encounter encounter = encounters.get(id);
        if (encounter == null) throw new IllegalArgumentException("unknown encounter " + id);
        return encounter;
    }
}

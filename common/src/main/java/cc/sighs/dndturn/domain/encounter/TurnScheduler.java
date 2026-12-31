package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority.*;

final class TurnScheduler {
    private final EncounterAuthority coordinator;

    TurnScheduler(EncounterAuthority owner) { this.coordinator = owner; }

    private java.util.function.ToIntFunction<UUID> movementPenalty = actor -> 0;

    void bindMovementPenalty(java.util.function.ToIntFunction<UUID> penalty) {
        movementPenalty = Objects.requireNonNull(penalty);
    }

    int effectiveMovement(Member member) {
        return Math.max(0, member.movementBudget - Math.max(0, movementPenalty.applyAsInt(member.id)));
    }

    private java.util.function.Consumer<TurnBoundary> actorTurnObserver = boundary -> {};

    void bindActorTurnObserver(java.util.function.Consumer<TurnBoundary> observer) {
        actorTurnObserver = Objects.requireNonNull(observer);
    }

    boolean endTurn(UUID encounterId, UUID owner) {
        Encounter encounter = coordinator.require(encounterId);
        if (encounter.phase != EncounterPhase.CANDIDATE && encounter.phase != EncounterPhase.ACTIVE)
            throw new IllegalStateException("not a member turn");
        if (!owner.equals(encounter.order.get(encounter.cursor))) throw new IllegalStateException("not owner");
        if (!encounter.operations.pending.isEmpty()) throw new IllegalStateException("action still executing");
        long nextVersion = Math.addExact(encounter.version, 1);
        Map<UUID, InitiativeRoll> rolls = encounter.phase == EncounterPhase.CANDIDATE
            && !encounter.hostile.isEmpty() ? sampleInitiatives(encounter) : Map.of();
        encounter.version = nextVersion;
        boolean activated = finishMemberTurnState(encounter, rolls);
        return activated;
    }

    boolean beginEnvironmentEffect(OperationRecord.Snapshot snapshot, UUID step) {
        Objects.requireNonNull(snapshot); Objects.requireNonNull(step);
        var encounter = coordinator.require(snapshot.encounterId());
        var prior = encounter.operations.causes.get(snapshot.operationId());
        if (prior != null) {
            if (!prior.equals(snapshot)) throw new IllegalStateException("environment effect payload conflict");
            return false;
        }
        if (snapshot.kind() != OperationRecord.Kind.ENVIRONMENT || snapshot.parentId() != null
            || snapshot.source() == null || snapshot.sourceCell() == null
            || encounter.phase != EncounterPhase.ENVIRONMENT || !step.equals(encounter.authorizedEnvironmentStep)
            || !snapshot.owner().equals(EncounterAuthority.currentId(encounter)) || encounter.members.containsKey(snapshot.owner())
            || snapshot.encounterVersion() != encounter.version || !encounter.operations.pending.isEmpty()) return false;
        long version = Math.addExact(encounter.version, 1);
        encounter.operations.register(snapshot);
        encounter.version = version;
        return true;
    }

    boolean authorizeEnvironmentStep(UUID encounterId, UUID stepId) {
        Objects.requireNonNull(stepId);
        Encounter encounter = coordinator.require(encounterId);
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
        encounter.version = nextVersion;
        return true;
    }

    boolean cancelEnvironmentStep(UUID encounterId, UUID stepId) {
        Objects.requireNonNull(stepId);
        Encounter encounter = coordinator.require(encounterId);
        if (!Objects.equals(encounter.authorizedEnvironmentStep, stepId)) return false;
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.authorizedEnvironmentStep = null;
        encounter.version = nextVersion;
        return true;
    }

    OperationRecord.Result failEnvironmentStep(UUID encounterId, UUID stepId,
                                                      long serverTick, String reason) {
        Objects.requireNonNull(stepId);
        Objects.requireNonNull(reason);
        Encounter encounter = coordinator.require(encounterId);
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
            null, null, OperationRecord.Kind.ENVIRONMENT, coordinator.observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            OperationRecord.Outcome.UNKNOWN, reason, 0, 0, nextVersion, true);
        encounter.authorizedEnvironmentStep = null;
        encounter.completedEnvironmentSteps.add(stepId);
        encounter.operations.recordTerminal(result);
        encounter.version = nextVersion;
        return result;
    }

    boolean commitEnvironmentStep(UUID encounterId, UUID stepId) {
        Objects.requireNonNull(stepId);
        Encounter encounter = coordinator.require(encounterId);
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
            sortMembers(encounter, nextOrder);
            if (nextOrder.isEmpty()) throw new IllegalStateException("no eligible member for next round");
            nextOrder.add(encounter.environment.id());
        }
        // The world step already executed. Commit the accounting and the version before the turn
        // transition, so a failing boundary observer cannot leave mutated budgets under the old
        // version (which a later abort would try to record as still-reserved and fail).
        encounter.completedEnvironmentSteps.add(stepId);
        encounter.authorizedEnvironmentStep = null;
        encounter.environmentTime = nextEnvironmentTime;
        encounter.version = nextVersion;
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

    void activate(Encounter encounter, Map<UUID, InitiativeRoll> rolls) {
        encounter.phase = EncounterPhase.ACTIVE;
        for (Member member : encounter.members.values()) applyRoll(member, rolls.get(member.id));
        buildOrder(encounter);
    }

    void notifyActorTurn(Encounter encounter) {
        actorTurnObserver.accept(new TurnBoundary(encounter.id, encounter.round, EncounterAuthority.currentId(encounter)));
    }

    InitiativeRoll sampleRoll() { return new InitiativeRoll(1 + coordinator.random.nextInt(20), coordinator.random.nextInt()); }

    Map<UUID, InitiativeRoll> sampleInitiatives(Encounter encounter) {
        Map<UUID, InitiativeRoll> rolls = new HashMap<>();
        for (Member member : encounter.members.values()) rolls.put(member.id, sampleRoll());
        return rolls;
    }

    void applyRoll(Member member, InitiativeRoll roll) {
        member.initiative = roll.initiative();
        member.tieBreak = roll.tieBreak();
    }

    void reroll(Encounter encounter) {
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

    private static void sortMembers(Encounter encounter, List<UUID> order) {
        var initiative = Comparator.<UUID>comparingInt(id -> encounter.members.get(id).initiative).reversed()
                .thenComparingInt(id -> encounter.members.get(id).tieBreak).thenComparing(UUID::compareTo);
        order.sort(Comparator.<UUID, UUID>comparing(id -> {
            var leader = encounter.members.get(id).summoner;
            return leader == null ? id : leader;
        }, initiative).thenComparing(id -> encounter.members.get(id).summoner != null).thenComparing(UUID::compareTo));
    }

    private void sortOrder(Encounter encounter) {
        encounter.order.remove(encounter.environment.id());
        sortMembers(encounter, encounter.order);
        encounter.order.add(encounter.environment.id());
    }

    boolean finishMemberTurnState(Encounter encounter, Map<UUID, InitiativeRoll> rolls) {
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

    void enterEnvironment(Encounter encounter) {
        if (encounter.order.size() > 1) {
            Member previous = encounter.members.get(encounter.order.get(encounter.order.size() - 2));
            if (previous != null) encounter.boundaryPriority = new InitiativeRoll(previous.initiative, previous.tieBreak);
        }
        encounter.cursor = encounter.order.size() - 1;
        encounter.phase = EncounterPhase.ENVIRONMENT;
        encounter.environmentRemaining = encounter.time.ticks();
        encounter.environmentStepAuthorized = false;
    }

    void beginMemberTurn(Encounter encounter, Member member) {
        member.economy.reset(member.movementBudget);
        if (member.preserveSpentActionOnNextTurn) {
            member.economy.spendAction();
            member.preserveSpentActionOnNextTurn = false;
        }
        member.dodging = false;
        member.disengaged = false;
        actorTurnObserver.accept(new TurnBoundary(encounter.id, encounter.round, member.id));
        int penalty = member.movementBudget - effectiveMovement(member);
        if (penalty > 0) member.economy.applyPenalty(penalty);
    }
}

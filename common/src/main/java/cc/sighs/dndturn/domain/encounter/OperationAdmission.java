package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.ability.AbilityDefinition;
import cc.sighs.dndturn.domain.ability.ActionCost;
import cc.sighs.dndturn.domain.action.ExecutionRequest;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority.*;

final class OperationAdmission {
    private final EncounterAuthority coordinator;

    OperationAdmission(EncounterAuthority owner) { this.coordinator = owner; }

    boolean beginOperation(OperationRecord.Snapshot snapshot) {
        return beginOperation(snapshot, null);
    }

    boolean beginTriggeredOperation(OperationRecord.Snapshot snapshot, ExecutionRequest request) {
        Objects.requireNonNull(request);
        if (coordinator.closedEncounters.containsKey(snapshot.encounterId())) {
            var result = coordinator.resultFor(snapshot.encounterId(), snapshot.operationId());
            if (result == null || !result.snapshot().equals(snapshot))
                throw new IllegalStateException("closed encounter trigger payload conflict");
            return false;
        }
        var encounter = coordinator.require(snapshot.encounterId());
        var previous = encounter.operations.causes.get(snapshot.operationId());
        if (previous != null) {
            if (!previous.equals(snapshot)) throw new IllegalArgumentException("trigger operation payload conflict");
            return false;
        }
        var parent = encounter.operations.pending.get(snapshot.parentId());
        var definition = coordinator.abilities.require(snapshot.intent());
        boolean reaction = definition.cost().requiresReaction() || definition.cost().equals(ActionCost.FREE);
        if (snapshot.kind() != OperationRecord.Kind.TRIGGERED || parent == null
                || definition.activation() != AbilityDefinition.Activation.TRIGGERED
                || !snapshot.operationId().equals(request.operation()) || !snapshot.owner().equals(request.actor())
                || !snapshot.intent().equals(request.intent()) || !definition.cost().equals(request.cost())
                || !definition.executor().equals(request.executor()) || !snapshot.intent().source().equals(request.evidence())
                || !snapshot.encounterId().equals(request.encounter()) || request.encounterVersion() != encounter.version
                || snapshot.encounterVersion() != encounter.version
                || !Objects.equals(snapshot.observationEpoch(), parent.observationEpoch())
                || coordinator.observationEpoch != null && !coordinator.observationEpoch.equals(snapshot.observationEpoch())
                || !reaction && (!snapshot.owner().equals(parent.owner()) || !snapshot.owner().equals(EncounterAuthority.currentId(encounter)))
                || reaction && !snapshot.owner().equals(parent.owner()) && !snapshot.owner().equals(parent.target())
                || !snapshot.owner().equals(snapshot.source())
                || encounter.operations.childDepth(parent) >= 8
                || encounter.operations.childrenByRoot.getOrDefault(encounter.operations.rootOf(parent), 0) >= 64) return false;
        var member = encounter.members.get(snapshot.owner());
        if (member == null || !member.economy.available(definition.cost())
                || resourcePending(encounter, snapshot.owner(), definition.cost().resource())) return false;
        long nextVersion = Math.addExact(encounter.version, 1);
        if (definition.cost().commitPoint() == ActionCost.CommitPoint.LEGAL_ATTACK) {
            member.economy.spend(definition.cost());
        }
        encounter.operations.childrenByRoot.merge(encounter.operations.rootOf(parent), 1, Integer::sum);
        encounter.operations.register(snapshot);
        encounter.version = nextVersion;
        return true;
    }

    /** Pending accepted-effect operations retain their claim without maintaining a second balance. */
    private boolean resourcePending(Encounter encounter, UUID actor, ActionCost.Resource resource) {
        if (resource == ActionCost.Resource.FREE || resource == ActionCost.Resource.MOVEMENT) return false;
        return encounter.operations.pending.values().stream().anyMatch(operation -> operation.owner().equals(actor)
                && operationCost(encounter, operation).resource() == resource
                && operationCost(encounter, operation).commitPoint() == ActionCost.CommitPoint.ACCEPTED_EFFECT
                && encounter.operations.stepResults.getOrDefault(operation.operationId(), Map.of()).isEmpty());
    }

    boolean refundUseAction(UUID encounterId, UUID owner) {
        Encounter encounter = coordinator.encounters.get(encounterId);
        if (encounter == null) return false;
        Member member = encounter.members.get(owner);
        if (member == null || !member.economy.refundAction()) return false;
        encounter.version = Math.addExact(encounter.version, 1);
        return true;
    }

    boolean beginOperation(OperationRecord.Snapshot snapshot, UUID permitId) {
        return beginOperation(snapshot, permitId, false);
    }

    boolean beginPlanStep(OperationRecord.Snapshot snapshot) {
        return beginOperation(snapshot, null, true);
    }

    boolean beginOperation(OperationRecord.Snapshot snapshot, UUID permitId, boolean planStep) {
        Objects.requireNonNull(snapshot);
        if (coordinator.closedEncounters.containsKey(snapshot.encounterId())) {
            OperationRecord.Result previousResult = coordinator.resultFor(snapshot.encounterId(), snapshot.operationId());
            if (previousResult == null) throw new IllegalStateException("closed encounter has no such operation");
            if (!previousResult.snapshot().equals(snapshot)) throw new IllegalStateException("operation payload conflict");
            return false;
        }
        Encounter encounter = coordinator.require(snapshot.encounterId());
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
                || snapshot.kind() != OperationRecord.Kind.MOVE && snapshot.kind() != coordinator.abilities.require(plan.intent()).executionKind()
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
            UUID rootId = parent == null ? null : encounter.operations.rootOf(parent);
            boolean damage = OutcomePermits.authorizes(encounter, snapshot, parent, permitId);
            boolean reaction = parent != null && snapshot.kind() == OperationRecord.Kind.INTERRUPT
                && encounter.operations.pending.containsKey(parent.operationId())
                && (encounter.phase == EncounterPhase.ACTIVE
                        && (parent.kind() == OperationRecord.Kind.ATTACK || parent.kind() == OperationRecord.Kind.DAMAGE)
                    || encounter.phase == EncounterPhase.ENVIRONMENT && encounter.authorizedEnvironmentStep != null
                        && (parent.kind() == OperationRecord.Kind.ATTACK
                            || parent.kind() == OperationRecord.Kind.ENVIRONMENT && parent.parentId() != null)
                        && !parent.owner().equals(parent.source()))
                && snapshot.owner().equals(parent.target()) && Objects.equals(snapshot.target(), parent.owner())
                && encounter.members.containsKey(snapshot.owner())
                && snapshot.owner().equals(snapshot.source())
                && encounter.members.get(snapshot.owner()).economy.hasReaction()
                && !resourcePending(encounter, snapshot.owner(), ActionCost.Resource.REACTION);
            if ((!damage && !reaction) || (reaction && permitId != null)
                || encounter.operations.childDepth(parent) >= 8 || rootId == null
                || encounter.operations.childrenByRoot.getOrDefault(rootId, 0) >= 64) return false;
            long nextVersion = Math.addExact(encounter.version, 1);
            if (reaction) encounter.members.get(snapshot.owner()).economy.spendReaction();
            if (damage) OutcomePermits.consume(encounter, permitId);
            encounter.operations.childrenByRoot.merge(rootId, 1, Integer::sum);
            encounter.operations.register(snapshot);
            encounter.version = nextVersion;
            return true;
        }
        if (permitId != null || !encounter.members.containsKey(snapshot.owner())) return false;
        if (encounter.phase != EncounterPhase.ACTIVE && encounter.phase != EncounterPhase.CANDIDATE) return false;
        if (encounter.phase == EncounterPhase.CANDIDATE && snapshot.kind() != OperationRecord.Kind.ATTACK
            && snapshot.kind() != OperationRecord.Kind.TURN_START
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
        if (snapshot.kind() == OperationRecord.Kind.TURN_START && (snapshot.target() != null
                || snapshot.parentId() != null || snapshot.intent() != null
                || !snapshot.operationId().equals(new TurnBoundary(encounter.id, encounter.round, current).operation())))
            return false;
        Member member = encounter.members.get(current);
        if (snapshot.kind() == OperationRecord.Kind.ATTACK
            && (snapshot.target() == null || !encounter.members.containsKey(snapshot.target())
                || snapshot.target().equals(snapshot.owner()))) return false;
        var cost = operationCost(encounter, snapshot);
        if (!member.economy.available(cost)) return false;
        if (snapshot.kind() == OperationRecord.Kind.PLAN
                && !member.economy.available(coordinator.abilities.require(snapshot.intent()).cost())) return false;
        int dash = snapshot.kind() == OperationRecord.Kind.DASH ? coordinator.turnScheduler.effectiveMovement(member) : 0;
        Math.addExact(member.economy.grant().initial(), dash);
        long nextVersion = Math.addExact(encounter.version, 1);
        Map<UUID, InitiativeRoll> initiativeRolls = encounter.phase == EncounterPhase.CANDIDATE
            && snapshot.kind() == OperationRecord.Kind.ATTACK ? coordinator.turnScheduler.sampleInitiatives(encounter) : Map.of();
        if (cost.commitPoint() == ActionCost.CommitPoint.LEGAL_ATTACK) member.economy.spend(cost);
        if (snapshot.kind() == OperationRecord.Kind.DODGE) member.dodging = true;
        if (snapshot.kind() == OperationRecord.Kind.DISENGAGE) member.disengaged = true;
        if (snapshot.kind() == OperationRecord.Kind.DASH) member.economy.grantDash(snapshot.operationId(), dash);
        boolean activated = encounter.phase == EncounterPhase.CANDIDATE && snapshot.kind() == OperationRecord.Kind.ATTACK;
        if (activated) {
            encounter.hostile.add(new Relation(snapshot.owner(), snapshot.target()));
            coordinator.turnScheduler.activate(encounter, initiativeRolls);
            if (!snapshot.owner().equals(EncounterAuthority.currentId(encounter)))
                member.preserveSpentActionOnNextTurn = true;
        }
        encounter.operations.register(snapshot);
        if (snapshot.kind() == OperationRecord.Kind.ATTACK)
            encounter.attackersWithRegisteredAttempt.add(snapshot.owner());
        encounter.version = nextVersion;
        if (activated) coordinator.turnScheduler.notifyActorTurn(encounter);
        return true;
    }

    ActionCost operationCost(Encounter encounter, OperationRecord.Snapshot snapshot) {
        if (snapshot.kind() == OperationRecord.Kind.TRIGGERED) return coordinator.abilities.require(snapshot.intent()).cost();
        if (snapshot.kind() == OperationRecord.Kind.PLAN) return ActionCost.FREE;
        if (snapshot.parentId() != null) {
            var parent = encounter.operations.causes.get(snapshot.parentId());
            if (parent != null && parent.kind() == OperationRecord.Kind.PLAN) {
                // Approach movement has its own measured cost, independent of the chosen ability.
                if (snapshot.kind() == OperationRecord.Kind.MOVE) return ActionCost.MOVE;
                if (snapshot.kind() == coordinator.abilities.require(parent.intent()).executionKind()) return coordinator.abilities.require(parent.intent()).cost();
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
}

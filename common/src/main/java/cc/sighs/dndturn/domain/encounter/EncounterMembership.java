package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.time.RoundTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority.*;

final class EncounterMembership {
    private final EncounterAuthority coordinator;

    EncounterMembership(EncounterAuthority owner) { this.coordinator = owner; }

    UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members) {
        Objects.requireNonNull(region);
        return beginCandidate(id, region, members, coordinator.defaultTime);
    }

    UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members,
                               Map<UUID, Integer> movementBudgets, RoundTime time) {
        Objects.requireNonNull(id); Objects.requireNonNull(members);
        Objects.requireNonNull(time); Objects.requireNonNull(region);
        if (!members.containsAll(movementBudgets.keySet()) || movementBudgets.values().stream()
                .anyMatch(value -> value == null || value < 0))
            throw new IllegalArgumentException("invalid initial movement budget");
        if (members.isEmpty() || coordinator.encounters.containsKey(id) || coordinator.closedEncounters.containsKey(id))
            throw new IllegalArgumentException("candidate id/members");
        for (UUID member : members) if (member == null || coordinator.membership.containsKey(member)
            || member.equals(TurnParticipant.environment(id).id())) throw new IllegalStateException("member occupied or reserved");
        Encounter encounter = new Encounter(id, region, time);
        members.stream().sorted().forEach(member -> encounter.members.put(member,
            new Member(member, movementBudgets.getOrDefault(member, encounter.time.ticks()))));
        coordinator.turnScheduler.reroll(encounter);
        coordinator.encounters.put(id, encounter);
        for (UUID member : members) coordinator.membership.put(member, id);
        coordinator.turnScheduler.notifyActorTurn(encounter);
        return id;
    }

    boolean join(UUID encounterId, UUID member) {
        Encounter encounter = coordinator.require(encounterId);
        return join(encounterId, member, encounter.time.ticks());
    }

    boolean join(UUID encounterId, UUID member, int movementBudget) {
        Objects.requireNonNull(member);
        Encounter encounter = coordinator.require(encounterId);
        if (member.equals(encounter.environment.id())) throw new IllegalArgumentException("environment is not an entity member");
        if (coordinator.membership.containsKey(member)) return false;
        long eligibleRound = Math.addExact(encounter.round, 1);
        long nextVersion = Math.addExact(encounter.version, 1);
        long nextStructuralRevision = Math.addExact(encounter.structuralRevision, 1);
        Member joined = new Member(member, movementBudget);
        joined.eligibleRound = eligibleRound;
        coordinator.turnScheduler.applyRoll(joined, coordinator.turnScheduler.sampleRoll());
        encounter.members.put(member, joined);
        coordinator.membership.put(member, encounterId);
        encounter.version = nextVersion;
        encounter.structuralRevision = nextStructuralRevision;
        return true;
    }

    boolean joinSummon(UUID encounterId, UUID member, int movementBudget, UUID step, UUID enemy) {
        Encounter encounter = coordinator.require(encounterId);
        var cause = encounter.operations.pending.get(Objects.requireNonNull(step));
        if (cause == null || cause.kind() != OperationRecord.Kind.ATTACK || encounter.phase != EncounterPhase.ACTIVE
                || !cause.owner().equals(EncounterAuthority.currentId(encounter)) || !enemy.equals(cause.target())
                || !encounter.members.containsKey(enemy) || !isHostile(encounterId, cause.owner(), enemy)
                    && !isHostile(encounterId, enemy, cause.owner()))
            throw new IllegalStateException("summon cause changed");
        var creator = encounter.members.get(cause.owner());
        if (creator.summoner != null) throw new IllegalStateException("nested summon unsupported");
        if (!join(encounterId, member, movementBudget)) return false;
        var added = encounter.members.get(member);
        added.summoner = creator.id;
        added.eligibleRound = encounter.round;
        int index = encounter.cursor + 1;
        while (index < encounter.order.size() - 1) {
            var next = encounter.members.get(encounter.order.get(index));
            if (!creator.id.equals(next.summoner) || member.compareTo(next.id) < 0) break;
            index++;
        }
        encounter.order.add(index, member);
        encounter.hostile.add(new Relation(member, enemy));
        return true;
    }

    boolean leave(UUID encounterId, UUID memberId) {
        Objects.requireNonNull(memberId);
        Encounter encounter = coordinator.require(encounterId);
        if (!encounter.members.containsKey(memberId)) return false;
        Math.addExact(encounter.version, (long) encounter.operations.pending.size() + 1);
        long nextStructuralRevision = Math.addExact(encounter.structuralRevision, 1);
        for (OperationRecord.Snapshot snapshot : encounter.operations.pendingChildrenFirst()) {
            OperationRecord.Snapshot root = encounter.operations.causes.get(encounter.operations.rootOf(snapshot));
            if (!memberId.equals(snapshot.owner()) && !memberId.equals(snapshot.target())
                && (root == null || !memberId.equals(root.target()))) continue;
            int step = encounter.operations.stepResults.getOrDefault(snapshot.operationId(), Map.of()).size();
            boolean unstartedPlan = snapshot.kind() == OperationRecord.Kind.PLAN
                && encounter.operations.causes.values().stream().noneMatch(child -> snapshot.operationId().equals(child.parentId())
                    && child.kind() != OperationRecord.Kind.MOVE);
            coordinator.publish(encounterId, snapshot.operationId(), step,
                unstartedPlan ? OperationRecord.Outcome.INTERRUPTED : OperationRecord.Outcome.UNKNOWN,
                unstartedPlan ? "member left before behavior execution" : "member left before world outcome was confirmed", 0, 0, true);
        }
        int index = encounter.order.indexOf(memberId);
        boolean wasCurrent = index == encounter.cursor && encounter.phase != EncounterPhase.ENVIRONMENT;
        encounter.members.remove(memberId);
        for (Member other : encounter.members.values()) if (memberId.equals(other.summoner)) other.summoner = null;
        coordinator.membership.remove(memberId);
        encounter.structuralRevision = nextStructuralRevision;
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
            encounter.version++;
        } else if (encounter.order.isEmpty() || encounter.cursor >= encounter.order.size() - 1) {
            coordinator.turnScheduler.enterEnvironment(encounter);
            encounter.version++;
        } else {
            encounter.version++;
            if (wasCurrent) coordinator.turnScheduler.beginMemberTurn(encounter, encounter.members.get(encounter.order.get(encounter.cursor)));
        }
        return true;
    }

    void setHostile(UUID encounterId, UUID source, UUID target, boolean hostile) {
        Encounter encounter = coordinator.require(encounterId);
        if (!encounter.members.containsKey(source) || !encounter.members.containsKey(target) || source.equals(target))
            throw new IllegalArgumentException("relation members");
        Relation relation = new Relation(source, target);
        boolean changed = hostile != encounter.hostile.contains(relation);
        if (changed) {
            long nextVersion = Math.addExact(encounter.version, 1);
            if (hostile) encounter.hostile.add(relation);
            else encounter.hostile.remove(relation);
            encounter.version = nextVersion;
        }
    }

    boolean isHostile(UUID encounterId, UUID source, UUID target) {
        return coordinator.require(encounterId).hostile.contains(new Relation(source, target));
    }

    boolean pendingActionDebt(UUID encounterId, UUID actor) {
        var member = coordinator.require(encounterId).members.get(actor);
        if (member == null) throw new IllegalArgumentException("not a member");
        return member.preserveSpentActionOnNextTurn;
    }

    ExitAssessment assessExit(UUID encounterId, UUID actor, double distance,
                                     Map<UUID, ExitPosition> positions) {
        if (!Double.isFinite(distance) || distance <= 0) throw new IllegalArgumentException("exit distance");
        Encounter encounter = coordinator.require(encounterId);
        if (!encounter.members.containsKey(actor) || !actor.equals(EncounterAuthority.currentId(encounter))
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

    UUID beginCandidate(UUID id, EncounterRegion region, Set<UUID> members, RoundTime time) {
        Objects.requireNonNull(time);
        return beginCandidate(id, region, members, Map.of(), time);
    }

    Set<UUID> end(UUID encounterId) {
        Encounter encounter = coordinator.encounters.get(encounterId);
        if (encounter == null) return Set.of();
        Math.addExact(encounter.version, (long) encounter.operations.pending.size() + 1);
        for (UUID operationId : encounter.operations.pendingChildrenFirst().stream().map(OperationRecord.Snapshot::operationId).toList()) {
            int step = encounter.operations.stepResults.getOrDefault(operationId, Map.of()).size();
            coordinator.publish(encounterId, operationId, step, OperationRecord.Outcome.UNKNOWN,
                "encounter ended before world outcome was confirmed", 0, 0, true);
        }
        encounter.phase = EncounterPhase.ENDED;
        encounter.version++;
        coordinator.closedEncounters.put(encounterId, coordinator.view(encounterId));
        coordinator.encounters.remove(encounterId);
        for (Encounter remaining : coordinator.encounters.values())
            if (remaining.causalMergeNeighbors.remove(encounterId))
                remaining.structuralRevision = Math.addExact(remaining.structuralRevision, 1);
        for (UUID member : encounter.members.keySet()) coordinator.membership.remove(member);
        return Set.copyOf(encounter.members.keySet());
    }
}

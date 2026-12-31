package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority.*;

final class CausalAttacks {
    private final EncounterAuthority coordinator;

    CausalAttacks(EncounterAuthority owner) { this.coordinator = owner; }

    boolean beginCausalProjectileAttack(ProjectileOrigin origin, OperationRecord.Snapshot snapshot) {
        Objects.requireNonNull(origin);
        Objects.requireNonNull(snapshot);
        Encounter encounter = coordinator.require(snapshot.encounterId());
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
        encounter.operations.register(snapshot);
        if (encounter.members.containsKey(principal))
            encounter.attackersWithRegisteredAttempt.add(principal);
        encounter.version = nextVersion;
        return true;
    }

    boolean beginIntrusionAttack(OperationRecord.Snapshot snapshot) {
        Objects.requireNonNull(snapshot);
        if (coordinator.closedEncounters.containsKey(snapshot.encounterId())) return false;
        Encounter encounter = coordinator.require(snapshot.encounterId());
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
            ? coordinator.turnScheduler.sampleInitiatives(encounter) : Map.of();
        member.preserveSpentActionOnNextTurn = true;
        boolean activated = encounter.phase == EncounterPhase.CANDIDATE;
        if (encounter.phase == EncounterPhase.CANDIDATE) {
            encounter.hostile.add(new Relation(snapshot.owner(), snapshot.target()));
            coordinator.turnScheduler.activate(encounter, rolls);
        }
        encounter.operations.register(snapshot);
        encounter.attackersWithRegisteredAttempt.add(snapshot.owner());
        encounter.version = nextVersion;
        if (activated) coordinator.turnScheduler.notifyActorTurn(encounter);
        return true;
    }

    void preserveActionOnNextTurn(UUID encounterId, UUID member) {
        Member target = coordinator.require(encounterId).members.get(member);
        if (target != null) target.preserveSpentActionOnNextTurn = true;
    }

    boolean beginCausalItemImpact(ProjectileOrigin origin, OperationRecord.Snapshot snapshot) {
        Objects.requireNonNull(origin); Objects.requireNonNull(snapshot);
        Encounter encounter = coordinator.require(snapshot.encounterId());
        var previous = encounter.operations.causes.get(snapshot.operationId());
        if (previous != null) {
            if (!previous.equals(snapshot)) throw new IllegalStateException("item impact payload conflict");
            return false;
        }
        var launch = encounter.operations.finalResults.get(origin.rootOperationId());
        boolean mobShot = launch != null && !origin.ownerWasPlayer()
                && launch.snapshot().kind() == OperationRecord.Kind.ATTACK
                && encounter.members.containsKey(origin.ownerId()) && launch.snapshot().parentId() != null;
        if (!origin.launchVerified() || launch == null || launch.outcome() != OperationRecord.Outcome.COMPLETED
                && !(mobShot && launch.outcome() == OperationRecord.Outcome.PARTIAL)
            || !mobShot && launch.snapshot().kind() != OperationRecord.Kind.USE_ITEM
            || !Objects.equals(origin.ownerId(),launch.snapshot().owner())
            || !Objects.equals(snapshot.owner(),origin.ownerId())
            || !Objects.equals(snapshot.source(),origin.projectileId())
            || !Objects.equals(snapshot.parentId(),origin.rootOperationId())
            || snapshot.kind() != OperationRecord.Kind.ENVIRONMENT
            || snapshot.encounterVersion() != encounter.version
            || encounter.phase != EncounterPhase.ENVIRONMENT || encounter.authorizedEnvironmentStep == null
            || !encounter.operations.pending.isEmpty()) return false;
        UUID root = encounter.operations.rootOf(launch.snapshot());
        if (root == null || encounter.operations.childrenByRoot.getOrDefault(root,0)>=64) return false;
        long nextVersion = Math.addExact(encounter.version,1);
        encounter.operations.register(snapshot);
        encounter.operations.childrenByRoot.merge(root,1,Integer::sum);
        encounter.version=nextVersion;
        return true;
    }

    OperationRecord.Result rejectCausalProjectileEffect(UUID encounterId, UUID operationId,
                                                                UUID ownerId, UUID projectileId,
                                                                UUID targetId, long serverTick,
                                                                String reason) {
        return recordCausalProjectileContact(encounterId, operationId, ownerId, projectileId, targetId, serverTick,
            OperationRecord.Outcome.REJECTED, reason);
    }

    OperationRecord.Result recordCausalProjectileContact(UUID encounterId, UUID operationId,
            UUID ownerId, UUID projectileId, UUID targetId, long serverTick, OperationRecord.Outcome outcome, String reason) {
        if (outcome != OperationRecord.Outcome.COMPLETED && outcome != OperationRecord.Outcome.REJECTED)
            throw new IllegalArgumentException("contact outcome");
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(ownerId);
        Objects.requireNonNull(projectileId);
        Objects.requireNonNull(reason);
        if (reason.isBlank()) throw new IllegalArgumentException("empty rejection reason");
        Encounter encounter = coordinator.require(encounterId);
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
            null, null, OperationRecord.Kind.ENVIRONMENT, coordinator.observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            outcome, reason, 0, 0, nextVersion, true);
        encounter.operations.recordTerminal(result);
        encounter.version = nextVersion;
        return result;
    }
}

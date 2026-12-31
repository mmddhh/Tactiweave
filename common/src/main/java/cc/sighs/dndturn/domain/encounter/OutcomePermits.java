package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority.*;

final class OutcomePermits {
    private final EncounterAuthority coordinator;

    OutcomePermits(EncounterAuthority owner) { this.coordinator = owner; }

    int revokeRestoredPermits(UUID encounterId) {
        Encounter encounter = coordinator.require(encounterId);
        int count = encounter.permits.size();
        if (count > 0) {
            encounter.version = Math.addExact(encounter.version, 1);
            encounter.permits.clear();
        }
        return count;
    }

    void issueOutcomePermit(OutcomePermit permit) {
        Objects.requireNonNull(permit);
        UUID canonicalId = coordinator.canonicalEncounterId(permit.encounterId());
        Encounter encounter = coordinator.require(canonicalId);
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
        if (!encounter.members.keySet().containsAll(permit.targets()))
            throw new IllegalArgumentException("permit target is not a member");
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.permits.put(permit.id(), new PermitState(permit));
        encounter.version = nextVersion;
    }

    boolean revokeEffectPermit(UUID encounterId, UUID permitId) {
        Encounter encounter = coordinator.require(coordinator.canonicalEncounterId(encounterId));
        if (!encounter.permits.containsKey(permitId)) return false;
        long nextVersion = Math.addExact(encounter.version, 1);
        encounter.permits.remove(permitId);
        encounter.version = nextVersion;
        return true;
    }

    static boolean authorizes(Encounter encounter, OperationRecord.Snapshot snapshot,
                              OperationRecord.Snapshot parent, UUID permitId) {
        PermitState permit = encounter.permits.get(permitId);
        return parent != null && permit != null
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
                && encounter.members.containsKey(snapshot.target());
    }

    static void consume(Encounter encounter, UUID permitId) {
        encounter.permits.get(permitId).used++;
    }
}

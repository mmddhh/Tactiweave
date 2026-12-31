package cc.sighs.dndturn.domain.encounter;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority.*;

final class EncounterRecovery {
    private final EncounterAuthority coordinator;

    EncounterRecovery(EncounterAuthority owner) { this.coordinator = owner; }

    int failRestoredWork(UUID encounterId, long serverTick, String reason) {
        Objects.requireNonNull(reason);
        Encounter encounter = coordinator.require(encounterId);
        int count = 0;
        for (UUID operationId : encounter.operations.pendingChildrenFirst().stream().map(OperationRecord.Snapshot::operationId).toList()) {
            int step = encounter.operations.stepResults.getOrDefault(operationId, Map.of()).size();
            coordinator.publish(encounterId, operationId, step, OperationRecord.Outcome.UNKNOWN,
                reason, 0, 0, true);
            count++;
        }
        if (encounter.authorizedEnvironmentStep != null) {
            coordinator.turnScheduler.failEnvironmentStep(encounterId, encounter.authorizedEnvironmentStep, serverTick, reason);
            count++;
        }
        return count;
    }

    OperationRecord.Result recordRestoredUnknown(UUID encounterId, UUID operationId,
                                                        UUID ownerId, UUID sourceId, UUID targetId,
                                                        long serverTick, String reason) {
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(ownerId);
        Objects.requireNonNull(sourceId);
        Objects.requireNonNull(reason);
        Encounter encounter = coordinator.require(coordinator.canonicalEncounterId(encounterId));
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
            null, null, OperationRecord.Kind.ATTACK, coordinator.observationEpoch);
        OperationRecord.Result result = new OperationRecord.Result(snapshot, 0,
            OperationRecord.Outcome.UNKNOWN, reason, 0, 0, nextVersion, true);
        encounter.operations.recordTerminal(result);
        encounter.version = nextVersion;
        return result;
    }
}

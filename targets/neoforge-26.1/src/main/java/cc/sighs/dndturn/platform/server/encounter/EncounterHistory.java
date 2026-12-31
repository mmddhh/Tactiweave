package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.server.control.ExitAuthorizations;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import cc.sighs.dndturn.platform.server.encounter.EncounterLifecycleCoordinator.*;

final class EncounterHistory {
    private final EncounterLifecycleCoordinator coordinator;

    EncounterHistory(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    EncounterAuthority.ResultPage results(UUID encounterId, int fromIndex, int limit) {
        coordinator.requireThread();
        return coordinator.engine.resultPage(encounterId, fromIndex, limit);
    }

    OperationRecord.Result completedRetry(ServerPlayer player, UUID requestedEncounter,
                                                  UUID operationId, OperationRecord.Kind kind,
                                                  long expectedVersion, UUID targetId) {
        coordinator.requireThread();
        Objects.requireNonNull(requestedEncounter);
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(kind);
        OperationRecord.Result result = coordinator.engine.resultFor(requestedEncounter, operationId);
        if (result == null) return null;
        OperationRecord.Snapshot snapshot = result.snapshot();
        if (snapshot.kind() != kind || !snapshot.owner().equals(player.getUUID())
            || !snapshot.encounterId().equals(requestedEncounter)
            || !Objects.equals(snapshot.target(), targetId)
            || snapshot.encounterVersion() != expectedVersion)
            throw new IllegalStateException("operation ID payload conflict");
        return result;
    }

    void expireHistory() {
        coordinator.requireThread();
        long retention = coordinator.config.historyRetentionTicks();
        Set<UUID> referenced = new HashSet<>();
        for (StartRequestReceipt receipt : coordinator.encounterOpening.startReceipts.values()) referenced.add(receipt.encounterId());
        for (ExitRequestReceipt receipt : coordinator.encounterDepartures.exitReceipts.values()) referenced.add(receipt.encounterId());
        for (ExitAuthorizations.Grant grant : coordinator.encounterDepartures.exitAuthorizations.snapshot()) referenced.add(grant.encounter());
        for (var origin : coordinator.projectiles.origins().values())
            if (origin.sourceEncounterId() != null) referenced.add(origin.sourceEncounterId());
        for (var pending : coordinator.projectiles.pendingSnapshot().values())
            if (pending.sourceEncounterId() != null) referenced.add(pending.sourceEncounterId());
        for (var quarantined : coordinator.projectiles.quarantines().values()) referenced.add(quarantined.encounterId());
        for (UUID id : coordinator.engine.encounterIds()) referenced.add(id);
        Set<UUID> removed = coordinator.engine.expireClosedHistory(coordinator.host.clock(), retention, referenced);
        if (!removed.isEmpty()) {
            coordinator.encounterOpening.startReceipts.values().removeIf(receipt -> removed.contains(receipt.encounterId()));
            coordinator.encounterDepartures.exitReceipts.values().removeIf(receipt -> removed.contains(receipt.encounterId()));
            DebugDiagnostics.log("HISTORY_EXPIRED", () -> "encounters=" + removed.size());
            coordinator.persistence.changed();
        }
        int actorRemoved = coordinator.actorStates.expireHistory(coordinator.host.clock(), retention);
        if (actorRemoved > 0)
            DebugDiagnostics.log("ACTOR_HISTORY_EXPIRED", () -> "records=" + actorRemoved);
        coordinator.projectiles.expireOrigins(retention);
    }
}

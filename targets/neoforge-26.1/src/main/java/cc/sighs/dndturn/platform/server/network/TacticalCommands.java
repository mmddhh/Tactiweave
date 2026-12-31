package cc.sighs.dndturn.platform.server.network;

import cc.sighs.dndturn.domain.encounter.StartDisposition;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import static cc.sighs.dndturn.platform.network.EncounterProtocol.*;
import static cc.sighs.dndturn.platform.server.network.EncounterSender.*;

public final class TacticalCommands {
    private TacticalCommands() {}

    public static void handleIntent(ServerPlayer player, CombatIntent intent) {
        DebugDiagnostics.log("CONTROL_REQUEST", () -> "actor=" + player.getUUID() + " request=" + intent);
        EncounterRuntime service = ServerRuntime.encounters(player.level().getServer());
        try {
            if (intent.kind() == IntentKind.START) {
                if (intent.targetId() != null || intent.encounterId() != null || intent.expectedVersion() != 0
                    || intent.generation() != null && !service.matchesGeneration(intent.generation()))
                    throw new IllegalStateException("invalid START payload or epoch");
                var start = service.lifecycle().requestStart(player, intent.operationId());
                if (start.status() != StartDisposition.STARTED) {
                    sendIntentStatus(player, new IntentStatus(service.generation(), null,
                        intent.operationId(), intent.kind(), start.status() == StartDisposition.WAITING,
                        start.reason(), false, -1, 0, 0, start.status()));
                    return;
                }
                var state = start.state();
                sendIntentStatus(player, new IntentStatus(service.generation(), state.id(),
                    intent.operationId(), intent.kind(), true, "started"));
                return;
            }
            if (intent.generation() == null || !service.matchesGeneration(intent.generation())
                || intent.encounterId() == null)
                throw new IllegalStateException("combat session is no longer active");
            if (intent.kind() == IntentKind.EXIT) {
                if (intent.targetId() != null)
                    throw new IllegalStateException("EXIT does not accept a target");
                if (service.lifecycle().completedExitRetry(player, intent.encounterId(),
                    intent.operationId(), intent.expectedVersion())) {
                    sendIntentStatus(player, new IntentStatus(service.generation(), intent.encounterId(),
                        intent.operationId(), intent.kind(), true, "combat exited", true,
                        OperationRecord.Outcome.COMPLETED.code(), 0, 0));
                    return;
                }
            }
            service.lifecycle().rejectExitIdReuse(intent.operationId());
            OperationRecord.Kind retryKind = switch (intent.kind()) {
                case END_TURN -> OperationRecord.Kind.END_TURN;
                case DASH -> OperationRecord.Kind.DASH;
                case DODGE -> OperationRecord.Kind.DODGE;
                case DISENGAGE -> OperationRecord.Kind.DISENGAGE;
                default -> null;
            };
            if (retryKind != null) {
                var completed = service.lifecycle().completedRetry(player, intent.encounterId(), intent.operationId(),
                    retryKind, intent.expectedVersion(), intent.targetId());
                if (completed != null) {
                    service.lifecycle().resyncMember(player, intent.encounterId());
                    sendIntentStatus(player, new IntentStatus(service.generation(), intent.encounterId(),
                        intent.operationId(), intent.kind(), true,
                        completed.reason(), true, completed.outcome().code(),
                        completed.actualMovementTicks(), completed.actualDamage()));
                    return;
                }
            }
            if (!intent.encounterId().equals(service.encounterOf(player.getUUID())))
                throw new IllegalStateException("combat session is no longer active");
            switch (intent.kind()) {
                case EXIT -> {
                    service.lifecycle().exitEncounter(player, intent.encounterId(), intent.operationId(),
                        intent.expectedVersion());
                }
                case END_TURN -> service.combat().endTurn(intent.encounterId(), player, intent.operationId(),
                    intent.expectedVersion());
                case DASH -> {
                    if (intent.targetId() != null) throw new IllegalStateException("DASH does not accept a target");
                    service.combat().dash(player, intent.operationId(), intent.expectedVersion());
                }
                case DODGE, DISENGAGE -> {
                    if (intent.targetId() != null) throw new IllegalStateException(intent.kind() + " does not accept a target");
                    OperationRecord.Kind kind = intent.kind() == IntentKind.DODGE
                        ? OperationRecord.Kind.DODGE : OperationRecord.Kind.DISENGAGE;
                    service.combat().defensiveAction(player, intent.operationId(),
                        intent.expectedVersion(), kind);
                }
                default -> throw new IllegalStateException("unsupported combat intent");
            }
            sendIntentStatus(player, new IntentStatus(service.generation(), intent.encounterId(),
                intent.operationId(), intent.kind(), true, "accepted"));
        } catch (RuntimeException error) {
            service.lifecycle().resyncMember(player, intent.encounterId());
            sendIntentStatus(player, IntentStatus.rejected(service.generation(), intent.encounterId(),
                intent.operationId(), intent.kind(), error));
            player.sendOverlayMessage(Component.literal("DNDTurn: " + error.getMessage()));
        }
    }
}

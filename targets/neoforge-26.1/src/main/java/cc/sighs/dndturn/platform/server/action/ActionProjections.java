package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

final class ActionProjections {
    private final ActionExecutionCoordinator coordinator;

    ActionProjections(ActionExecutionCoordinator owner) { this.coordinator = owner; }

    long sequence;

    void send(LivingEntity player, OperationRecord.Snapshot root, GridCell point, boolean running, String reason) {
        send(player, root.encounterId(), root.operationId(), point, running, reason);
    }

    void send(LivingEntity player, UUID encounter, UUID operation, GridCell point, boolean running, String reason) {
        if (!(player instanceof ServerPlayer recipient) || !NetworkRegistry.hasChannel(recipient.connection, ActionProtocol.Projection.TYPE.id())) return;
        var result = running ? null : coordinator.engine.resultFor(encounter, operation);
        var message = result != null && result.snapshot().kind() == OperationRecord.Kind.PLAN
            ? ActionProtocol.Projection.terminal(coordinator.generation, ++sequence, result)
            : new ActionProtocol.Projection(coordinator.generation, encounter, operation, ++sequence, point, running, reason,
                running ? null : OperationRecord.Outcome.REJECTED, coordinator.engine.encounterIds().contains(encounter)
                        ? coordinator.engine.stateView(encounter).version() : 0, null,
                running ? cc.sighs.dndturn.domain.encounter.operation.ActionFailure.Details.NONE
                        : cc.sighs.dndturn.domain.encounter.operation.ActionFailure.Details.REJECTED, java.util.List.of(), 0);
        var execution = coordinator.executions.get(player.getUUID());
        if (running && execution != null && execution.root.operationId().equals(operation) && execution.routeStart != null)
            message = new ActionProtocol.Projection(message.generation(), message.encounter(), message.operation(), message.sequence(),
                message.waypoint(), true, message.reason(), null, message.version(), null, message.failure(), execution.preciseRoute, execution.cursor);
        PacketDistributor.sendToPlayer(recipient, message);
    }

    void resync(LivingEntity body, UUID encounter) {
        if (body instanceof ServerPlayer player) coordinator.admission.resyncMember(player, encounter);
    }
}

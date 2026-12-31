package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.platform.server.control.ExitAuthorizations;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.dndturn.platform.server.encounter.EncounterLifecycleCoordinator.*;

final class EncounterDepartures {
    private final EncounterLifecycleCoordinator coordinator;

    EncounterDepartures(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, ExitRequestReceipt> exitReceipts = new HashMap<>();

    final ExitAuthorizations exitAuthorizations = new ExitAuthorizations();

    boolean completedExitRetry(ServerPlayer player, UUID encounterId,
                                               UUID operationId, long expectedVersion) {
        coordinator.requireThread();
        Objects.requireNonNull(player);
        Objects.requireNonNull(encounterId);
        Objects.requireNonNull(operationId);
        ExitRequestReceipt receipt = exitReceipts.get(operationId);
        if (receipt == null) return false;
        if (!receipt.owner().equals(player.getUUID())
            || !receipt.encounterId().equals(encounterId)
            || receipt.expectedVersion() != expectedVersion)
            throw new IllegalStateException("operation ID payload conflict");
        return true;
    }

    void rejectExitIdReuse(UUID operationId) {
        coordinator.requireThread();
        if (exitReceipts.containsKey(operationId))
            throw new IllegalStateException("operation ID payload conflict");
    }

    void exitEncounter(ServerPlayer player, UUID encounterId, UUID operationId,
                              long expectedVersion) {
        coordinator.requireThread();
        if (completedExitRetry(player, encounterId, operationId, expectedVersion)) return;
        if (!encounterId.equals(coordinator.engine.encounterOf(player.getUUID()))
)
            throw new IllegalStateException("combat session is no longer active");
        if (coordinator.engine.stateView(encounterId).version() != expectedVersion)
            throw ActionFailure.staleEncounter();
        var assessment = assessExit(player, encounterId);
        if (!assessment.allowed()) {
            String reason = switch (assessment.code()) {
                case EXIT_NOT_TURN -> "只能在自己的回合逃跑";
                case EXIT_BUSY -> "行动或反应仍在执行，请结束后重试";
                case EXIT_TOO_CLOSE -> String.format(java.util.Locale.ROOT,
                    "最近敌人距离 %.2f 格，逃跑需要至少 %.2f 格", assessment.nearestEnemyDistance(), assessment.requiredDistance());
                default -> "无法确认敌人当前位置，请稍后重试";
            };
            throw new ActionFailure(assessment.code(), ActionFailure.Retry.REFRESH_AND_REPROPOSE, reason);
        }
        if (coordinator.encounterOpening.startReceipts.containsKey(operationId)
            || coordinator.engine.resultFor(encounterId, operationId) != null
            || coordinator.engine.pendingOperation(encounterId, operationId) != null)
            throw new IllegalStateException("operation ID payload conflict");
        boolean otherPlayer = coordinator.engine.stateView(encounterId).members().keySet().stream()
            .anyMatch(id -> !id.equals(player.getUUID()) && coordinator.server.getPlayerList().getPlayer(id) != null);
        if (otherPlayer) leave(player.getUUID());
        else coordinator.encounterCleanup.stop(encounterId);
        exitReceipts.put(operationId,
            new ExitRequestReceipt(player.getUUID(), encounterId, expectedVersion));
        if (coordinator.engine.encounterIds().contains(encounterId))
            exitAuthorizations.grant(player, encounterId, operationId, expectedVersion);
        coordinator.host.syncBodyStateTransitions();
    }

    EncounterAuthority.ExitAssessment assessExit(ServerPlayer player, UUID encounterId) {
        coordinator.requireThread();
        var state = coordinator.engine.stateView(encounterId);
        Map<UUID, EncounterAuthority.ExitPosition> positions = new HashMap<>();
        for (UUID member : state.members().keySet()) {
            if (!member.equals(player.getUUID()) && !coordinator.engine.isHostile(encounterId, member, player.getUUID())
                && !coordinator.engine.isHostile(encounterId, player.getUUID(), member)) continue;
            Entity entity = coordinator.resolve(member);
            if (entity != null && !entity.isRemoved() && entity.level() == player.level()
                && state.region().dimension().equals(entity.level().dimension().identifier().toString()))
                positions.put(member, new EncounterAuthority.ExitPosition(entity.isAlive(), entity.getX(), entity.getZ()));
        }
        var result = coordinator.engine.assessExit(encounterId, player.getUUID(), coordinator.settingsFor(encounterId).escapeDistance(), positions);
        if (result.allowed() && coordinator.host.actionRunning(player.getUUID()))
            return new EncounterAuthority.ExitAssessment(ActionFailure.Code.EXIT_BUSY,
                result.nearestEnemyDistance(), result.requiredDistance());
        return result;
    }

    boolean exitedRegion(Entity entity, UUID encounterId) {
        return entity instanceof ServerPlayer && coordinator.engine.encounterOf(entity.getUUID()) == null
            && exitAuthorizations.permits(entity, encounterId);
    }

    void leave(UUID entityId) {
        coordinator.requireThread();
        if (coordinator.host.closing()) return;
        exitAuthorizations.revoke(entityId);
        if (coordinator.worldOutcomeDepth > 0) {
            if (coordinator.engine.encounterOf(entityId) != null) coordinator.departuresDuringWorldOutcome.add(entityId);
            return;
        }
        UUID encounterId = coordinator.engine.encounterOf(entityId);
        if (encounterId == null) return;
        coordinator.host.cancelAction(entityId, "member left");
        coordinator.projections.leave(entityId);
        coordinator.movement.finishPlanMovement(entityId);
        ServerPlayer departingPlayer = coordinator.server.getPlayerList().getPlayer(entityId);
        coordinator.movement.finishMember(entityId, "member left after observed movement");
        if(coordinator.host.active() && coordinator.resolve(entityId) instanceof LivingEntity living) coordinator.vanillaEffects.release(living);
        else coordinator.vanillaEffects.forget(entityId);
        coordinator.engine.leave(encounterId, entityId);
        coordinator.actorStates.content().leave(encounterId, entityId);
        coordinator.projectiles.revokeEndedProjectileDomains();
        coordinator.movement.forgetForce(entityId);
        EncounterAuthority.View closed = coordinator.engine.closedView(encounterId);
        if (closed != null) {
            coordinator.world.unbind(encounterId);
            coordinator.capturedSettings.remove(encounterId);
            coordinator.turnStartedAt.remove(encounterId);

                    coordinator.mergeMigration.discardMergesContaining(encounterId);
            coordinator.mergeMigration.mergeFailures.remove(encounterId);
            coordinator.damageResolution.forget(encounterId);
            coordinator.world.scheduledTicks().releaseEncounter(encounterId);
            if (departingPlayer != null) coordinator.projections.clear(departingPlayer, encounterId, closed.version());
            for (UUID member : closed.members().keySet()) coordinator.clear(member, encounterId, closed.version());
        } else {
            StateView state = coordinator.engine.stateView(encounterId);
            coordinator.clear(entityId, encounterId, state.version());
            coordinator.sync(state);
        }
        endIfNoPlayersRemain(encounterId);
        coordinator.host.syncBodyStateTransitions();
    }

    ExitAuthorizations exitAuthorizations() { return exitAuthorizations; }

    Map<UUID, CombatPersistenceEnvelope.ExitReceipt> exitReceipts() {
        Map<UUID, CombatPersistenceEnvelope.ExitReceipt> exits = new HashMap<>();
        exitReceipts.forEach((id, value) -> exits.put(id,
            new CombatPersistenceEnvelope.ExitReceipt(value.owner(), value.encounterId(),
                value.expectedVersion())));
        return Map.copyOf(exits);
    }

    private void endIfNoPlayersRemain(UUID encounterId) {
        if (!coordinator.engine.encounterIds().contains(encounterId)) return;
        for (UUID member : coordinator.engine.stateView(encounterId).members().keySet()) {
            if (coordinator.server.getPlayerList().getPlayer(member) != null) return;
        }
        coordinator.encounterCleanup.stop(encounterId);
    }
}

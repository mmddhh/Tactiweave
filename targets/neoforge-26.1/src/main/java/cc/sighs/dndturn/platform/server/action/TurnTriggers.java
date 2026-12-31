package cc.sighs.dndturn.platform.server.action;

import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.actor.TriggeredAbilityInvocation;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;

final class TurnTriggers {
    private final CombatActionExecution coordinator;

    TurnTriggers(CombatActionExecution owner) { this.coordinator = owner; }

    void settleTurnStart(UUID encounter) {
        if (coordinator.engine.hasPendingOperations(encounter)) return;
        var state = coordinator.engine.stateView(encounter);
        UUID owner = state.current();
        if (state.phase() == EncounterPhase.ENVIRONMENT || owner == null
                || !(coordinator.host.resolve(owner) instanceof LivingEntity actor) || !actor.isAlive()) return;
        if (!coordinator.actorStates.pendingTurnStart(owner)) {
            if (coordinator.actorStates.incapacitated(owner)) coordinator.turnCommands.endCurrentTurn(encounter, UUID.randomUUID(), state.version());
            return;
        }
        var timing = TriggeredAbilityInvocation.Timing.OWNER_TURN_START;
        var id = new EncounterAuthority.TurnBoundary(encounter, state.round(), owner).operation();
        var snapshot = coordinator.host.operationSnapshot(id, null, encounter, owner, owner, null, coordinator.host.clock(),
                state.version(), cc.sighs.dndturn.platform.spatial.MinecraftCoordinates.cell(actor.blockPosition()), null, OperationRecord.Kind.TURN_START);
        if (!coordinator.engine.beginOperation(snapshot)) return;
        coordinator.outcomes.enterOutcome();
        try {
            int cursor = coordinator.engine.resultCursor(encounter);
            coordinator.triggers.drain(coordinator.actorStates.context(actor), snapshot, timing);
            var children = coordinator.engine.childOutcome(snapshot, cursor, OperationRecord.Outcome.COMPLETED);
            coordinator.engine.publish(encounter, id, 0, children.outcome(), "turn start settled", 0, children.damage(), true);
        } catch (RuntimeException failure) {
            if (coordinator.engine.pendingOperation(encounter, id) != null)
                coordinator.engine.publish(encounter, id, 0, OperationRecord.Outcome.UNKNOWN, "turn start interrupted", 0, 0, true);
            throw failure;
        } finally {
            coordinator.outcomes.exitOutcome();
            if (coordinator.outcomes.outcomeDepth() == 0) coordinator.outcomes.flushWorldOutcome();
            if (coordinator.engine.encounterIds().contains(encounter)) coordinator.host.sync(coordinator.engine.stateView(encounter));
        }
    }

    void drainImmediateTriggers(LiveActorContext actor, UUID encounter, UUID parent) {
        coordinator.requireThread();
        var operation = coordinator.engine.pendingOperation(encounter, parent);
        if (operation != null) coordinator.triggers.drain(actor, operation,
                TriggeredAbilityInvocation.Timing.IMMEDIATE);
    }

    OperationRecord.Result periodicPoison(LiveActorContext victim, UUID parent) {
        var cause = coordinator.engine.pendingOperation(coordinator.engine.encounterOf(victim.id()), parent);
        if (cause == null || cause.kind() != OperationRecord.Kind.TRIGGERED || !cause.owner().equals(victim.id())
                || !cause.intent().behaviorId().equals("dndturn:arrow_condition_tick"))
            throw new IllegalStateException("missing poison interval");
        return coordinator.damageExecution.damagePlan(victim, victim.id(), UUID.randomUUID(), parent, ArrowConditions.POISON_DAMAGE, false);
    }
}

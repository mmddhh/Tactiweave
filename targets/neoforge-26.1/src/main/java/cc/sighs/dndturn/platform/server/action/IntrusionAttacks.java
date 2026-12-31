package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.encounter.StateView;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.damage.DamageReceivers;
import cc.sighs.dndturn.platform.server.damage.MeleeAdapters;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;

final class IntrusionAttacks {
    private final CombatActionExecution coordinator;

    IntrusionAttacks(CombatActionExecution owner) { this.coordinator = owner; }

    OperationRecord.Result intrusionAttack(LiveActorContext context, UUID target, UUID operation,
                                           java.util.function.Consumer<OperationRecord.Result> complete) {
        context.verifyCurrent();
        LivingEntity actor = context.body();
        coordinator.outcomes.enterOutcome();
        try {
            var result = coordinator.attackExecution.attack(actor, target, operation,
                coordinator.engine.stateView(coordinator.engine.encounterOf(actor.getUUID())).version(), null, true);
            complete.accept(result);
            return result;
        } finally {
            coordinator.outcomes.exitOutcome();
            if (coordinator.outcomes.outcomeDepth() == 0) coordinator.outcomes.flushWorldOutcome();
        }
    }

    boolean interceptMeleeIntrusion(LivingEntity target, DamageSource source) {
        coordinator.requireThread();
        if (!(source.getEntity() instanceof LivingEntity attacker) || source.getDirectEntity() != attacker
            || attacker == target || attacker.isDeadOrDying() || target.isDeadOrDying()
            || attacker.level() != target.level() || coordinator.host.resolve(attacker.getUUID()) != attacker
            || coordinator.host.resolve(target.getUUID()) != target
            || attacker instanceof ServerPlayer && target instanceof ServerPlayer) return false;
        UUID encounterId = coordinator.engine.encounterOf(target.getUUID());
        if (encounterId == null || coordinator.engine.encounterOf(attacker.getUUID()) != null) return false;
        StateView state = coordinator.engine.stateView(encounterId);
        if ((state.phase() != EncounterPhase.CANDIDATE && state.phase() != EncounterPhase.ACTIVE)
            || coordinator.engine.hasPendingOperations(encounterId)) return false;
        if (!AttackExecution.inMeleeReach(attacker, target) || MeleeAdapters.server().attacker(attacker) == null
            || DamageReceivers.server().find(target) == null) return false;
        if (!coordinator.host.admitIntruder(attacker.getUUID(), target.getUUID())) return false;
        UUID operation = UUID.randomUUID();
        intrusionAttack(coordinator.actorStates.context(attacker), target.getUUID(), operation, result -> {});
        return true;
    }
}

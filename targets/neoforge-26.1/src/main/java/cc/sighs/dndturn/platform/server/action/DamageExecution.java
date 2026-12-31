package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.platform.server.damage.SurvivalRules;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.operation.CausalEvent;
import cc.sighs.dndturn.domain.encounter.operation.Intervention;
import cc.sighs.dndturn.platform.server.damage.BodyTargets;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.domain.resolution.RuleResolver;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.damage.DamageReceivers;
import cc.sighs.dndturn.platform.server.damage.TacticalDamageContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

final class DamageExecution {
    private final CombatActionExecution coordinator;

    DamageExecution(CombatActionExecution owner) { this.coordinator = owner; }

    DamageTrace.DamageEvidence damageEvidence(Entity actor, StateView state,
            DamageTrace.Stage stage, TacticalDamageContext.HurtObservation observed,
            List<DamageTrace.EquipmentChange> changes) {
        return DamageResolution.damageEvidence(actor, state, stage, observed, changes,
            coordinator.host.origin(actor.getUUID()), coordinator.host.knockback(state.id()));
    }

    boolean cancelDamageAttempt(LivingEntity target, net.minecraft.world.damagesource.DamageSource source,
                                       float amount, UUID operationId) {
        coordinator.requireThread();
        UUID encounter = coordinator.engine.encounterOf(target.getUUID());
        if (encounter == null || operationId == null) return false;
        var operation = coordinator.engine.pendingOperation(encounter, operationId);
        if (operation == null || !target.getUUID().equals(operation.target())) return false;
        UUID eventId = UUID.nameUUIDFromBytes(("damage-attempt:" + operationId + ":" + target.getUUID())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var event = new CausalEvent(eventId, operationId,
                coordinator.engine.operationRoot(encounter, operationId), encounter, coordinator.engine.stateView(encounter).version(),
                operation.owner(), target.getUUID(), CausalEvent.Phase.ATTEMPT,
                new CausalEvent.Damage(amount,
                        source.is(net.minecraft.tags.DamageTypeTags.IS_PROJECTILE),
                        source.getDirectEntity() == null ? null : source.getDirectEntity().getUUID()));
        var actor = coordinator.actorStates.context(target);
        coordinator.actorStates.damageAttempt(actor, event);
        var decision = coordinator.triggers.drainAttempt(actor, operation, event);
        actor.verifyCurrent();
        if (!operation.equals(coordinator.engine.pendingOperation(encounter, operationId)))
            throw new IllegalStateException("damage operation invalidated by reaction");
        return decision.disposition() == Intervention.Disposition.CANCEL;
    }

    Entity damageBody(LivingEntity actor, UUID operationId) {
        coordinator.requireThread();
        var encounter = coordinator.engine.encounterOf(actor.getUUID());
        if (encounter == null || operationId == null) return actor;
        var operation = coordinator.engine.pendingOperation(encounter, operationId);
        if (operation == null || !actor.getUUID().equals(operation.target())) return actor;
        var intent = coordinator.engine.operationIntent(encounter, operationId);
        if (intent == null || intent.target().facet() == null) return actor;
        if (!actor.getUUID().equals(intent.target().entity())) throw new IllegalStateException("facet actor differs from damage target");
        var hit = BodyTargets.resolve(actor, intent.target().facet());
        if (DamageReceivers.server().find(hit) == null) throw new IllegalStateException("facet receiver unsupported");
        return hit.body();
    }

    OperationRecord.Result damagePlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
                                             MobAction action, boolean advantage) {
        coordinator.requireThread();
        context.verifyCurrent();
        var actor = context.body();
        var level = context.level();
        UUID encounter = coordinator.engine.encounterOf(context.id());
        if (encounter == null || !(level.getEntity(target) instanceof LivingEntity living) || !living.isAlive()
                || DamageReceivers.server().find(living) == null)
            throw new IllegalStateException("damage source or target unavailable");
        var cause = coordinator.engine.pendingOperation(encounter, parent);
        StateView state = coordinator.engine.stateView(encounter);
        boolean exposure = cause != null && state.phase() == EncounterPhase.ENVIRONMENT
                && (cause.kind() == OperationRecord.Kind.ATTACK && target.equals(cause.target())
                    && action == ArrowConditions.WATER_COLD
                    && level.getEntity(cause.source()) instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball
                || cause.kind() == OperationRecord.Kind.ENVIRONMENT && cause.parentId() != null
                    && (action == ArrowConditions.WATER_COLD || action == ArrowConditions.WATER_ACID)
                    && level.getEntity(cause.source()) instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion);
        boolean reflected = actor instanceof ServerPlayer && !(living instanceof ServerPlayer)
                && cause != null && state.phase() == EncounterPhase.ENVIRONMENT
                && cause.kind() == OperationRecord.Kind.ENVIRONMENT && cause.parentId() != null
                && level.getEntity(cause.source()) instanceof net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball ball
                && ball.getOwner() == actor && level.getEntity(cause.owner()) instanceof LivingEntity launcher
                && cc.sighs.dndturn.platform.server.runtime.ServerRuntime.encounters(level.getServer()).projectiles()
                    .confirmedReturn(ball, encounter, launcher, action);
        if (cause == null || !cause.owner().equals(context.id()) && !reflected
                || actor instanceof ServerPlayer && action != ArrowConditions.POISON_DAMAGE && !reflected && (!exposure || living instanceof ServerPlayer)
                || !state.members().containsKey(target)
                || actor == living && action != ArrowConditions.POISON_DAMAGE
                    && (cause.kind() != OperationRecord.Kind.TRIGGERED || action.activation() != MobAction.Activation.FOLLOW_UP
                        || cause.intent().target().kind() != cc.sighs.dndturn.domain.action.ActionIntent.TargetKind.SELF)
                || state.phase() != EncounterPhase.ACTIVE && !exposure && !(state.phase() == EncounterPhase.ENVIRONMENT
                    && cause.kind() == OperationRecord.Kind.ENVIRONMENT && cause.parentId() != null
                    && !cause.owner().equals(cause.source()))
                || action.damage().isEmpty() && action.saveAbility() == null)
            throw new IllegalStateException("missing damage cause or target");
        var source = level.damageSources().source(TacticalDamageContext.DAMAGE_TYPE, actor);
        var defense = coordinator.actorStates.snapshots().defense(living);
        int ac = coordinator.attackExecution.armorClass(living, defense);
        int reduction = RuleResolver.reduction(defense);
        boolean attack = action.kind() == MobAction.Kind.ATTACK;
        var mode = CombatRules.mode(attack && advantage, attack && (state.members().get(target).dodging() || coordinator.actorStates.frightened(actor)
                || action.longRange() > 0 && actor.distanceTo(living) > action.range()));
        UUID permit = UUID.randomUUID();
        coordinator.engine.issueOutcomePermit(new EncounterAuthority.OutcomePermit(permit, encounter, parent,
                context.id(), Set.of(target), Set.of(state.phase()), 1, state.round()));
        try {
            var snapshot = coordinator.host.operationSnapshot(operation, parent, encounter, cause.owner(), context.id(),
                    target, coordinator.host.clock(), coordinator.engine.stateView(encounter).version(),
                    new GridCell(actor.getBlockX(), actor.getBlockY(), actor.getBlockZ()),
                    new GridCell(living.getBlockX(), living.getBlockY(), living.getBlockZ()), OperationRecord.Kind.DAMAGE);
            if (!coordinator.engine.beginOperation(snapshot, permit)) throw new IllegalStateException("damage permit rejected");
        } finally {
            coordinator.engine.revokeEffectPermit(encounter, permit);
        }
        coordinator.outcomes.enterOutcome();
        float before = living.getHealth(), absorption = living.getAbsorptionAmount();
        try {
            var random = coordinator.damageResolution.random(encounter);
            var resolved = coordinator.damageResolution.resolveAction(encounter, living, ac, reduction, mode, action);
            var roll = resolved.plan().roll();
            var parts = resolved.segments();
            double base = resolved.plan().baseDamage();
            int amount = resolved.plan().damage();
            context.verifyCurrent();
            if (level.getEntity(target) != living || !living.isAlive() || !encounter.equals(coordinator.engine.encounterOf(target)))
                throw new IllegalStateException("damage target changed during resolution");
            var equipment = equipmentSnapshot(actor, living);
            before = living.getHealth();
            absorption = living.getAbsorptionAmount();
            if (roll.hit() && amount > 0 && attack && cause.kind() == OperationRecord.Kind.ENVIRONMENT
                    && target.equals(cause.target()) && level.getEntity(cause.source()) instanceof net.minecraft.world.entity.projectile.Projectile shot) {
                var defender = coordinator.actorStates.content().mob(encounter, living);
                if (defender != null && shot instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow
                        && defender.passives().contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.ARROW_WARD_BELOW_HALF)
                        && living.getHealth() < living.getMaxHealth() * .5F) amount = 0;
                if (defender != null && amount > 0 && !coordinator.actorStates.incapacitated(target)
                        && defender.passives().contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.PROJECTILE_REACTION)) {
                    var response = coordinator.host.operationSnapshot(UUID.randomUUID(), parent, encounter, target, target,
                            context.id(), coordinator.host.clock(), coordinator.engine.stateView(encounter).version(),
                            null, null, OperationRecord.Kind.INTERRUPT);
                    if (coordinator.engine.beginOperation(response)) {
                        coordinator.engine.publish(encounter, response.operationId(), 0, OperationRecord.Outcome.COMPLETED,
                                "projectile cancelled by reaction", 0, 0, true);
                        amount = 0;
                    }
                }
            }
            if (roll.hit()) {
                var replacements = DamageReceivers.server().find(living).replaceHit(living, actor, encounter, parts);
                if (!replacements.isEmpty()) {
                    var evidence = resolved.evidence(damageEvidence(actor, state, DamageTrace.Stage.REPLACED, null, List.of()));
                    var trace = attackTrace(operation, target, mode, roll, ac, base, reduction, amount, false, 0, 0, evidence);
                    return coordinator.engine.publish(encounter, operation, 0, OperationRecord.Outcome.COMPLETED,
                            action.id() + " replaced by " + replacements, 0, 0, true, trace);
                }
            }
            var attacker = coordinator.actorStates.content().mob(encounter, actor);
            boolean venom = attacker != null && attacker.passives().contains(
                    cc.sighs.dndturn.domain.mob.MobDefinition.Trait.STABILIZING_VENOM);
            var observed = amount == 0 ? null
                    : TacticalDamageContext.hurtObserved(level, living, source, amount, false, operation, coordinator,
                            new SurvivalRules(encounter, roll.critical(), reduction, parts, venom, random));
            boolean accepted = observed != null && observed.accepted();
            var resultFacts = DamageResolution.observe(living, before, absorption, amount == 0 || accepted, true);
            float loss = resultFacts.healthLoss(), absorbed = resultFacts.absorptionLoss();
            var stage = !roll.hit() ? DamageTrace.Stage.MISS : amount == 0 ? DamageTrace.Stage.ZERO_DAMAGE
                    : accepted ? DamageTrace.Stage.VANILLA_ACCEPTED : DamageTrace.Stage.VANILLA_REJECTED;
            var evidence = resolved.evidence(DamageResolution.damageEvidence(actor, state, stage, observed,
                    equipmentChanges(equipment, equipmentSnapshot(actor, living)), null, false));
            var trace = attackTrace(operation, target, mode, roll, ac, base, reduction, amount, accepted, absorbed, loss, evidence);
            var outcome = resultFacts.outcome();
            var result = coordinator.engine.publish(encounter, operation, 0, outcome, action.id() + " " + stage, 0, loss, true, trace);
            if (observed != null) coordinator.actorStates.observedHit(operation, actor, living, accepted, loss + absorbed);
            return result;
        } catch (RuntimeException failure) {
            CombatActionExecution.LOGGER.error("Damage operation {} requires reconciliation", operation, failure);
            if (coordinator.engine.resultFor(encounter, operation) != null) throw failure;
            var facts = DamageResolution.observe(living, before, absorption, false, false);
            return coordinator.engine.publish(encounter, operation, 0, facts.outcome(),
                    "damage outcome unknown, absorptionLoss=" + facts.absorptionLoss(), 0, facts.healthLoss(), true);
        } finally {
            coordinator.outcomes.exitOutcome();
            if (coordinator.outcomes.outcomeDepth() == 0) coordinator.outcomes.flushWorldOutcome();
        }
    }
}

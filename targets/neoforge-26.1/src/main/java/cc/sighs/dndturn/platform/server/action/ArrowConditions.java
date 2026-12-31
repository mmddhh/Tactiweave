package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.ability.AbilityDefinition;
import cc.sighs.dndturn.domain.ability.ActionCost;
import cc.sighs.dndturn.domain.ability.ActivationSpec;
import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.actor.TriggeredAbilityInvocation;
import cc.sighs.dndturn.domain.effect.EffectDefinition;
import cc.sighs.dndturn.domain.effect.EffectInstance;
import cc.sighs.dndturn.domain.effect.EffectSnapshot;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.TriggeredExecutionRecord;
import cc.sighs.dndturn.domain.fact.ReadContract;
import cc.sighs.dndturn.domain.fact.RuleFacts;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import cc.sighs.dndturn.domain.mob.DamageComponent;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.character.SaveService;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

/** Save once at impact. The victim owns subsequent effective turn boundaries. */
public final class ArrowConditions extends MinecraftAbilityAdapter {
    private static final String READY = "dndturn:arrow_condition_ready";
    private static final String FINISH = "dndturn:arrow_condition_tick";
    private static final EffectDefinition SLOW = effect("slowed", false);
    private static final EffectDefinition POISON = effect("poisoned", true);
    private static final EffectDefinition WEAKNESS = effect("weakness", true);
    public static final MobAction WATER_COLD = exposure("water_cold", new DamageComponent(0, 0, 3, DamageType.COLD));
    public static final MobAction WATER_ACID = exposure("water_acid", new DamageComponent(1, 10, 0, DamageType.ACID));
    private static MobAction exposure(String id, DamageComponent component) {
        return new MobAction(id, MobAction.Kind.SPECIAL, 0, 0, 0, 0, List.of(component), null, 0, false, null, 0,
                0, 0, null, 0, false, 0, MobAction.Shape.SINGLE, false, List.of(), MobAction.Activation.FOLLOW_UP);
    }
    static final MobAction POISON_DAMAGE = new MobAction("arrow_poison", MobAction.Kind.SPECIAL, 0, 0, 0, 0,
            List.of(new DamageComponent(1, 4, 0, DamageType.POISON)), null, 0, false, null, 0,
            0, 0, null, 0, false, 0, MobAction.Shape.SINGLE, false, List.of(), MobAction.Activation.FOLLOW_UP);

    private static EffectDefinition effect(String name, boolean triggered) {
        return new EffectDefinition("dndturn:arrow_" + name, 1, EffectDefinition.Clock.TURN_START,
                EffectDefinition.Stacking.REPLACE, 1, false, true, List.of(),
                triggered ? List.of(new EffectDefinition.Grant(READY, 1)) : List.of(), Set.of(),
                EffectDefinition.InstancePolicy.SINGLE_PER_TARGET, EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.REPLACE);
    }

    public static int movementPenalty(ActorStates.State state) {
        return state.runtime().effects().values().stream().anyMatch(e -> e.definition().equals(SLOW)) ? 10 : 0;
    }

    public static DamagePacket.Save impact(ActorStateAuthority states, UUID encounter, UUID operation, UUID owner,
                                            LivingEntity target, java.util.Random random) {
        var bound = states.content().participant(encounter, owner);
        if (bound == null || bound.mob() == null || !target.isAlive()) return null;
        var action = bound.mob().actions().stream().filter(a -> a.kind() == MobAction.Kind.ATTACK
                && a.range() > 0 && a.condition() != null && a.saveAbility() != null).findFirst().orElse(null);
        if (action == null) return null;
        var check = SaveService.roll(target, action.saveAbility(), action.saveDc(), action.id(), random);
        var save = new DamagePacket.Save(check.die(), check.bonus(), check.dc(), check.success());
        var defense = states.content().mob(encounter, target);
        if (save.success() || defense != null && defense.conditionImmunities().contains(action.condition())) return save;
        var definition = switch (action.condition()) {
            case "slowed" -> SLOW;
            case "poisoned" -> POISON;
            case "weakness" -> WEAKNESS;
            default -> throw new IllegalArgumentException("unknown arrow condition");
        };
        var actor = states.context(target);
        long revision = states.state(actor.id()).revision();
        var effect = new EffectInstance(UUID.randomUUID(), operation, definition, 1, action.durationRounds() + 1L,
                revision + 1, 1, owner, EquippedRanged.ID);
        states.command(actor, new ActorStates.Command(UUID.randomUUID(), actor.id(), revision,
                List.of(new ActorStates.Apply(effect)), operation));
        return save;
    }

    private static AbilityDefinition trigger(String id) {
        return new AbilityDefinition(id, 1, id, ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.TRIGGERED, ActionCost.FREE,
                id.equals(READY) ? new ReadContract(Set.of(RuleFacts.SOURCE_VALID)) : RuleFacts.AVAILABILITY,
                id, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
                AbilityDefinition.Learning.UNAVAILABLE);
    }

    private ArrowConditions() { super(trigger(FINISH)); }

    public static void register() {
        for (var effect : List.of(SLOW, POISON, WEAKNESS)) AbilityAdapterRegistry.effects().register(effect);
        AbilityAdapterRegistry.registerActorEffect(trigger(READY), new ActivationSpec(
                AbilityDefinition.Activation.TRIGGERED, ActivationSpec.Event.TURN_START, null, 0), input -> {
            if (input.effects().stream().noneMatch(e -> e instanceof EffectSnapshot.Tactical effect
                    && effect.instance().equals(input.binding().source().grant())
                    && (effect.effect().equals(POISON.id()) || effect.effect().equals(WEAKNESS.id())))) return List.of();
            return List.of(new TriggeredAbilityInvocation(FINISH, 1, new ActionIntent.Target(
                    ActionIntent.TargetKind.SELF, input.dimension(), null, null, -1, 0, 0, 0),
                    TriggeredAbilityInvocation.Timing.OWNER_TURN_START));
        });
        var adapter = new ArrowConditions();
        AbilityExecutors.register(adapter.definition(), adapter, adapter);
    }

    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return null; }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) { return null; }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) { return true; }
    public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("turn-start authorization required");
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("synchronous completion");
    }

    public void prepareTriggered(LiveActorContext actor, TriggeredExecutionRecord emission) {
        var state = ServerRuntime.encounters(actor.level().getServer()).actorStates().state(actor.id());
        var source = emission.source().source();
        var effect = state.runtime().effects().get(source.grant());
        if (effect == null || !(effect.definition().equals(POISON) || effect.definition().equals(WEAKNESS))
                || effect.grantRevision() != source.revision() || effect.remaining() <= 0)
            throw new IllegalStateException("arrow condition expired");
    }

    public OperationRecord.Outcome executeTriggered(TriggeredAbilities.Context context) {
        var actor = context.actor();
        var runtime = ServerRuntime.encounters(actor.level().getServer());
        var state = runtime.actorStates().state(actor.id());
        var effect = state.runtime().effects().get(context.emission().source().source().grant());
        UUID operation = context.operation().operationId();
        if (effect.definition().equals(POISON))
            return runtime.combat().periodicPoison(actor, operation).outcome();
        runtime.actorStates().command(actor, new ActorStates.Command(UUID.randomUUID(), actor.id(), state.revision(),
                List.of(new ActorStates.Remove(effect.id())), operation));
        int ticks = Math.multiplyExact(Math.toIntExact(effect.remaining()),
                context.engine().roundTime(context.operation().encounterId()).ticks());
        return actor.body().addEffect(new MobEffectInstance(MobEffects.WEAKNESS, ticks))
                ? OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.REJECTED;
    }
}

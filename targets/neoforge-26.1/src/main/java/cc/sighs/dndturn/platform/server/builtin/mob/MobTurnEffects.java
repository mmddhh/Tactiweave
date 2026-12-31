package cc.sighs.dndturn.platform.server.builtin.mob;

import cc.sighs.dndturn.domain.ability.AbilityDefinition;
import cc.sighs.dndturn.domain.ability.ActionCost;
import cc.sighs.dndturn.domain.ability.ActivationSpec;
import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.effect.EffectDefinition;
import cc.sighs.dndturn.domain.effect.EffectInstance;
import cc.sighs.dndturn.platform.server.character.SaveService;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.domain.mob.DamageComponent;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.actor.TriggeredAbilityInvocation;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.TriggeredExecutionRecord;
import cc.sighs.dndturn.domain.fact.ReadContract;
import cc.sighs.dndturn.domain.fact.RuleFacts;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.action.AbilityExecutors;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.dndturn.platform.server.action.MinecraftAbilityAdapter;
import cc.sighs.dndturn.platform.server.action.TriggeredAbilities;
import cc.sighs.dndturn.platform.server.entity.BodyDistance;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/** Intrinsic turn triggers run inside the encounter's turn boundary and use child damage permits. */
final class MobTurnEffects extends MinecraftAbilityAdapter {
    static final String READY = "dndturn:species_turn";
    private static final String APPLY = "dndturn:species_turn_apply";

    static final String PHASE_END = "dndturn:phase_end";
    private static final String FORCE = "dndturn:phase_force";
    private static final String RETRY = "dndturn:presence_retry";
    private static final String SAVE = "dndturn:presence_save";
    private static final EffectDefinition FEAR = new EffectDefinition("dndturn:frightened", 1,
            EffectDefinition.Clock.TURN_END, EffectDefinition.Stacking.REJECT, 1, false, true,
            List.of(), List.of(new EffectDefinition.Grant(RETRY, 1)), Set.of("dndturn:frightened"),
            EffectDefinition.InstancePolicy.PER_SOURCE_ACTOR, EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.KEEP);
    private static final EffectDefinition IMMUNE = new EffectDefinition("dndturn:presence_immunity", 1,
            EffectDefinition.Clock.TURN_END, EffectDefinition.Stacking.REJECT, 1, false, true,
            List.of(), List.of(), Set.of(), EffectDefinition.InstancePolicy.PER_SOURCE_ACTOR,
            EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.KEEP);

    static boolean applies(MobDefinition content) {
        return content.passives().stream().anyMatch(t -> switch (t) {
            case FRIGHTFUL_PRESENCE, SPIKES, ELDER_SPIKES, REGENERATION, WATER_COLD, WATER_ACID -> true;
            default -> false;
        });
    }

    private static AbilityDefinition trigger(String id) {
        return new AbilityDefinition(id, 1, id, ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.TRIGGERED, ActionCost.FREE,
                id.equals(READY) || id.equals(RETRY) || id.equals(PHASE_END) ? new ReadContract(Set.of(RuleFacts.SOURCE_VALID)) : RuleFacts.AVAILABILITY,
                id, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION, AbilityDefinition.Learning.UNAVAILABLE);
    }

    private MobTurnEffects(String id) { super(trigger(id)); }

    static void register() {
        AbilityAdapterRegistry.registerActorEffect(trigger(READY), new ActivationSpec(
                AbilityDefinition.Activation.TRIGGERED, ActivationSpec.Event.TURN_START, null, 0), input ->
                List.of(new TriggeredAbilityInvocation(APPLY, 1, new ActionIntent.Target(
                        ActionIntent.TargetKind.SELF, input.dimension(), null, null, -1, 0, 0, 0),
                        TriggeredAbilityInvocation.Timing.OWNER_TURN_START)));
        AbilityAdapterRegistry.effects().register(FEAR);
        AbilityAdapterRegistry.effects().register(IMMUNE);
        AbilityAdapterRegistry.registerActorEffect(trigger(RETRY), new ActivationSpec(
                AbilityDefinition.Activation.TRIGGERED, ActivationSpec.Event.TURN_END, null, 0), input ->
                List.of(new TriggeredAbilityInvocation(SAVE, 1, new ActionIntent.Target(
                        ActionIntent.TargetKind.SELF, input.dimension(), null, null, -1, 0, 0, 0),
                        TriggeredAbilityInvocation.Timing.OWNER_TURN_END)));
        AbilityAdapterRegistry.registerActorEffect(trigger(PHASE_END), new ActivationSpec(
                AbilityDefinition.Activation.TRIGGERED, ActivationSpec.Event.TURN_END, null, 0), input ->
                List.of(new TriggeredAbilityInvocation(FORCE, 1, new ActionIntent.Target(
                        ActionIntent.TargetKind.SELF, input.dimension(), null, null, -1, 0, 0, 0),
                        TriggeredAbilityInvocation.Timing.OWNER_TURN_END)));
        for (String id : List.of(APPLY, SAVE, FORCE)) {
            var adapter = new MobTurnEffects(id);
            AbilityExecutors.register(adapter.definition(), adapter, adapter);
        }
    }

    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return null; }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) { return null; }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) { return true; }
    public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("turn-start authorization required");
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("synchronous turn trigger");
    }

    public void prepareTriggered(LiveActorContext actor, TriggeredExecutionRecord emission) {
        if (definition().id().equals(SAVE)) {
            var source = emission.source().source();
            var effect = ServerRuntime.encounters(actor.level().getServer()).actorStates()
                    .state(actor.id()).runtime().effects().get(source.grant());
            if (!RETRY.equals(emission.source().id()) || effect == null || !FEAR.equals(effect.definition())
                    || source.revision() != effect.grantRevision()
                    || emission.invocation().timing() != TriggeredAbilityInvocation.Timing.OWNER_TURN_END)
                throw new IllegalStateException("fear source changed");
            return;
        }
        var definition = ContentMobActions.contentDefinition(actor);
        if (definition().id().equals(FORCE) && PHASE_END.equals(emission.source().id())
                && emission.invocation().timing() == TriggeredAbilityInvocation.Timing.OWNER_TURN_END
                && definition != null && definition.passives().contains(MobDefinition.Trait.PHASING)) return;
        if (definition == null || !applies(definition) || !READY.equals(emission.source().id())
                || emission.invocation().timing() != TriggeredAbilityInvocation.Timing.OWNER_TURN_START)
            throw new IllegalStateException("species trigger unavailable");
    }

    private static MobAction damage(String id, DamageComponent component) {
        return new MobAction(id, MobAction.Kind.SPECIAL, 0, 1, 0, 0, List.of(component), null,
                0, false, null, 0, 0, 0, null, 0, false, 0, MobAction.Shape.SINGLE, false,
                List.of(), MobAction.Activation.FOLLOW_UP);
    }

    private static void presenceSave(LiveActorContext victim, UUID dragon, UUID parent, EffectInstance prior) {
        var states = ServerRuntime.encounters(victim.level().getServer()).actorStates();
        boolean saved = SaveService.roll(victim.body(), Ability.WIS, 16, "frightful_presence",
                new java.util.Random(victim.body().getRandom().nextLong())).success();
        if (prior != null && !saved && prior.remaining() > 1) return;
        long revision = states.state(victim.id()).revision();
        boolean immune = saved || prior != null;
        // The end clock advances before dispatch. Retain the grant through the tenth retry.
        var next = new EffectInstance(UUID.randomUUID(), parent, immune ? IMMUNE : FEAR, 1,
                immune ? 14_400 : 11, revision + 1, 1, dragon, APPLY);
        var changes = new java.util.ArrayList<ActorStates.Change>();
        if (prior != null) changes.add(new ActorStates.Remove(prior.id()));
        changes.add(new ActorStates.Apply(next));
        states.command(victim, new ActorStates.Command(UUID.randomUUID(), victim.id(), revision, changes, parent));
    }

    private static OperationRecord.Outcome presence(TriggeredAbilities.Context context, StateView state) {
        var actor = context.actor();
        var states = ServerRuntime.encounters(actor.level().getServer()).actorStates();
        int count = 0;
        for (UUID id : state.order()) {
            if (id.equals(actor.id()) || !(actor.level().getEntity(id) instanceof LivingEntity target)
                    || !target.isAlive() || !context.engine().isHostile(state.id(), id, actor.id())
                    && !context.engine().isHostile(state.id(), actor.id(), id)
                    || target.distanceToSqr(actor.body()) > 24 * 24 || !target.hasLineOfSight(actor.body())) continue;
            var mob = states.content().mob(state.id(), target);
            if (mob != null && mob.conditionImmunities().contains("frightened")
                    || states.state(id).runtime().effects().values().stream().anyMatch(e ->
                    actor.id().equals(e.sourceActor()) && (FEAR.equals(e.definition()) || IMMUNE.equals(e.definition()))))
                continue;
            if (++count > 60) return OperationRecord.Outcome.PARTIAL;
            presenceSave(new LiveActorContext(target), actor.id(), context.operation().operationId(), null);
        }
        return OperationRecord.Outcome.COMPLETED;
    }

    public OperationRecord.Outcome executeTriggered(TriggeredAbilities.Context context) {
        var actor = context.actor();
        var state = context.engine().stateView(context.operation().encounterId());
        if (!actor.id().equals(state.current())) return OperationRecord.Outcome.INTERRUPTED;
        if (definition().id().equals(SAVE)) {
            var fear = ServerRuntime.encounters(actor.level().getServer()).actorStates().state(actor.id())
                    .runtime().effects().get(context.emission().source().source().grant());
            presenceSave(actor, fear.sourceActor(), context.operation().operationId(), fear);
            return OperationRecord.Outcome.COMPLETED;
        }
        var traits = ContentMobActions.contentDefinition(actor).passives();
        if (traits.contains(MobDefinition.Trait.FRIGHTFUL_PRESENCE)) return presence(context, state);
        var combat = ServerRuntime.encounters(actor.level().getServer()).combat();
        if (definition().id().equals(FORCE)) {
            if (!actor.level().getBlockCollisions(actor.body(), actor.body().getBoundingBox().deflate(.001))
                    .iterator().hasNext()) return OperationRecord.Outcome.COMPLETED;
            return combat.damagePlan(actor, actor.id(), UUID.randomUUID(), context.operation().operationId(),
                    damage("phasing", new DamageComponent(1, 10, 0, DamageType.FORCE)), false).outcome();
        }
        if (traits.contains(MobDefinition.Trait.REGENERATION) && actor.body().getHealth() < actor.body().getMaxHealth()) {
            float before = actor.body().getHealth();
            actor.body().heal(6);
            if (actor.body().getHealth() <= before) return OperationRecord.Outcome.PARTIAL;
        }
        if (actor.body().isInWater() && (traits.contains(MobDefinition.Trait.WATER_COLD)
                || traits.contains(MobDefinition.Trait.WATER_ACID))) {
            var exposure = traits.contains(MobDefinition.Trait.WATER_COLD)
                    ? cc.sighs.dndturn.platform.server.action.ArrowConditions.WATER_COLD
                    : cc.sighs.dndturn.platform.server.action.ArrowConditions.WATER_ACID;
            var result = combat.damagePlan(actor, actor.id(), UUID.randomUUID(), context.operation().operationId(), exposure, false);
            if (result.outcome() == OperationRecord.Outcome.COMPLETED && actor.body().isAlive()
                    && traits.contains(MobDefinition.Trait.WATER_ACID))
                MobSpecials.escapeWater(actor, state);
            return result.outcome();
        }
        boolean elder = traits.contains(MobDefinition.Trait.ELDER_SPIKES);
        if (elder || traits.contains(MobDefinition.Trait.SPIKES)) {
            var strike = damage("spikes", new DamageComponent(0, 0, elder ? 3 : 1, DamageType.PIERCING));
            int count = 0;
            for (UUID id : state.order()) {
                if (!(actor.level().getEntity(id) instanceof LivingEntity target) || !target.isAlive()
                        || id.equals(actor.id()) || !context.engine().isHostile(state.id(), id, actor.id())
                        && !context.engine().isHostile(state.id(), actor.id(), id)
                        || BodyDistance.squared(actor.body().getBoundingBox(), target.getBoundingBox()) > 1) continue;
                if (++count > 60) return OperationRecord.Outcome.PARTIAL;
                combat.damagePlan(actor, id, UUID.randomUUID(), context.operation().operationId(), strike, false);
            }
        }
        return OperationRecord.Outcome.COMPLETED;
    }
}

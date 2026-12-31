package cc.sighs.dndturn.platform.server.builtin.mob;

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
import cc.sighs.dndturn.platform.server.actor.ActorLifecycleAdapters;
import cc.sighs.dndturn.platform.server.actor.ActorLifecycleHost;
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

/** Paid channel and separately authorized turn-start completion. Only the effect owns the target. */
final class ChannelledAttack extends MinecraftAbilityAdapter {
    private static final String READY = "dndturn:channel_ready";
    private static final String FINISH = "dndturn:channel_finish";
    private static final EffectDefinition FOCUS = new EffectDefinition("dndturn:channel", 1,
            EffectDefinition.Clock.TURN_START, EffectDefinition.Stacking.REJECT, 1, false, true,
            List.of(), List.of(new EffectDefinition.Grant(READY, 1)), Set.of(),
            EffectDefinition.InstancePolicy.SINGLE_PER_TARGET, EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.KEEP);

    private static AbilityDefinition trigger(String id) {
        return new AbilityDefinition(id, 1, id, ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.TRIGGERED, ActionCost.FREE,
                id.equals(READY) ? new ReadContract(Set.of(RuleFacts.SOURCE_VALID)) : RuleFacts.AVAILABILITY,
                id, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
                AbilityDefinition.Learning.UNAVAILABLE);
    }

    private ChannelledAttack() { super(trigger(FINISH)); }

    static void register() {
        ActorLifecycleAdapters.register(net.minecraft.world.entity.monster.Guardian.class, new ActorLifecycleAdapters.Adapter() {
            public void capture(ActorLifecycleHost service, LivingEntity body) {}
            public void release(ActorLifecycleHost service, LivingEntity body) {
                if (!body.isAlive() || body.isRemoved()) return;
                var state = service.state(body.getUUID());
                var changes = state.runtime().effects().values().stream().filter(e -> e.definition().equals(FOCUS))
                        .<ActorStates.Change>map(e -> new ActorStates.Remove(e.id())).toList();
                if (!changes.isEmpty()) service.command(new LiveActorContext(body), new ActorStates.Command(
                        UUID.randomUUID(), body.getUUID(), state.revision(), changes));
            }
        });
        AbilityAdapterRegistry.effects().register(FOCUS);
        AbilityAdapterRegistry.registerActorEffect(trigger(READY), new ActivationSpec(
                AbilityDefinition.Activation.TRIGGERED, ActivationSpec.Event.TURN_START, null, 0), input -> {
            if (input.effects().stream().noneMatch(e -> e instanceof EffectSnapshot.Tactical effect
                    && effect.instance().equals(input.binding().source().grant())
                    && effect.effect().equals(FOCUS.id()) && effect.remaining() == 1)) return List.of();
            return List.of(new TriggeredAbilityInvocation(FINISH, 1, new ActionIntent.Target(
                    ActionIntent.TargetKind.SELF, input.dimension(), null, null, -1, 0, 0, 0),
                    TriggeredAbilityInvocation.Timing.OWNER_TURN_START));
        });
        var adapter = new ChannelledAttack();
        AbilityExecutors.register(adapter.definition(), adapter, adapter);
    }

    static boolean active(ActorStates.State state) {
        return state.runtime().effects().values().stream().anyMatch(e -> e.definition().equals(FOCUS));
    }

    static void begin(LiveActorContext actor, LivingEntity target, ActionExecutionCoordinator.Execution execution,
                      MobAction action) {
        var states = ServerRuntime.encounters(actor.level().getServer()).actorStates();
        var encounter = execution.snapshot().encounterId();
        var owner = states.content().participant(encounter, actor.id());
        var victim = states.content().participant(encounter, target.getUUID());
        var focus = new EffectInstance.Focus(actor.instance(), owner.continuity(), target.getUUID(),
                new LiveActorContext(target).instance(), victim.continuity(), action.id(), owner.contentRevision(),
                execution.snapshot().intent().behaviorVersion());
        long revision = states.state(actor.id()).revision();
        UUID step = execution.actionOperation();
        var effect = new EffectInstance(UUID.randomUUID(), step, FOCUS, 1, 2, revision + 1, 1, actor.id(),
                ContentMobActions.ACTION, revision + 1, focus);
        states.command(actor, new ActorStates.Command(UUID.randomUUID(), actor.id(), revision,
                List.of(new ActorStates.Apply(effect)), step));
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
        if (effect == null || !effect.definition().equals(FOCUS) || effect.remaining() != 1
                || effect.grantRevision() != source.revision() || effect.focus() == null)
            throw new IllegalStateException("concentration lost");
    }

    public OperationRecord.Outcome executeTriggered(TriggeredAbilities.Context context) {
        var actor = context.actor();
        var runtime = ServerRuntime.encounters(actor.level().getServer());
        var states = runtime.actorStates();
        var state = states.state(actor.id());
        var effect = state.runtime().effects().get(context.emission().source().source().grant());
        var focus = effect.focus();
        var encounter = context.operation().encounterId();
        var action = ContentMobActions.contentDefinition(actor).actions().stream()
                .filter(a -> a.kind() == MobAction.Kind.CHANNEL && a.id().equals(focus.action())).findFirst().orElseThrow();
        states.command(actor, new ActorStates.Command(UUID.randomUUID(), actor.id(), state.revision(),
                List.of(new ActorStates.Remove(effect.id())), context.operation().operationId()));
        var content = states.content();
        if (!content.bound(encounter, actor, focus.ownerContinuity())
                || !content.participant(encounter, actor.id()).contentRevision().equals(focus.contentRevision())
                || focus.abilityVersion() != 1 || !actor.id().equals(effect.sourceActor())
                || !ContentMobActions.ACTION.equals(effect.sourceAbility())
                || !(actor.level().getEntity(focus.target()) instanceof LivingEntity target) || !target.isAlive()
                || !content.bound(encounter, new LiveActorContext(target), focus.targetContinuity())
                || !encounter.equals(runtime.encounterOf(focus.target()))
                || !(context.engine().isHostile(encounter, actor.id(), focus.target())
                    || context.engine().isHostile(encounter, focus.target(), actor.id()))
                || !actor.body().hasLineOfSight(target)
                || BodyDistance.squared(actor.body().getBoundingBox(), target.getBoundingBox())
                    > action.maximumRange() * action.maximumRange()) return OperationRecord.Outcome.INTERRUPTED;
        return runtime.combat().damagePlan(actor, focus.target(), UUID.randomUUID(),
                context.operation().operationId(), action, false).outcome();
    }
}

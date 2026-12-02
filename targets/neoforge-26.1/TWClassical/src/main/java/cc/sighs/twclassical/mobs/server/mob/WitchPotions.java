package cc.sighs.twclassical.mobs.server.mob;

import cc.sighs.tactiweave.domain.ability.*;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.actor.ActorDefinition;
import cc.sighs.tactiweave.domain.ai.*;
import cc.sighs.tactiweave.domain.effect.EffectDefinition;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.*;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.actor.ActorDefinitions;
import cc.sighs.tactiweave.platform.server.ai.AiDefinitions;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.entity.MinecraftProjectiles;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.world.phys.Vec3;

public final class WitchPotions extends MinecraftAbilityAdapter {
    private static final String ROLE = "twclassical:witch";
    private static final FactKey<Boolean> WOUNDED = new FactKey<>("twclassical:wounded", Boolean.class);
    private static final WitchPotions DRINK = new WitchPotions("twclassical:drink_healing", true, 5);
    private static final WitchPotions THROW = new WitchPotions("twclassical:throw_potion", false, 2);
    private final boolean drink;
    private final MobTurnEffect recharge;
    private final int turns;

    private WitchPotions(String id, boolean drink, int turns) {
        super(new AbilityDefinition(id, 1, drink ? "Drink healing potion" : "Throw splash potion",
            ActionIntent.Capability.USE_ITEM, Set.of(drink ? ActionIntent.TargetKind.SELF : ActionIntent.TargetKind.ENTITY),
            AbilityDefinition.Activation.MANUAL, ActionCost.USE, RuleFacts.AVAILABILITY, id,
            AbilityDefinition.TargetPolicy.NATIVE_INTERACTION, AbilityDefinition.Learning.UNAVAILABLE));
        this.drink = drink;
        this.turns = turns;
        this.recharge = new MobTurnEffect(id + "_recharge");
    }

    public static void register() {
        for (var action : List.of(DRINK, THROW)) {
            action.recharge.register();
            AbilityExecutors.register(action.definition(), action, action);
        }
        MinecraftProjectiles.register(THROW.id(), ThrownSplashPotion.class);
        ActorDefinitions.register(new ActorDefinitions.Provider() {
            public String id() { return ROLE; }
            public int priority() { return 0; }
            public boolean matches(LiveActorContext actor) { return actor.body() instanceof Witch; }
            public ActorDefinition definition(LiveActorContext actor) {
                return new ActorDefinition(ROLE, 1, Set.of(), new FactSlice(Map.of(WOUNDED, wounded(actor)), Map.of()),
                    List.of(new EffectDefinition.Grant(DRINK.id(), 1), new EffectDefinition.Grant(THROW.id(), 1)),
                    ActorDefinition.Classification.unspecified(), Map.of());
            }
        });
        AiPlanner.register(ROLE, WitchPotions::choose);
        AiDefinitions.register(ROLE, 1, new AiDefinition(ROLE, 1, ROLE, Set.of(),
            AiDefinition.TargetPreference.COMMITTED_OR_HOSTILE_ACTORS, AiDefinition.Positioning.GROUND_OPPORTUNITY,
            AiDefinition.ResourcePreference.CONSERVATIVE, AiDefinition.RiskPreference.AUDITED_OPPORTUNITIES_ONLY,
            ActorFacts.DECISION, new AiDefinition.Provenance(AiDefinition.Source.EXPLICIT_PROVIDER, ROLE, 1, "Witch potions")));
    }

    private static AiPlanner.Decision choose(AiDecisionContext context) {
        if (!context.actionAvailable()) return new AiPlanner.EndTurn("NO_ACTION");
        if (context.actor().definition().defaults().read(new ReadContract(Set.of(WOUNDED)), WOUNDED)
            && context.actor().effects().stream().noneMatch(e -> e.effect().equals(DRINK.recharge.definition().id()))) {
            var binding = context.actor().abilities().stream().filter(b -> b.id().equals(DRINK.id())).findFirst();
            if (binding.isPresent()) return new AiPlanner.Propose(binding.get().invocation(
                new ActionIntent.Target(ActionIntent.TargetKind.SELF, context.dimension(), null, null, -1, 0, 0, 0)));
        }
        var option = context.options().stream().filter(o -> o.available() && o.binding().id().equals(THROW.id())
            && context.hostile().contains(o.target())).min(Comparator.comparing(AiDecisionContext.Option::target));
        if (option.isPresent()) return new AiPlanner.Propose(option.get().binding().invocation(new ActionIntent.Target(
            ActionIntent.TargetKind.ENTITY, context.dimension(), option.get().target(), null, -1, 0, 0, 0)));
        return context.movementOpportunity() == null ? new AiPlanner.EndTurn("NO_POTION_TARGET") : new AiPlanner.Propose(context.movementOpportunity());
    }

    private static boolean wounded(LiveActorContext actor) { return actor.body().getHealth() < actor.body().getMaxHealth() / 2; }
    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return null; }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
        if (!(actor.body() instanceof Witch) || recharge.find(actor) != null) return "potion unavailable";
        if (drink) return wounded(actor) ? null : "healing unnecessary";
        if (!(actor.level().getEntity(intent.target().entity()) instanceof LivingEntity target) || !target.isAlive()
            || !state.members().containsKey(target.getUUID()) || actor.body().isAlliedTo(target)) return "invalid potion target";
        return null;
    }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) {
        return drink || actor.level().getEntity(intent.target().entity()) instanceof LivingEntity target
            && feet.distanceToSqr(target.position()) <= 100 && MobTargeting.visibleFrom(actor, feet, target);
    }

    public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        var root = execution.snapshot();
        actions.beginStep(actor.body(), execution);
        actions.accept(actor.body(), execution, label());
        recharge.apply(actor, execution.actionOperation(), id(), null, turns);
        if (drink) {
            actions.finishHealing(actor.body(), execution, actor.body(), List.of(), 4);
        } else {
            var target = (LivingEntity) actor.level().getEntity(root.intent().target().entity());
            try (var launch = new TacticalLaunchContext(actor.id(), root.encounterId(), execution.actionOperation(),
                    target.getUUID(), null, root.operationId(), root.intent())) {
                ((Witch) actor.body()).performRangedAttack(target, 1);
                actions.finishAction(actor.body(), execution, launch.spawned().size() == 1 ?
                    OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.UNKNOWN, "witch potion launch");
            }
        }
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("instant potion action");
    }
}

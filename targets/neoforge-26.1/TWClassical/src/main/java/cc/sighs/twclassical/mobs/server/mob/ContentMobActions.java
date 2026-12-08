package cc.sighs.twclassical.mobs.server.mob;

import java.util.Objects;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.platform.server.actor.ActorEquipment;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.ActionCost;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.actor.ActorDefinition;
import cc.sighs.tactiweave.domain.ai.AiAffordance;
import cc.sighs.tactiweave.domain.ai.AiAbilitySemantics;
import cc.sighs.tactiweave.domain.ai.AiDefinition;
import cc.sighs.tactiweave.domain.ai.AiPlanner;
import cc.sighs.tactiweave.domain.effect.EffectDefinition;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.ActorFacts;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.domain.mob.DefenseProfile;
import cc.sighs.tactiweave.domain.mob.MobAction;
import cc.sighs.tactiweave.domain.mob.MobDefinition;
import cc.sighs.tactiweave.domain.resolution.CombatRules;
import cc.sighs.tactiweave.domain.resolution.RuleResolver;
import cc.sighs.tactiweave.platform.server.action.AbilityExecutors;
import cc.sighs.tactiweave.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.tactiweave.platform.server.action.MinecraftAbilityAdapter;
import cc.sighs.tactiweave.platform.server.actor.ActorDefinitions;
import cc.sighs.tactiweave.platform.server.ai.AiDefinitions;
import cc.sighs.tactiweave.platform.server.character.SaveService;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;

/**
 * One bounded, data-driven executor for the attacks and area actions in the content mob table.
 */
public final class ContentMobActions {
    public static final String ACTOR = "dndturn:content_mob";
    public static final String ACTION = "dndturn:content_action";
    public static final String ACTION_KEY = "action";
    private static final AbilityDefinition DEFINITION = new AbilityDefinition(
        ACTION, "Monster action", ActionIntent.Capability.USE_ITEM,
        Set.of(ActionIntent.TargetKind.ENTITY), AbilityDefinition.Activation.MANUAL, ActionCost.USE,
        RuleFacts.AVAILABILITY, ACTION, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
        OperationRecord.Kind.USE_ITEM, Map.of(),
        AbilityDefinition.Learning.UNAVAILABLE);

    static final MobTurnEffect AIMING = new MobTurnEffect("twclassical:aiming");
    private ContentMobActions() {}

    private static boolean equipped(LiveActorContext actor, MobAction action) {
        if (!(action instanceof MobAction.Attack attack) || attack.mainHandTag() == null) return true;
        var tag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM,
            net.minecraft.resources.Identifier.parse(attack.mainHandTag()));
        var held = actor.body().getMainHandItem();
        if (!held.is(tag)) return false;
        return !(held.getItem() instanceof net.minecraft.world.item.CrossbowItem) || MobCrossbows.ordinary(actor.body(), held);
    }

    private static boolean available(LiveActorContext actor, MobAction action) {
        if (action instanceof MobAction.SaveArea area && area.maxHealthPercent() > 0)
            return actor.body().getHealth() * 100 <= actor.body().getMaxHealth() * area.maxHealthPercent();
        return equipped(actor, action);
    }

    public static void register() {
        AIMING.register();
        var adapter = new Adapter();
        AbilityExecutors.register(DEFINITION, adapter, adapter);
        AiDefinitions.SEMANTICS.register(new AiAbilitySemantics.Key(ACTION),
            Set.of(AiAffordance.DAMAGE, AiAffordance.MELEE, AiAffordance.RANGED, AiAffordance.AREA));
        ActorDefinitions.register(new ActorDefinitions.Provider() {
            public String id() { return ACTOR; }
            public int priority() { return -10; }
            public boolean matches(LiveActorContext actor) {
                if (!(actor.body() instanceof Mob)) return false;
                var definition = ActorDefinitions.mob(actor);
                return definition != null && definition.rechargeMin() == 0
                    && !definition.actions().isEmpty();
            }
            public ActorDefinition definition(LiveActorContext actor) {
                var content = java.util.Objects.requireNonNull(ActorDefinitions.mob(actor));
                var ranges = new java.util.HashMap<cc.sighs.tactiweave.domain.fact.FactKey<?>, Object>();
                for (int i = 0; i < content.actions().size(); i++) {
                    var action = content.actions().get(i);
                    if (available(actor, action)) ranges.put(ContentMobPlanner.actionKey(i), action);
                }
                return new ActorDefinition(ACTOR, Set.of(), new FactSlice(ranges, Map.of()),
                    List.of(),
                    ActorDefinition.Classification.unspecified(), Map.of());
            }
        });
        AiDefinitions.register(ACTOR, new AiDefinition(ACTOR, "dndturn:mob_action", Set.of(AiDefinition.FAMILY_TARGETING),
            AiDefinition.TargetPreference.COMMITTED_OR_HOSTILE_ACTORS,
            AiDefinition.Positioning.GROUND_OPPORTUNITY, AiDefinition.ResourcePreference.CONSERVATIVE,
            AiDefinition.RiskPreference.AUDITED_OPPORTUNITIES_ONLY, ActorFacts.DECISION,
            new AiDefinition.Provenance(AiDefinition.Source.EXPLICIT_PROVIDER, ACTOR, "captured content actions; bounded numerical applications")));
        AiPlanner.register("dndturn:mob_action", ContentMobPlanner::plan);
    }

    private static cc.sighs.tactiweave.platform.server.character.EncounterContent encounter(LiveActorContext actor) {
        var runtime = ServerRuntime.existingEncounter(actor.level().getServer());
        var id = runtime == null ? null : runtime.encounterOf(actor.id());
        return id == null ? null : Objects.requireNonNull(runtime.contentCache().find(id), "missing encounter content");
    }

    private static MobAction actionFor(LiveActorContext actor, ActionIntent intent) {
        var definition = ActorDefinitions.mob(actor);
        if (definition == null || definition.rechargeMin() != 0) return null;
        String selected = intent.source().dependencies().get(ACTION_KEY);
        if (selected == null) return null;
        var action = definition.actions().stream().filter(a -> a.id().equals(selected)).findFirst().orElse(null);
        if (action == null || !available(actor, action)) return null;
        boolean held = action instanceof MobAction.Attack attack && attack.mainHandTag() != null;
        if (held != (intent.source().kind() == GrantEvidence.Kind.EQUIPMENT)) return null;
        if (held) ActorEquipment.validate(actor, intent.source(), intent.item().revision());
        if (action instanceof MobAction.Attack attack && attack.windup()) {
            var aim = AIMING.find(actor);
            if (aim != null && (aim.remaining() != 1 || aim.targetBinding() == null || !Objects.equals(intent.target().entity(), aim.targetBinding().target()) || !action.id().equals(aim.targetBinding().action()))) return null;
        }
        return action;
    }

    static double range(MobAction action) {
        return action instanceof MobAction.Attack attack ? Math.max(attack.reachTicks(), attack.rangeTicks())
            : ((MobAction.SaveArea) action).rangeTicks();
    }

    private static final class Adapter extends MinecraftAbilityAdapter {
        Adapter() { super(DEFINITION); }
        @Override public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
            return sources(actor).stream().filter(value -> value.hand() == hand).findFirst().orElse(null);
        }
        @Override public List<GrantEvidence> sources(LiveActorContext actor) {
            if (!(actor.body() instanceof Mob) || !ActorDefinitions.capture(actor).id().equals(ACTOR)) return List.of();
            var mob = ActorDefinitions.mob(actor);
            var result = new java.util.ArrayList<GrantEvidence>();
            for (var action : mob.actions()) {
                if (!available(actor, action)) continue;
                boolean held = action instanceof MobAction.Attack attack && attack.mainHandTag() != null;
                var source = held ? GrantEvidence.equipment(ActionIntent.Hand.MAIN_HAND, ActorEquipment.reference(actor, ActionIntent.Hand.MAIN_HAND))
                    : GrantEvidence.intrinsic(mob.id(), actor.id(), actor.instance());
                result.add(source.withDependencies(Map.of(ACTION_KEY, action.id())));
            }
            return List.copyOf(result);
        }
        @Override public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
            var action = actionFor(actor, intent);
            if (action == null) return "unknown content action";
            Entity raw = actor.level().getEntity(intent.target().entity());
            if (!(raw instanceof LivingEntity target) || !target.isAlive()
                    || !state.members().containsKey(target.getUUID()) || !actor.body().hasLineOfSight(target))
                return "content target unavailable";
            return actor.body().distanceToSqr(target) <= range(action) * range(action) ? null : "content action out of range";
        }
        @Override public boolean canExecute(LiveActorContext actor, ActionIntent intent, net.minecraft.world.phys.Vec3 feet) {
            var action = actionFor(actor, intent);
            Entity raw = actor.level().getEntity(intent.target().entity());
            return action != null && raw instanceof LivingEntity target && target.isAlive()
                && target.distanceToSqr(feet) <= range(action) * range(action) && MobTargeting.visibleFrom(actor, feet, target);
        }
        @Override public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
            actions.worldOutcome(() -> execute(actions, actor, execution));
        }
        @Override public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
            throw new IllegalStateException("synchronous content mob action");
        }
    }

    private static void execute(ActionExecutionCoordinator actions, LiveActorContext actor,
                                ActionExecutionCoordinator.Execution execution) {
        var action = java.util.Objects.requireNonNull(actionFor(actor, execution.snapshot().intent()));
        var content = java.util.Objects.requireNonNull(encounter(actor));
        var runtime = ServerRuntime.encounters(actor.level().getServer());
        var encounterId = runtime.encounterOf(actor.id());
        var random = runtime.combat().random(encounterId);
        var target = (LivingEntity) actor.level().getEntity(execution.snapshot().intent().target().entity());
        if (action instanceof MobAction.Attack attack && attack.rangeTicks() > 0 && attack.mainHandTag() != null
                && actor.body().getMainHandItem().getItem() instanceof net.minecraft.world.item.CrossbowItem bow) {
            MobCrossbows.shoot(actions, actor, execution, bow, target);
            return;
        }
        if (action instanceof MobAction.Attack attack && attack.windup()) {
            var aim = AIMING.find(actor);
            if (aim == null) {
                actions.beginStep(actor.body(), execution);
                AIMING.apply(actor, execution.actionOperation(), ACTION, new cc.sighs.tactiweave.domain.effect.EffectInstance.TargetBinding(target.getUUID(), attack.id()), 2);
                var start = actor.body().getEyePosition();
                var line = target.getEyePosition().subtract(start);
                for (int i = 1; i <= 16; i++) {
                    var point = start.add(line.scale(i / 16.0));
                    actor.level().sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                        point.x, point.y, point.z, 1, 0, 0, 0, 0);
                }
                MobAttackPresentation.windup(actor, action, target);
                actions.finishAction(actor.body(), execution, OperationRecord.Outcome.COMPLETED, "aiming " + action.id());
                return;
            }
        }
        MobAttackPresentation.attack(actor, action, target);
        var center = action instanceof MobAction.SaveArea ? target.position() : actor.body().position();
        double radius = action instanceof MobAction.SaveArea area ? area.radiusTicks() : range(action);
        var targets = new java.util.ArrayList<LivingEntity>();
        if (action instanceof MobAction.SaveArea area) {
            var state = runtime.state(encounterId);
            actor.level().getEntities(net.minecraft.world.level.entity.EntityTypeTest.forClass(LivingEntity.class),
                AABB.ofSize(center, radius * 2, radius * 2, radius * 2), e -> e != actor.body() && e.isAlive() && e.position().distanceToSqr(center) <= radius * radius
                    && (!area.participantArea() || MobTargeting.areaTarget(actor, state, target, e)), targets, 64);
            if (targets.size() >= 64) throw new IllegalStateException("content area scan budget exceeded");
            targets.sort(Comparator.comparing(LivingEntity::getUUID));
        } else targets.add(target);
        int repeats = action instanceof MobAction.Attack ? Math.max(1, ActorDefinitions.mob(actor).multiattack()) : 1;
        if ((long) targets.size() * repeats * action.damage().size() > 63)
            throw new IllegalStateException("content damage target budget exceeded");
        actions.beginStep(actor.body(), execution);
        if (action instanceof MobAction.Attack attack && attack.windup())
            AIMING.remove(actor, execution.actionOperation(), Objects.requireNonNull(AIMING.find(actor)));
        var results = new java.util.ArrayList<cc.sighs.tactiweave.domain.encounter.operation.ResolvedDamageStep>();
        victims: for (var victim : targets) for (int repeat = 0; repeat < repeats && victim.isAlive(); repeat++) {
            boolean success;
            boolean critical = false;
            int bonus, threshold;
            List<Integer> dice;
            if (action instanceof MobAction.Attack attack) {
                threshold = RuleResolver.armorClass(runtime.actorStates().snapshots().defense(victim));
                bonus = attack.attackBonus();
                var member = runtime.state(encounterId).members().get(victim.getUUID());
                var roll = CombatRules.rollAttack(random, CombatRules.mode(attack.packTactics() && MobTargeting.hasPackAlly(actor, runtime.state(encounterId), victim), member != null && member.dodging()), threshold, bonus);
                success = roll.hit(); critical = roll.critical(); dice = List.of(roll.first(), roll.second());
            } else {
                var area = (MobAction.SaveArea) action;
                var save = SaveService.roll(victim, area.saveAbility(), area.saveDc(), action.id(), content, random, execution.actionOperation());
                success = save.success(); bonus = save.bonus(); threshold = save.dc(); dice = List.of(save.die());
            }
            var defense = content.contentFor(victim.getUUID()).mobOrFallback(BuiltInRegistries.ENTITY_TYPE.getKey(victim.getType()).toString());
            var profile = new DefenseProfile(defense.resistances(), defense.immunities(), defense.vulnerabilities());
            int firstPart = results.size();
            for (int part = 0; part < action.damage().size() && victim.isAlive(); part++) {
                if (action instanceof MobAction.SaveArea area && area.participantArea()) {
                    var current = runtime.state(encounterId);
                    if (current == null || !MobTargeting.areaTarget(actor, current, target, victim)) continue;
                }
                var component = action.damage().get(part);
                int base = component.roll(random);
                if (part == 0 && action instanceof MobAction.Attack attack && attack.rangeTicks() == 0) {
                    var damage = actor.body().getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
                    if (damage != null) base = Math.addExact(base, (int) Math.floor(damage.getValue()));
                }
                int rolled = Math.multiplyExact(base, critical ? 2 : 1);
                int after = action instanceof MobAction.Attack ? (success ? rolled : 0)
                    : !success ? rolled : ((MobAction.SaveArea) action).halfOnSave() ? rolled / 2 : 0;
                results.add(actions.numericalStep(actor.body(), execution, victim, "content_" + repeat + "_" + part,
                    "dndturn:tactical", cc.sighs.tactiweave.platform.server.damage.CombatNexusAdapter.channel(component.type()),
                    center, radius, dice, bonus, threshold, success, rolled, after, profile.apply(component.type(), after)));
                if (results.getLast().outcome() == OperationRecord.Outcome.UNKNOWN) break victims;
            }
            if (action instanceof MobAction.Attack && results.size() > firstPart
                    && results.subList(firstPart, results.size()).stream().allMatch(step ->
                        step.outcome() == OperationRecord.Outcome.COMPLETED && step.afterDefense() == 0)) {
                cc.sighs.tactiweave.platform.server.damage.AttackFeedbackSender.show(victim, !success);
            }
        }
        var outcome = results.stream().anyMatch(r -> r.outcome() == OperationRecord.Outcome.UNKNOWN) ? OperationRecord.Outcome.UNKNOWN
            : results.stream().allMatch(r -> r.outcome() == OperationRecord.Outcome.COMPLETED) ? OperationRecord.Outcome.COMPLETED
            : results.stream().allMatch(r -> r.outcome() == OperationRecord.Outcome.REJECTED) ? OperationRecord.Outcome.REJECTED
            : OperationRecord.Outcome.PARTIAL;
        actions.finishAction(actor.body(), execution, outcome, "content action=" + action.id() + " steps=" + results.size());
    }
}

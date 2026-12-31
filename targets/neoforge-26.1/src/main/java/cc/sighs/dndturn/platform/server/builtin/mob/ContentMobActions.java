package cc.sighs.dndturn.platform.server.builtin.mob;

import cc.sighs.dndturn.platform.server.entity.BodyDistance;
import cc.sighs.dndturn.domain.ability.AbilityDefinition;
import cc.sighs.dndturn.domain.ability.ActionCost;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.actor.ActorDefinition;
import cc.sighs.dndturn.domain.ai.AiAffordance;
import cc.sighs.dndturn.domain.ai.AiAbilitySemantics;
import cc.sighs.dndturn.domain.ai.AiDefinition;
import cc.sighs.dndturn.domain.ai.AiPlanner;
import cc.sighs.dndturn.domain.ai.PerceptionSnapshot;
import cc.sighs.dndturn.domain.effect.EffectDefinition;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.fact.ActorFacts;
import cc.sighs.dndturn.domain.fact.FactSlice;
import cc.sighs.dndturn.domain.fact.RuleFacts;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.platform.server.action.AbilityExecutors;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.dndturn.platform.server.action.MinecraftAbilityAdapter;
import cc.sighs.dndturn.platform.server.actor.ActorDefinitions;
import cc.sighs.dndturn.platform.server.ai.AiDefinitions;
import cc.sighs.dndturn.platform.server.character.EncounterContentCache;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/**
 * One bounded, data-driven executor for the attacks and area actions in the content mob table.
 */
public final class ContentMobActions {
    public static final String ACTOR = "dndturn:content_mob";
    public static final String ACTION = "dndturn:content_action";
    public static final String ACTION_PARAM = "action";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AbilityDefinition DEFINITION = new AbilityDefinition(
        ACTION, 1, "Monster action", ActionIntent.Capability.USE_ITEM,
        Set.of(ActionIntent.TargetKind.ENTITY), AbilityDefinition.Activation.MANUAL, ActionCost.ATTACK,
        RuleFacts.AVAILABILITY, ACTION, AbilityDefinition.TargetPolicy.PVE_LIVING_MEMBER,
        OperationRecord.Kind.ATTACK, Map.of(ACTION_PARAM, Set.of("*")),
        AbilityDefinition.Learning.UNAVAILABLE);

    private static final String SNIFF = "dndturn:sniff";
    private static final AbilityDefinition SNIFF_DEFINITION = new AbilityDefinition(
        SNIFF, 1, "Sniff", ActionIntent.Capability.USE_ITEM,
        Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.MANUAL, ActionCost.USE,
        RuleFacts.AVAILABILITY, SNIFF, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
        OperationRecord.Kind.USE_ITEM, Map.of(ACTION_PARAM, Set.of("sniff")), AbilityDefinition.Learning.UNAVAILABLE);
    private static final EffectDefinition SCENT = new EffectDefinition("dndturn:scent", 1,
            EffectDefinition.Clock.TURN_START, EffectDefinition.Stacking.REJECT, 1, false, true, List.of(), List.of(),
            Set.of("dndturn:scent"), EffectDefinition.InstancePolicy.SINGLE_PER_TARGET,
            EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.KEEP);

    private static final String JUMP = "dndturn:content_jump";
    private static final AbilityDefinition JUMP_DEFINITION = new AbilityDefinition(
        JUMP, 1, "Leap", ActionIntent.Capability.USE_ITEM,
        Set.of(ActionIntent.TargetKind.ENTITY), AbilityDefinition.Activation.MANUAL, ActionCost.FREE,
        RuleFacts.AVAILABILITY, JUMP, AbilityDefinition.TargetPolicy.PVE_LIVING_MEMBER,
        OperationRecord.Kind.USE_ITEM, Map.of(ACTION_PARAM, Set.of("jump")), AbilityDefinition.Learning.UNAVAILABLE);

    private static final String BONUS = "dndturn:content_bonus";
    private static final AbilityDefinition BONUS_DEFINITION = new AbilityDefinition(
        BONUS, 1, "Monster bonus action", ActionIntent.Capability.USE_ITEM,
        Set.of(ActionIntent.TargetKind.ENTITY), AbilityDefinition.Activation.MANUAL, ActionCost.BONUS,
        RuleFacts.AVAILABILITY, BONUS, AbilityDefinition.TargetPolicy.PVE_LIVING_MEMBER,
        OperationRecord.Kind.USE_ITEM, Map.of(ACTION_PARAM, Set.of("*")), AbilityDefinition.Learning.UNAVAILABLE);

    private static final EffectDefinition VENOM = new EffectDefinition("dndturn:paralyzing_venom", 1,
            EffectDefinition.Clock.TURN_END, EffectDefinition.Stacking.REJECT, 1, false, true, List.of(), List.of(),
            Set.of("dndturn:incapacitated", "dndturn:poisoned", "dndturn:paralyzed"),
            EffectDefinition.InstancePolicy.SINGLE_PER_TARGET, EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.KEEP);

    private ContentMobActions() {}

    public static void register() {
        cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry.effects().register(VENOM);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(MonsterProjectiles::damage);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(MobSpecials::preventSecondBite);
        cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry.effects().register(SCENT);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(MobSpecials::converted);
        for (var effect : List.of(MobSpecials.MIRROR_COOLDOWN, MobSpecials.BLIND_COOLDOWN, MobSpecials.LAST_BLIND))
            cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry.effects().register(effect);
        NativeCrossbows.register();
        ChannelledAttack.register();
        MobTurnEffects.register();
        cc.sighs.dndturn.platform.server.action.ArrowConditions.register();
        for (var definition : List.of(DEFINITION, BONUS_DEFINITION, JUMP_DEFINITION, SNIFF_DEFINITION)) {
            var adapter = new Adapter(definition);
            AbilityExecutors.register(definition, adapter, adapter);
        }
        AiDefinitions.SEMANTICS.register(new AiAbilitySemantics.Key(SNIFF, 1), Set.of(AiAffordance.CONTROL));
        AiDefinitions.SEMANTICS.register(new AiAbilitySemantics.Key(JUMP, 1), Set.of(AiAffordance.CONTROL));
        AiDefinitions.SEMANTICS.register(new AiAbilitySemantics.Key(BONUS, 1), Set.of(AiAffordance.CONTROL));
        AiDefinitions.SEMANTICS.register(new AiAbilitySemantics.Key(ACTION, 1),
            Set.of(AiAffordance.DAMAGE, AiAffordance.MELEE, AiAffordance.RANGED, AiAffordance.AREA));
        ActorDefinitions.register(new ActorDefinitions.Provider() {
            public String id() { return ACTOR; }
            public int priority() { return -1; }
            public boolean matches(LiveActorContext actor) {
                return actor.body() instanceof Mob && contentDefinition(actor) != null
                    && contentDefinition(actor).actions().stream().anyMatch(a -> supported(a) || NativeCrossbows.matches(a));
            }
            public ActorDefinition definition(LiveActorContext actor) {
                MobDefinition content = contentDefinition(actor);
                if (content == null) throw new IllegalStateException("content definition disappeared: " + actor.id());
                var groups = content.actions().stream().anyMatch(a -> NativeCrossbows.matches(a) || a.id().equals("arrow"))
                        ? Set.of("dndturn:native_archers") : Set.<String>of();
                var grants = new java.util.ArrayList<EffectDefinition.Grant>();
                grants.add(new EffectDefinition.Grant(ACTION, 1));
                if (content.actions().stream().anyMatch(a -> a.activation() == MobAction.Activation.JUMP))
                    grants.add(new EffectDefinition.Grant(JUMP, 1));
                if (content.senses().sound() && content.actions().stream().anyMatch(a -> a.id().equals("sniff")))
                    grants.add(new EffectDefinition.Grant(SNIFF, 1));
                if (content.passives().contains(MobDefinition.Trait.PHASING))
                    grants.add(new EffectDefinition.Grant(MobTurnEffects.PHASE_END, 1));
                if (MobTurnEffects.applies(content)) grants.add(new EffectDefinition.Grant(MobTurnEffects.READY, 1));
                if (content.actions().stream().anyMatch(a -> a.activation() == MobAction.Activation.BONUS))
                    grants.add(new EffectDefinition.Grant(BONUS, 1));
                return new ActorDefinition(ACTOR, 1, groups, new FactSlice(Map.of(), Map.of()),
                    grants,
                    ActorDefinition.Classification.unspecified(), Map.of());
            }
        });
        AiDefinitions.register(ACTOR, 1, new AiDefinition(ACTOR, 1, "dndturn:mob_action", Set.of(),
            AiDefinition.TargetPreference.VISIBLE_PLAYERS_OR_HOSTILE_ACTORS,
            AiDefinition.Positioning.GROUND_OPPORTUNITY, AiDefinition.ResourcePreference.CONSERVATIVE,
            AiDefinition.RiskPreference.AUDITED_OPPORTUNITIES_ONLY, ActorFacts.DECISION,
            new AiDefinition.Provenance(AiDefinition.Source.EXPLICIT_PROVIDER, ACTOR, 1,
                "content mob action table; bounded attacks/areas/summons")));
        AiPlanner.register("dndturn:mob_action", ContentMobActions::plan);
    }

    private record Choice(ActionIntent intent, double benefit, long sequence, boolean preferred, int recharge, double move) {
        static final Comparator<Choice> ORDER = Comparator.comparingLong(Choice::sequence).reversed()
                .thenComparing(Comparator.comparingDouble(Choice::benefit).reversed())
                .thenComparing(c -> !c.preferred()).thenComparingInt(Choice::recharge)
                .thenComparingDouble(Choice::move).thenComparing(c -> c.intent().behaviorId())
                .thenComparing(c -> c.intent().parameters().getOrDefault(ACTION_PARAM, ""))
                .thenComparing(c -> c.intent().target().entity());
    }

    private static AiPlanner.Decision plan(cc.sighs.dndturn.domain.ai.AiDecisionContext context) {
        var targets = new java.util.HashMap<UUID, PerceptionSnapshot.ObservedActor>();
        for (var t : context.perception().actors())
            if (t.visible() && t.nativeAttackable() && context.hostile().contains(t.id())) targets.put(t.id(), t);
        Choice best = null;
        for (var option : context.options()) {
            var target = targets.get(option.target());
            if (!option.available() || target == null) continue;
            var intent = option.intent();
            var action = actionFor(context.mob(), intent);
            double gap = Math.sqrt(target.bodyGapSquared());
            double move = option.approach() ? Math.max(0.5, gap - (action == null ? 1 : action.maximumRange())) : 0;
            int recharge = 0;
            double value;
            if (action != null) {
                recharge = action.rechargeMin();
                value = expected(action);
                if (!action.combo().isEmpty()) {
                    value = 0;
                    for (String id : action.combo())
                        value += expected(context.mob().actions().stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow());
                }
                if (action.kind() == MobAction.Kind.SPECIAL) value = switch (action.id()) {
                    case "drink", "close", "open" -> 100;
                    case "teleport", "jump" -> 50;
                    case "mirror" -> 15;
                    default -> 12;
                };
                if (action.kind() == MobAction.Kind.SUMMON) value = 4 * action.summonCount();
                if (action.condition() != null) {
                    var known = context.runtime().memory().known(target.id(), context.runtime().round());
                    value += known != null && known.observedRound() < context.runtime().round()
                            ? Math.min(20, action.durationRounds()) : 3;
                }
                if (option.areaBenefit() != 0) value += Math.max(1, value) * option.areaBenefit();
                if (value < 0) continue;
                if (action.reach() > 0 && !option.approach()) value += 5;
                if (!action.combo().isEmpty() && !option.approach()) value += 30;
                if (action.id().equals("fang_line") && gap <= .5) value += 8;
                if (action.id().equals("tail") && !option.approach() && target.distanceSquared() >= 9) value += 35;
                if (action.id().equals("acid_breath") && gap <= 2) value *= .25;
                if (action.id().equals("sonic_boom") && !option.approach() && gap > 1) value += 10;
                if (action.range() > 0 && gap > action.range()) value *= .6;
            } else if (option.binding().id().equals(cc.sighs.dndturn.platform.server.action.EquippedRanged.ID)) {
                value = 10;
            } else if (option.semantics().contains(AiAffordance.DAMAGE)) {
                value = 1;
            } else continue;
            var choice = new Choice(intent, value - move, target.evidence().sequence(), target.currentTarget(), recharge, move);
            if (best == null || Choice.ORDER.compare(choice, best) < 0) best = choice;
        }
        if (best != null) return new AiPlanner.Propose(best.intent());
        if (context.actionAvailable() && context.runtime().round() > 1 && targets.isEmpty()) {
            for (var option : context.options())
                if (option.available() && SNIFF.equals(option.binding().id())) return new AiPlanner.Propose(option.intent());
        }
        if (context.movementOpportunity() != null)
            return new AiPlanner.Propose(context.movementOpportunity());
        return new AiPlanner.EndTurn("NO_LEGAL_CANDIDATE");
    }

    private static double expected(MobAction action) {
        double damage = action.damage().stream().mapToDouble(part ->
                part.flatBonus() + part.dice() * (part.sides() + 1) / 2.0).sum();
        if (action.kind() != MobAction.Kind.ATTACK) return damage;
        return damage * Math.clamp((21 + action.attackBonus() - 12) / 20.0, .05, .95);
    }

    private static boolean supported(MobAction action) {
        return action.activation() != MobAction.Activation.FOLLOW_UP
                && !NativeCrossbows.matches(action) && !action.id().equals("arrow");
    }

    static MobDefinition contentDefinition(LiveActorContext actor) {
        var runtime = ServerRuntime.existingEncounter(actor.level().getServer());
        var encounter = runtime == null ? null : runtime.encounterOf(actor.id());
        return runtime == null ? null : runtime.actorStates().content().configuredMob(encounter, actor.body());
    }

    private static final class Adapter extends MonsterProjectiles {
        Adapter(AbilityDefinition definition) { super(definition); }

        private boolean granted(MobAction action) {
            if (action.id().equals("sniff")) return id().equals(SNIFF) && action.kind() == MobAction.Kind.SPECIAL
                    && action.activation() == MobAction.Activation.MAIN;
            return supported(action) && id().equals(switch (action.activation()) {
                case JUMP -> JUMP;
                case BONUS -> BONUS;
                default -> ACTION;
            });
        }

        @Override
        public int areaBenefit(LiveActorContext actor, ActionIntent intent, List<PerceptionSnapshot.ObservedActor> visible) {
            var definition = contentDefinition(actor);
            var action = actionFor(definition, intent);
            if (action == null || !(actor.level().getEntity(intent.target().entity()) instanceof LivingEntity target)) return 0;
            var burst = switch (action.id()) {
                case "wither_head" -> "wither_burst";
                case "blue_wither_head" -> "blue_burst";
                case "fireball" -> "burst";
                default -> null;
            };
            if (burst != null)
                action = definition.actions().stream().filter(a -> burst.equals(a.id())).findFirst().orElse(action);
            if (action.shape() == MobAction.Shape.SINGLE) return 0;
            var geometry = AttackGeometry.aim(actor.body(), actor.body().position(), target, action);
            int benefit = 0;
            for (var sample : visible) {
                if (sample.id().equals(target.getUUID())
                        || !(actor.level().getEntity(sample.id()) instanceof LivingEntity other)
                        || !other.isAlive() || !geometry.hits(other, target)) continue;
                if (sample.evidence().relations().contains(PerceptionSnapshot.Relation.HOSTILE)) benefit++;
                else if (action.creatures()) benefit -= 2;
            }
            return benefit;
        }

        @Override
        public List<ActionIntent> candidates(LiveActorContext actor,
                cc.sighs.dndturn.domain.ability.AbilityBinding binding, ActionIntent.Target target) {
            var definition = contentDefinition(actor);
            if (definition == null) return List.of();
            var source = binding.source();
            return definition.actions().stream().filter(this::granted)
                    .map(a -> new ActionIntent(binding.id(), binding.version(), source.hand(), binding.kind(),
                            target, source.item(), source, null, CombatRules.RULES_REVISION, Map.of(ACTION_PARAM, a.id())))
                    .toList();
        }

        @Override
        public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
            MobDefinition def = contentDefinition(actor);
            MobAction action = actionFor(def, intent);
            if (action == null || !granted(action)) return "unknown content action";
            if (id().equals(SNIFF))
                return def.senses().sound() && actor.state().runtime().effects().values().stream()
                        .noneMatch(e -> e.definition().equals(SCENT)) ? null : "scent pending";
            if (action.kind() == MobAction.Kind.SUMMON && !(actor.level().getEntity(intent.target().entity()) instanceof ServerPlayer))
                return "summon requires a player opponent";
            if (action.id().equals("trident") && !actor.body().getMainHandItem().is(net.minecraft.world.item.Items.TRIDENT))
                return "held trident required";
            if (action.id().equals("blue_wither_head") && !blueReady(actor)) return "blue skull not charged";
            if (action.kind() == MobAction.Kind.CHANNEL && ChannelledAttack.active(actor.state()))
                return "already concentrating";
            if (actor.state().persistent().resources().getOrDefault(action.rechargeKey(), 0.0) > 0)
                return "action requires recharge";
            Entity raw = actor.level().getEntity(intent.target().entity());
            if (!(raw instanceof LivingEntity target) || !target.isAlive()
                || !state.members().containsKey(target.getUUID()) || action.kind() != MobAction.Kind.SUMMON
                    && !actor.body().hasLineOfSight(target)) return "content target unavailable";
            if (!MobSpecials.available(actor, target, state, action)) return "special action unavailable";
            return null;
        }

        @Override
        public int approachRadius() { return 6; }

        @Override
        public boolean canExecute(LiveActorContext actor, ActionIntent intent, net.minecraft.world.phys.Vec3 feet) {
            if (id().equals(SNIFF)) return intent.target().kind() == ActionIntent.TargetKind.SELF;
            Entity raw = actor.level().getEntity(intent.target().entity());
            MobAction action = actionFor(contentDefinition(actor), intent);
            return action != null && raw instanceof LivingEntity living && living.isAlive()
                && (action.kind() == MobAction.Kind.SPECIAL || AttackGeometry.aim(actor.body(), feet, living, action).reaches(living));
        }

        @Override
        public cc.sighs.dndturn.domain.ability.GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
            return null;
        }

        @Override
        public void start(ActionExecutionCoordinator actions, LiveActorContext actor,
                          ActionExecutionCoordinator.Execution execution) {
            actions.beginStep(actor.body(), execution);
            MobDefinition def = contentDefinition(actor);
            MobAction action = actionFor(def, execution.snapshot().intent());
            if (def == null || action == null) throw new IllegalStateException("content action disappeared");
            LOGGER.debug("content action start actor={} action={}", actor.id(), action.id());
            if (id().equals(SNIFF)) {
                var states = ServerRuntime.encounters(actor.level().getServer()).actorStates();
                var revision = states.state(actor.id()).revision();
                var effect = new cc.sighs.dndturn.domain.effect.EffectInstance(UUID.randomUUID(),
                        execution.actionOperation(), SCENT, 1, 2, revision + 1, 1, actor.id(), SNIFF);
                states.command(actor, new cc.sighs.dndturn.domain.actor.ActorStates.Command(UUID.randomUUID(),
                        actor.id(), revision, List.of(new cc.sighs.dndturn.domain.actor.ActorStates.Apply(effect)),
                        execution.actionOperation()));
                actions.finishAction(actor.body(), execution, OperationRecord.Outcome.COMPLETED, "action=sniff");
                return;
            }
            LivingEntity target = (LivingEntity) actor.level().getEntity(execution.snapshot().intent().target().entity());
            if (action.rechargeMin() > 0) {
                var current = actor.state();
                var key = new cc.sighs.dndturn.domain.fact.ResourceKey(action.rechargeKey());
                var debit = new cc.sighs.dndturn.domain.actor.ActorStates.Resource(key, 1,
                        !current.persistent().resources().containsKey(key.id()));
                ServerRuntime.encounters(actor.level().getServer()).actorStates().command(actor,
                        new cc.sighs.dndturn.domain.actor.ActorStates.Command(execution.actionOperation(),
                                actor.id(), current.revision(), List.of(debit)));
            }
            String detail;
            if (action.kind() == MobAction.Kind.SPECIAL) {
                var state = ServerRuntime.encounters(actor.level().getServer()).state(execution.snapshot().encounterId());
                boolean applied = MobSpecials.execute(actor, target, state, action);
                if (applied) MobSpecials.spellCast(actor, target, execution, action, actions.roundTicks(execution));
                if (!applied) execution.recordOutcome(OperationRecord.Outcome.PARTIAL);
                detail = "action=" + action.id() + " applied=" + applied;
            } else if (MonsterProjectiles.projectile(action)) {
                detail = launch(actions, actor, execution, target, action);
            } else if (action.kind() == MobAction.Kind.CHANNEL) {
                ChannelledAttack.begin(actor, target, execution, action);
                detail = "channel=" + action.id();
            } else if (action.kind() == MobAction.Kind.SUMMON) {
                detail = summon(actions, actor, execution, target, action);
            } else if (action.kind() == MobAction.Kind.SAVE_AREA) {
                detail = area(actions, actor, execution, target, action);
            } else {
                detail = attack(actions, actor, execution, target, action, def);
            }
            actions.finishAction(actor.body(), execution, OperationRecord.Outcome.COMPLETED, detail);
        }

        @Override
        public void tick(ActionExecutionCoordinator actions, LiveActorContext actor,
                         ActionExecutionCoordinator.Execution execution) {
            throw new IllegalStateException("synchronous content mob action");
        }
    }

    private static String attack(ActionExecutionCoordinator actions, LiveActorContext actor,
                                 ActionExecutionCoordinator.Execution execution, LivingEntity target,
                                 MobAction action, MobDefinition definition) {
        var sequence = action.combo().isEmpty() ? List.of(action.id()) : action.combo();
        int attempts = 0;
        for (var id : sequence) {
            var strike = definition.actions().stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
            if (!actions.legalDamageTarget(execution, target, false) || !actor.body().hasLineOfSight(target)
                    || !AttackGeometry.aim(actor.body(), actor.body().position(), target, strike).reaches(target)) break;
            boolean pack = definition.passives().contains(MobDefinition.Trait.PACK_TACTICS)
                    && adjacentAlly(actor, execution, target);
            var trace = actions.damage(actor, execution, target, strike, pack);
            attempts++;
            if (trace == null) break;
            if (strike.id().equals("gore") && trace.hit() && trace.vanillaAccepted() && target.isAlive()
                    && actions.legalDamageTarget(execution, target, false))
                MobSpecials.gore(actor, target, execution, definition);
            if (definition.passives().contains(MobDefinition.Trait.STABILIZING_VENOM)) {
                var survival = trace.evidence().survival();
                if (survival != null && survival.stabilizedByVenom() && trace.vanillaAccepted()
                        && target.isAlive() && target.getHealth() == 1) {
                    var runtime = ServerRuntime.encounters(actor.level().getServer());
                    var states = runtime.actorStates();
                    var victim = states.state(target.getUUID());
                    var effect = new cc.sighs.dndturn.domain.effect.EffectInstance(UUID.randomUUID(),
                            trace.operationId(), VENOM, 1, strike.durationRounds(), victim.revision() + 1, 1, actor.id(), ACTION);
                    states.command(states.context(target), new cc.sighs.dndturn.domain.actor.ActorStates.Command(
                            UUID.randomUUID(), target.getUUID(), victim.revision(),
                            List.of(new cc.sighs.dndturn.domain.actor.ActorStates.Apply(effect)), trace.operationId()));
                }
            } else if (trace.hit() && (trace.evidence().save() == null || !trace.evidence().save().success()))
                applyCondition(actions, execution, target, strike);
        }
        return "action=" + action.id() + " attacks=" + attempts;
    }

    private static boolean adjacentAlly(LiveActorContext actor, ActionExecutionCoordinator.Execution execution,
                                        LivingEntity target) {
        var runtime = ServerRuntime.encounters(actor.level().getServer());
        for (UUID id : runtime.state(execution.snapshot().encounterId()).members().keySet()) {
            if (id.equals(actor.id()) || id.equals(target.getUUID())) continue;
            if (actor.level().getEntity(id) instanceof Mob ally && ally.isAlive()
                    && ally.getType() == actor.body().getType() && !runtime.actorStates().incapacitated(id)
                    && BodyDistance.squared(ally.getBoundingBox(), target.getBoundingBox()) <= 1) return true;
        }
        return false;
    }

    public static String area(ActionExecutionCoordinator actions, LiveActorContext actor,
                              ActionExecutionCoordinator.Execution execution, LivingEntity center, MobAction action) {
        var geometry = AttackGeometry.aim(actor.body(), actor.body().position(), center, action);
        var state = ServerRuntime.encounters(actor.level().getServer()).state(execution.snapshot().encounterId());
        if (action.id().equals("fang_line") && !MobSpecials.fangs(actor, geometry, state)) {
            execution.recordOutcome(OperationRecord.Outcome.PARTIAL);
            return "action=fang_line spawn failed";
        }
        int affected = 0;
        for (UUID id : state.order()) {
            if (!(actor.level().getEntity(id) instanceof LivingEntity target)
                    || !actions.legalDamageTarget(execution, target, action.creatures())) continue;
            var pos = target.getBoundingBox().getCenter();
            if (!state.region().containsPoint(pos.x, pos.y, pos.z) || !geometry.hits(target, center)) continue;
            if (affected >= 60) { execution.recordOutcome(OperationRecord.Outcome.PARTIAL); break; }
            if (!action.damage().isEmpty() || action.saveAbility() != null) {
                var trace = actions.damage(actor, execution, target, action, false);
                if (trace == null) break;
                if (trace.evidence().save() == null || !trace.evidence().save().success())
                    applyCondition(actions, execution, target, action);
            } else applyCondition(actions, execution, target, action);
            affected++;
        }
        return "action=" + action.id() + " affected=" + affected;
    }

    private static void applyCondition(ActionExecutionCoordinator actions, ActionExecutionCoordinator.Execution execution,
                                       LivingEntity target, MobAction action) {
        if (action.condition() == null || !target.isAlive()) return;
        var def = actions.mobDefinition(execution.snapshot().encounterId(), target);
        if (def != null && def.conditionImmunities().contains(action.condition())) return;
        var effect = switch (action.condition()) {
            case "wither" -> MobEffects.WITHER;
            case "hunger" -> MobEffects.HUNGER;
            case "slowed" -> MobEffects.SLOWNESS;
            case "weakness" -> MobEffects.WEAKNESS;
            case "poisoned" -> MobEffects.POISON;
            case "mining_fatigue" -> MobEffects.MINING_FATIGUE;
            case "levitating" -> MobEffects.LEVITATION;
            case "blinded" -> MobEffects.BLINDNESS;
            default -> null;
        };
        int duration = Math.multiplyExact(actions.roundTicks(execution), Math.max(1, action.durationRounds()));
        if (effect == null || !target.addEffect(new MobEffectInstance(effect, duration,
                action.condition().equals("mining_fatigue") ? 2 : 0))) execution.recordOutcome(OperationRecord.Outcome.PARTIAL);
    }

    private static String summon(ActionExecutionCoordinator actions, LiveActorContext actorContext,
                                  ActionExecutionCoordinator.Execution execution, LivingEntity target, MobAction action) {
        LivingEntity actor = actorContext.body();
        if (action.summonId() == null || action.summonCount() <= 0) return "action=" + action.id() + " no summon";
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(
            net.minecraft.resources.Identifier.parse(action.summonId())).orElse(null);
        if (type == null) return "action=" + action.id() + " unknown summon " + action.summonId();
        var runtime = ServerRuntime.existingEncounter(actor.level().getServer());
        var encounter = runtime == null ? null : runtime.encounterOf(actorContext.id());
        if (!(target instanceof ServerPlayer owner) || encounter == null || !encounter.equals(runtime.encounterOf(owner.getUUID())))
            throw new IllegalStateException("summon requires the bound enemy player");
        var level = actorContext.level();
        var region = runtime.state(encounter).region();
        int count = 0;
        for (int i = 0; i < action.summonCount(); i++) {
            double angle = 2 * Math.PI * i / action.summonCount();
            var point = actor.position().add(Math.cos(angle) * action.range(), 0, Math.sin(angle) * action.range());
            var pos = net.minecraft.core.BlockPos.containing(point);
            if (!level.hasChunkAt(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || !region.containsPoint(point.x, point.y, point.z)) continue;
            Entity entity = type.create(level, net.minecraft.world.entity.EntitySpawnReason.MOB_SUMMONED);
            if (!(entity instanceof Mob mob)) continue;
            mob.snapTo(point.x, point.y, point.z, actor.getYRot(), 0);
            if (mob instanceof net.minecraft.world.entity.monster.Vex vex && actor instanceof Mob summoner) {
                vex.setOwner(summoner);
                vex.setNoGravity(true);
            }
            if (!level.noCollision(mob) || !level.addFreshEntity(mob)) continue;
            actions.joinGeneratedMob(owner, mob, execution);
            if (mob.canAttack(owner)) mob.setTarget(owner);
            count++;
        }
        if (count != action.summonCount()) execution.recordOutcome(OperationRecord.Outcome.PARTIAL);
        return "action=" + action.id() + " summoned=" + count;
    }

    private static MobAction actionFor(MobDefinition definition, ActionIntent intent) {
        if (definition == null) return null;
        String id = intent.parameters().get(ACTION_PARAM);
        return definition.actions().stream().filter(a -> a.id().equals(id)).findFirst().orElse(null);
    }
}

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
import net.minecraft.world.phys.AABB;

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

    private static final EffectDefinition VENOM = new EffectDefinition("dndturn:paralyzing_venom", 1,
            EffectDefinition.Clock.TURN_END, EffectDefinition.Stacking.REJECT, 1, false, true, List.of(), List.of(),
            Set.of("dndturn:incapacitated", "dndturn:poisoned", "dndturn:paralyzed"),
            EffectDefinition.InstancePolicy.SINGLE_PER_TARGET, EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.KEEP);

    private ContentMobActions() {}

    public static void register() {
        cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry.effects().register(VENOM);
        NativeCrossbows.register();
        ChannelledAttack.register();
        cc.sighs.dndturn.platform.server.action.ArrowConditions.register();
        AbilityExecutors.register(DEFINITION, new Adapter(), new Adapter());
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
                var groups = content.actions().stream().anyMatch(NativeCrossbows::matches)
                        ? Set.of("dndturn:native_archers") : Set.<String>of();
                return new ActorDefinition(ACTOR, 1, groups, new FactSlice(Map.of(), Map.of()),
                    List.of(new EffectDefinition.Grant(ACTION, 1)),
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

    private static AiPlanner.Decision plan(cc.sighs.dndturn.domain.ai.AiDecisionContext context) {
        if (!context.actionAvailable()) return new AiPlanner.EndTurn("NO_ACTION");
        MobDefinition definition = context.mob();
        if (definition == null) {
            LOGGER.warn("content AI missing definition for {}", context.actor().actor());
            return nativeFallback(context, "NO_CONTENT_DEFINITION");
        }
        var target = context.perception().actors().stream()
            .filter(t -> t.visible() && t.nativeAttackable() && context.hostile().contains(t.id()))
            .min(Comparator.comparingDouble(PerceptionSnapshot.ObservedActor::distanceSquared)
                .thenComparing(PerceptionSnapshot.ObservedActor::id)).orElse(null);
        if (target == null) return nativeFallback(context, "NO_TARGET");
        if (context.options().stream().anyMatch(o -> o.target().equals(target.id()) && o.available()
                && o.binding().id().equals(cc.sighs.dndturn.platform.server.action.EquippedRanged.ID)))
            return nativeFallback(context, "EQUIPPED_RANGED");
        double distance = Math.sqrt(target.bodyGapSquared());
        var previous = context.runtime().memory().known(target.id(), context.runtime().round());
        // Prefer an available debuff against a previously observed target before repeating a channel.
        var action = definition.actions().stream()
                .filter(a -> previous != null && previous.observedRound() < context.runtime().round()
                        && a.kind() == MobAction.Kind.SAVE_AREA && a.condition() != null && a.damage().isEmpty()
                        && !context.depleted().contains(a.id()) && distance <= a.maximumRange())
                .findFirst().orElseGet(() -> choose(definition, distance, context.depleted()));
        if (action != null) {
            var option = context.options().stream()
                .filter(o -> o.target().equals(target.id()) && o.available() && o.binding().id().equals(ACTION))
                .findFirst().orElse(null);
            var binding = option == null ? context.actor().abilities().stream()
                .filter(b -> b.id().equals(ACTION) && b.version() == 1).findFirst().orElse(null) : null;
            if (option != null || binding != null) {
                var source = option != null ? option.binding().source() : binding.source();
                var targetIntent = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY, context.dimension(),
                    target.id(), null, -1, 0, 0, 0);
                LOGGER.debug("content AI {} -> {} on {}", definition.id(), action.id(), target.id());
                return new AiPlanner.Propose(new ActionIntent(ACTION, 1, source.hand(),
                    ActionIntent.Capability.USE_ITEM, targetIntent, source.item(),
                    source, null, CombatRules.RULES_REVISION,
                    Map.of(ACTION_PARAM, action.id())));
            }
        }
        return nativeFallback(context, action == null ? "NO_CONTENT_IN_RANGE" : "NO_CONTENT_OPTION");
    }

    /** Keep vanilla adapters usable when the content table has no usable action at this distance. */
    private static AiPlanner.Decision nativeFallback(cc.sighs.dndturn.domain.ai.AiDecisionContext context, String reason) {
        var option = context.options().stream()
            .filter(o -> o.available() && !o.binding().id().equals(ACTION))
            .filter(o -> o.semantics().contains(AiAffordance.DAMAGE) || o.semantics().contains(AiAffordance.CONTROL)
                || o.semantics().contains(AiAffordance.DEBUFF)).findFirst().orElse(null);
        if (option != null) {
            var target = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY, context.dimension(),
                option.target(), null, -1, 0, 0, 0);
            return new AiPlanner.Propose(option.binding().invocation(target));
        }
        if (context.movementOpportunity() != null) return new AiPlanner.Propose(context.movementOpportunity());
        return new AiPlanner.EndTurn(reason);
    }

    private static boolean supported(MobAction action) {
        return action.kind() == MobAction.Kind.ATTACK && !NativeCrossbows.matches(action) || action.kind() == MobAction.Kind.SAVE_AREA
            || action.kind() == MobAction.Kind.SUMMON || action.kind() == MobAction.Kind.CHANNEL;
    }

    static MobDefinition contentDefinition(LiveActorContext actor) {
        var runtime = ServerRuntime.existingEncounter(actor.level().getServer());
        var encounter = runtime == null ? null : runtime.encounterOf(actor.id());
        return runtime == null ? null : runtime.actorStates().content().configuredMob(encounter, actor.body());
    }

    static MobAction choose(MobDefinition definition, double distance, Set<String> depleted) {
        var ready = definition.actions().stream().filter(ContentMobActions::supported)
                .filter(a -> !depleted.contains(a.id())).toList();
        return ready.stream().filter(a -> distance <= a.maximumRange()).findFirst()
                .orElseGet(() -> ready.stream().filter(a -> a.kind() != MobAction.Kind.SUMMON)
                        .max(Comparator.comparingDouble(MobAction::maximumRange)).orElse(null));
    }

    private static final class Adapter extends MinecraftAbilityAdapter {
        Adapter() { super(DEFINITION); }

        @Override
        public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
            MobDefinition def = contentDefinition(actor);
            MobAction action = actionFor(def, intent);
            if (action == null || !supported(action)) return "unknown content action";
            if (action.kind() == MobAction.Kind.CHANNEL && ChannelledAttack.active(actor.state()))
                return "already concentrating";
            if (actor.state().persistent().resources().getOrDefault(action.rechargeKey(), 0.0) > 0)
                return "action requires recharge";
            Entity raw = actor.level().getEntity(intent.target().entity());
            if (!(raw instanceof LivingEntity target) || !target.isAlive()
                || !state.members().containsKey(target.getUUID()) || action.kind() != MobAction.Kind.SUMMON
                    && !actor.body().hasLineOfSight(target)) return "content target unavailable";
            return null;
        }

        @Override
        public int approachRadius() { return 6; }

        @Override
        public boolean canExecute(LiveActorContext actor, ActionIntent intent, net.minecraft.world.phys.Vec3 feet) {
            Entity raw = actor.level().getEntity(intent.target().entity());
            MobAction action = actionFor(contentDefinition(actor), intent);
            return action != null && raw instanceof LivingEntity living && living.isAlive()
                && (action.kind() == MobAction.Kind.SUMMON || BodyDistance.squared(actor.body().getBoundingBox().move(feet.subtract(actor.body().position())), living.getBoundingBox()) <= action.maximumRange() * action.maximumRange());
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
            if (action.kind() == MobAction.Kind.CHANNEL) {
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
                    || Math.sqrt(BodyDistance.squared(actor.body().getBoundingBox(), target.getBoundingBox())) > strike.maximumRange()) break;
            boolean pack = definition.passives().contains(MobDefinition.Trait.PACK_TACTICS)
                    && adjacentAlly(actor, execution, target);
            var trace = actions.damage(actor, execution, target, strike, pack);
            attempts++;
            if (trace == null) break;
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
        var origin = actor.body().getBoundingBox().getCenter();
        var point = center.getBoundingBox().getCenter();
        var direction = point.subtract(origin).normalize();
        var end = origin.add(direction.scale(action.range()));
        var box = action.shape() == MobAction.Shape.LINE ? new AABB(origin, end).inflate(action.radius())
                : center.getBoundingBox().inflate(action.radius());
        var state = ServerRuntime.encounters(actor.level().getServer()).state(execution.snapshot().encounterId());
        int affected = 0;
        for (UUID id : state.order()) {
            if (!(actor.level().getEntity(id) instanceof LivingEntity target)
                    || !actions.legalDamageTarget(execution, target, action.creatures())) continue;
            var pos = target.getBoundingBox().getCenter();
            if (!box.contains(pos) || !state.region().containsPoint(pos.x, pos.y, pos.z)) continue;
            boolean inside = switch (action.shape()) {
                case SINGLE -> target == center;
                case SPHERE -> pos.distanceToSqr(point) <= action.radius() * action.radius();
                case LINE -> {
                    var delta = pos.subtract(origin);
                    double along = delta.dot(direction);
                    yield along >= 0 && along <= action.range()
                            && delta.subtract(direction.scale(along)).lengthSqr() <= action.radius() * action.radius();
                }
            };
            if (!inside) continue;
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

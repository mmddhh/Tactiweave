package cc.sighs.twclassical.mobs.server.ghast;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.ActionCost;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.actor.ActorDefinition;
import cc.sighs.tactiweave.domain.ai.AiDefinition;
import cc.sighs.tactiweave.domain.ai.AiPlanner;
import cc.sighs.tactiweave.domain.ai.PerceptionSnapshot;
import cc.sighs.tactiweave.domain.effect.EffectDefinition;
import cc.sighs.tactiweave.domain.fact.ActorFacts;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.tactiweave.platform.server.action.AbilityExecutors;
import cc.sighs.tactiweave.platform.server.action.MinecraftAbilityAdapter;
import cc.sighs.tactiweave.platform.server.actor.ActorDefinitions;
import cc.sighs.tactiweave.platform.server.character.SaveService;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.ai.AiDefinitions;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import cc.sighs.tactiweave.domain.resolution.RuleResolver;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.phys.AABB;

/** Audited Ghast fireball: one ranged attack, then a radius-6 DEX save for force damage. */
public final class GhastAbilities {
    public static final String FIREBALL = "dndturn:ghast_fireball";
    private GhastAbilities() {}

    private static AbilityDefinition definition() {
        return new AbilityDefinition(FIREBALL, 1, "Ghast fireball", ActionIntent.Capability.USE_ITEM,
            Set.of(ActionIntent.TargetKind.ENTITY), AbilityDefinition.Activation.MANUAL, ActionCost.USE,
            RuleFacts.AVAILABILITY, FIREBALL,
            AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
            cc.sighs.tactiweave.domain.ability.AbilityDefinition.Learning.UNAVAILABLE);
    }

    private static final AbilityDefinition DEFINITION = definition();

    public static void register() {
        var definition = DEFINITION;
        var executor = new Fireball();
        AbilityExecutors.register(definition, executor, executor);
        ActorDefinitions.register(new ActorDefinitions.Provider() {
            public String id() { return "dndturn:ghast"; }
            public int priority() { return 0; }
            public boolean matches(LiveActorContext actor) { return actor.body() instanceof Ghast; }
            public ActorDefinition definition(LiveActorContext actor) {
                return new ActorDefinition(id(), 1, Set.of(), new FactSlice(java.util.Map.of(), java.util.Map.of()),
                    List.of(new EffectDefinition.Grant(FIREBALL, 1)), ActorDefinition.Classification.unspecified(), java.util.Map.of());
            }
        });
        AiPlanner.register(FIREBALL, context -> {
            if (!context.actionAvailable()) return new AiPlanner.EndTurn("NO_ACTION");
            var target = context.perception().actors().stream()
                .filter(t -> t.visible() && t.nativeAttackable() && context.hostile().contains(t.id()))
                .filter(t -> context.options().stream().anyMatch(o -> o.target().equals(t.id())
                    && o.available() && o.binding().id().equals(FIREBALL)))
                .min(Comparator.comparingDouble(PerceptionSnapshot.ObservedActor::distanceSquared)
                    .thenComparing(PerceptionSnapshot.ObservedActor::id));
            if (target.isEmpty()) return context.movementOpportunity() == null ? new AiPlanner.EndTurn("NO_TARGET")
                : new AiPlanner.Propose(context.movementOpportunity());
            var option = context.options().stream()
                .filter(o -> o.target().equals(target.get().id()) && o.available()
                    && o.binding().id().equals(FIREBALL)).findFirst().orElseThrow();
            return new AiPlanner.Propose(option.binding().invocation(new ActionIntent.Target(
                ActionIntent.TargetKind.ENTITY, context.dimension(), target.get().id(), null, -1, 0, 0, 0)));
        });
        AiDefinitions.register("dndturn:ghast", 1, new AiDefinition("dndturn:ghast", 1, FIREBALL, Set.of(),
            AiDefinition.TargetPreference.VISIBLE_PLAYERS_OR_HOSTILE_ACTORS, AiDefinition.Positioning.MOVEMENT_OPPORTUNITY,
            AiDefinition.ResourcePreference.CONSERVATIVE, AiDefinition.RiskPreference.AUDITED_OPPORTUNITIES_ONLY,
            ActorFacts.DECISION, new AiDefinition.Provenance(AiDefinition.Source.EXPLICIT_PROVIDER,
            "dndturn:ghast", 1, "Minecraft 26.1 / NeoForge 26.1.2.84 audited Ghast fireball")));
    }

    private static final class Fireball extends MinecraftAbilityAdapter {
        Fireball() { super(DEFINITION); }

        @Override
        public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return null; }

        @Override
        public String unavailable(LiveActorContext actor, ActionIntent intent, cc.sighs.tactiweave.domain.encounter.StateView state) {
            if (!(actor.body() instanceof Ghast ghast)) return "not a Ghast";
            Entity raw = actor.level().getEntity(intent.target().entity());
            if (!(raw instanceof LivingEntity target) || !target.isAlive()
                || !state.members().containsKey(target.getUUID()) || !ghast.hasLineOfSight(target)
                || ghast.distanceToSqr(target) > 60 * 60) return "Ghast target unavailable";
            return null;
        }

        @Override
        public boolean canExecute(LiveActorContext actor, ActionIntent intent, net.minecraft.world.phys.Vec3 feet) {
            Entity raw = actor.level().getEntity(intent.target().entity());
            return raw instanceof LivingEntity living && living.isAlive() && living.distanceToSqr(feet) <= 60 * 60;
        }

        @Override
        public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
            actions.worldOutcome(() -> fireball(actions, actor, execution));
        }

        private void fireball(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
            actions.beginStep(actor.body(), execution);
            LivingEntity target = (LivingEntity) actor.level().getEntity(execution.snapshot().intent().target().entity());
            var center = target.position();
            var ghast = (Ghast) actor.body();
            int attack = 4;
            var service = ServerRuntime.encounters(actor.level().getServer());
            var content = java.util.Objects.requireNonNull(
                service.contentCache().find(
                    service.encounterOf(actor.body().getUUID())), "Ghast encounter content");
            var random = service.combat().random(service.encounterOf(actor.body().getUUID()));
            var defenseFacts = service.actorStates().snapshots().defense(target);
            int ac = RuleResolver.armorClass(defenseFacts);
            var roll = cc.sighs.tactiweave.domain.resolution.CombatRules.rollAttack(random,
                cc.sighs.tactiweave.domain.resolution.CombatRules.RollMode.NORMAL, ac, attack);
            // Fix the epicenter and candidates before the first write. Native death cannot cancel stage two.
            var affectedTargets = actor.level().getEntitiesOfClass(LivingEntity.class, AABB.ofSize(center, 12, 12, 12),
                e -> e.isAlive() && e != ghast && e.position().distanceToSqr(center) <= 36).stream()
                .sorted(Comparator.comparing(LivingEntity::getUUID)).toList();
            if (affectedTargets.size() > 62) throw new IllegalStateException("Ghast target budget exceeded");
            var results = new java.util.ArrayList<cc.sighs.tactiweave.domain.encounter.operation.ResolvedDamageStep>();
            results.add(actions.numericalStep(ghast, execution, target, "fire", "minecraft:fireball", "combatnexus:fire", ghast.position(), 60,
                List.of(roll.first(), roll.second()), attack, ac, roll.hit(), 6, roll.hit() ? 6 : 0,
                roll.hit() ? defend(content, target, cc.sighs.tactiweave.domain.mob.DamageType.FIRE, 6) : 0));
            for (LivingEntity affected : affectedTargets) {
                if (affected == target && !affected.isAlive()) continue;
                var save = SaveService.roll(affected, Ability.DEX, 15, FIREBALL, content, random, execution.actionOperation());
                int afterSave = save.success() ? 5 : 10;
                results.add(actions.numericalStep(ghast, execution, affected, "force", "minecraft:magic", "dndturn:force", center, 6,
                    List.of(save.die()), save.bonus(), save.dc(), save.success(), 10, afterSave,
                    defend(content, affected, cc.sighs.tactiweave.domain.mob.DamageType.FORCE, afterSave)));
            }
            var outcome = results.stream().anyMatch(r -> r.outcome() == OperationRecord.Outcome.UNKNOWN)
                ? OperationRecord.Outcome.UNKNOWN
                : results.stream().allMatch(r -> r.outcome() == OperationRecord.Outcome.COMPLETED)
                    ? OperationRecord.Outcome.COMPLETED
                    : results.stream().allMatch(r -> r.outcome() == OperationRecord.Outcome.REJECTED)
                        ? OperationRecord.Outcome.REJECTED : OperationRecord.Outcome.PARTIAL;
            actions.finishAction(ghast, execution, outcome, "Ghast fireball targets=" + results.size());
        }

        private int defend(cc.sighs.tactiweave.platform.server.character.EncounterContent content, LivingEntity target,
                cc.sighs.tactiweave.domain.mob.DamageType type, int amount) {
            var participant = content.participants().get(target.getUUID());
            String id = participant == null ? net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString()
                : participant.definitionId();
            var catalog = content.contentFor(target.getUUID());
            if (!catalog.mobs().containsKey(id)) id = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString();
            var mob = catalog.mobOrFallback(id);
            return new cc.sighs.tactiweave.domain.mob.DefenseProfile(mob.resistances(), mob.immunities(), mob.vulnerabilities()).apply(type, amount);
        }

        @Override
        public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
            throw new IllegalStateException("synchronous Ghast fireball");
        }
    }
}

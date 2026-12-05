package cc.sighs.tactiweave.domain.encounter;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.AbilityBinding;
import cc.sighs.tactiweave.domain.ability.AbilityGrant;
import cc.sighs.tactiweave.domain.ability.AbilityInvocation;
import cc.sighs.twclassical.rules.ClassicalAbilities;
import cc.sighs.tactiweave.domain.actor.ActorSnapshot;
import cc.sighs.tactiweave.domain.actor.ActorDefinition;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import cc.sighs.tactiweave.domain.resolution.CombatantSnapshot;
import cc.sighs.tactiweave.domain.resolution.EncounterInput;
import cc.sighs.tactiweave.domain.resolution.ResolutionContext;
import cc.sighs.tactiweave.domain.resolution.RuleResolver;
import cc.sighs.tactiweave.domain.ability.AbilityRegistry;
import cc.sighs.tactiweave.domain.ability.ActionCost;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.effect.EffectDefinition;
import cc.sighs.tactiweave.domain.effect.EffectInstance;
import cc.sighs.tactiweave.domain.effect.EquipmentEffects;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.domain.resolution.CombatRules;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import java.util.*;
import cc.sighs.tactiweave.domain.mob.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MobStandardizationTest {
    @Test void familyInheritanceReplacesListsAndOverlaysIndividualKeys() {
        var base = new MobTemplate<Object>("test:base", null, "base.json", "testpack",
                Map.of("actions", List.of("bite")), Map.of("speeds", Map.of("ground", 20, "swimming", 40)));
        var variant = new MobTemplate<Object>("test:variant", base.id(), "variant.json", null,
                Map.of("actions", List.of()), Map.of("speeds", Map.of("ground", 0)));
        var result = variant.resolve(Map.of(base.id(), base));
        assertEquals(Map.of("ground", 0, "swimming", 40), result.keyed().get("speeds"));
        assertEquals(List.of(), result.fields().get("actions"));
        assertEquals(Set.of("testpack"), result.packs());
        assertThrows(IllegalArgumentException.class, () -> variant.resolve(Map.of()));
        var cyclic = new MobTemplate<Object>(base.id(), variant.id(), "base.json", null, Map.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> variant.resolve(Map.of(base.id(), cyclic, variant.id(), variant)));
    }

    @Test void mixedModesShareOneExactAllowance() {
        var speeds = Map.of(MovementMode.GROUND, 20, MovementMode.SWIMMING, 40);
        var walked = new ModeMovement(speeds, Map.of(), MovementMode.GROUND, 1).spend(10);
        var swimming = walked.select(MovementMode.SWIMMING);
        assertEquals(20, swimming.remaining());
        var restored = new ModeMovement(swimming.speeds(), swimming.spent(), swimming.mode(), swimming.turns());
        var exhausted = restored.spend(20).select(MovementMode.GROUND);
        assertEquals(0, exhausted.remaining());
        assertThrows(IllegalArgumentException.class, () -> exhausted.spend(1));
        assertEquals(20, exhausted.reset().remaining());
        assertEquals(0, exhausted.dash().select(MovementMode.FLYING).remaining());
    }

    @Test void sharedAbilityKeepsEachBehaviorSource() {
        var first = new MobDefinition.Behavior("test:archer", Set.of("test:skeleton"), Set.of("test:bow"));
        var second = new MobDefinition.Behavior("test:variant", Set.of(), Set.of("test:bow"));
        var base = new FactSlice(Map.of(), Map.of());
        for (var sources : List.of(List.of(first, second), List.of(second))) {
            var actor = new ActorDefinition("test:entity", Set.of(), base, List.of(),
                ActorDefinition.Classification.unspecified(), Map.of(), sources);
            assertEquals(sources.stream().map(b -> new ActorDefinition.SourcedGrant(b.id(), "test:bow")).toList(), actor.grants());
            assertEquals(sources.contains(first), actor.groups().contains("test:skeleton"));
        }
    }

    @Test void sharedMeleeRequiresHostilityForMobsAndNeverPermitsPvp() {
        UUID actor = UUID.randomUUID(), target = UUID.randomUUID(), instance = UUID.randomUUID();
        var binding = new AbilityBinding(ClassicalAbilities.require("dndturn:intrinsic_melee"),
            AbilityGrant.nativeGrant(actor, GrantEvidence.intrinsic("test:melee", actor, instance)));
        var empty = new FactSlice(Map.of(), Map.of());
        var snapshot = new ActorSnapshot(actor, instance, new ActorDefinition("test:actor", Set.of(), empty, List.of(), ActorDefinition.Classification.unspecified(), Map.of()),
            new ActorSnapshot.Revision(UUID.randomUUID(), 0), empty, List.of(binding));
        var member = new MemberView(actor, 10, 0, 30, true, true, false, false, 0);
        var other = new MemberView(target, 9, 0, 30, true, true, false, false, 0);
        var encounter = new EncounterInput(UUID.randomUUID(), 0, EncounterPhase.ACTIVE, 1, actor, Map.of(actor, member, target, other));
        for (boolean player : List.of(false, true)) for (boolean targetPlayer : List.of(false, true))
            for (boolean hostile : List.of(false, true)) {
                var aim = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY, "minecraft:overworld", target, null, -1, 0, 0, 0);
                var intent = binding.invocation(aim);
                var world = new FactSlice(Map.of(RuleFacts.SOURCE_VALID, true, RuleFacts.NATIVE_REJECTION, "",
                    RuleFacts.IN_REACH, true, RuleFacts.ACTOR_PLAYER, player, RuleFacts.TARGET_PLAYER, targetPlayer,
                    RuleFacts.TARGET_LIVING, true, RuleFacts.DIMENSION_MATCH, true, RuleFacts.TARGET_LOADED, true,
                    RuleFacts.TARGET_DOMAIN, true, RuleFacts.TARGET_HOSTILE, hostile), Map.of());
                var context = new ResolutionContext(new CombatantSnapshot(snapshot, member), encounter,
                    new AbilityInvocation(actor, binding, intent, snapshot.revision()), world, empty, ResolutionContext.Stage.PROPOSAL);
                assertEquals(player != targetPlayer || !player && hostile, RuleResolver.resolve(context).accepted());
            }
    }

    private static EffectDefinition effect(String id) {
        return new EffectDefinition(id, EffectDefinition.Clock.EXPLICIT, EffectDefinition.Stacking.REJECT,
                1, false, true, List.of(), List.of());
    }
    @Test void typedContributionRequiresLiveEffectAndRejectsAmbiguity() {
        var registry = new EquipmentEffects(); var definition = effect("test:archery");
        var policy = new EquipmentEffects.Policy("test:arrows", EquipmentEffects.Ammunition.HELD_OR_NATIVE_ORDINARY_ARROW,
                EquipmentEffects.Consumption.NATIVE_NO_ITEM_COST);
        registry.register(definition, policy);
        assertThrows(IllegalStateException.class, () -> registry.register(definition, policy));
        var effect = new EffectInstance(UUID.randomUUID(), UUID.randomUUID(), definition, 1, 0, 1);
        assertEquals(policy, registry.resolve(List.of(effect)).orElseThrow().policy());
        assertTrue(registry.resolve(List.of()).isEmpty());
        assertTrue(registry.resolve(List.of(new EffectInstance(UUID.randomUUID(), UUID.randomUUID(),
                effect("test:unknown"), 1, 0, 1))).isEmpty());
        var other = new EffectInstance(UUID.randomUUID(), UUID.randomUUID(), definition, 1, 0, 1);
        assertThrows(IllegalStateException.class, () -> registry.resolve(List.of(effect, other)));
        registry.freeze(); assertThrows(IllegalStateException.class, () -> registry.register(effect("test:new"), policy));
    }
    @Test void equipmentEvidenceBindsEffectInstanceAndNativeDependencies() {
        UUID actor = UUID.randomUUID(), instance = UUID.randomUUID(), effect = UUID.randomUUID();
        var source = GrantEvidence.equipment(ActionIntent.Hand.MAIN_HAND, new ActionIntent.ItemReference(0, "bow"),
                "test:policy", actor, instance, effect, 3).withDependencies(Map.of("ammunition", "native", "driver", "test:driver"));
        var changed = source.withItemRevision("damaged");
        assertEquals(source.dependencies(), changed.dependencies());
        assertEquals(source.grant(), changed.grant()); assertEquals(source.instance(), changed.instance());
        assertNotEquals(source, changed);
        assertNotEquals(source, source.withDependencies(Map.of("ammunition", "held")));
        assertThrows(UnsupportedOperationException.class, () -> source.dependencies().put("injected", "value"));
    }
    @Test void definitionOwnsTargetCostExecutionAndBoundedParameters() {
        var definition = new AbilityDefinition("test:area", "Area", ActionIntent.Capability.ATTACK,
                Set.of(ActionIntent.TargetKind.GROUND), AbilityDefinition.Activation.MANUAL, ActionCost.ATTACK,
                RuleFacts.AVAILABILITY, "test:area", AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
                OperationRecord.Kind.USE_ITEM, Map.of("shape", Set.of("small", "wide")), cc.sighs.tactiweave.domain.ability.AbilityDefinition.Learning.UNAVAILABLE);
        var registry = new AbilityRegistry(); registry.register(definition); registry.freeze();
        var source = GrantEvidence.intrinsic("test:source", UUID.randomUUID(), UUID.randomUUID());
        var target = new ActionIntent.Target(ActionIntent.TargetKind.GROUND, "minecraft:overworld", null,
                new GridCell(0, 0, 0), -1, 0, 0, 0);
        var intent = new ActionIntent("test:area", null, ActionIntent.Capability.ATTACK, target, null, source,
                null, Map.of("shape", "small"));
        assertEquals(definition, registry.require(intent));
        assertEquals(OperationRecord.Kind.USE_ITEM, registry.require(intent).executionKind());
        assertEquals(ActionCost.ATTACK, registry.require(intent).cost());
        assertThrows(IllegalArgumentException.class, () -> definition.validateParameters(Map.of("shape", "unbounded")));
        assertThrows(IllegalArgumentException.class, () -> definition.validateParameters(Map.of("damage", "9999")));
        assertNotEquals(intent, new ActionIntent("test:area", null, ActionIntent.Capability.ATTACK, target, null, source,
                null, Map.of("shape", "wide")));
    }
}

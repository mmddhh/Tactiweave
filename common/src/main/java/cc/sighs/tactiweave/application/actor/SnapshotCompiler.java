package cc.sighs.tactiweave.application.actor;

import cc.sighs.tactiweave.domain.ability.AbilityBinding;
import cc.sighs.tactiweave.domain.actor.ActorDefinition;
import cc.sighs.tactiweave.domain.actor.ActorSnapshot;
import cc.sighs.tactiweave.domain.fact.ActorFacts;
import cc.sighs.tactiweave.domain.fact.FactKey;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import cc.sighs.tactiweave.domain.resolution.CombatRules;
import java.util.*;

/** Pure compilation. Native effective values already include native equipment/effect modifiers. */
public final class SnapshotCompiler {
    private SnapshotCompiler() {}
    public static ActorSnapshot compile(UUID actor, UUID instance, ActorDefinition definition,
                                        ActorSnapshot.Revision revision, FactSlice nativeFacts, List<AbilityBinding> bindings) {
        return new ActorSnapshot(actor, instance, definition, revision, compileFacts(definition, nativeFacts), bindings);
    }
    /** Fact-only queries do not allocate grants, snapshot identities or effect projections. */
    public static FactSlice compileFacts(ActorDefinition definition, FactSlice nativeFacts) {
        var derived = new HashMap<FactKey<?>, Object>();
        var missing = new HashMap<FactKey<?>, FactSlice.Missing>();
        try {
            derived.put(ActorFacts.ARMOR_CLASS, (double) CombatRules.armorClass(
                    nativeFacts.read(ActorFacts.DECISION, ActorFacts.ARMOR_EFFECTIVE),
                    nativeFacts.read(ActorFacts.DECISION, ActorFacts.HOLDING_SHIELD)));
        } catch (FactSlice.MissingFact unavailable) { missing.put(ActorFacts.ARMOR_CLASS, unavailable.reason()); }
        try {
            derived.put(ActorFacts.DAMAGE_REDUCTION, (double) CombatRules.damageReduction(
                    nativeFacts.read(ActorFacts.DECISION, ActorFacts.TOUGHNESS_EFFECTIVE)));
        } catch (FactSlice.MissingFact unavailable) { missing.put(ActorFacts.DAMAGE_REDUCTION, unavailable.reason()); }
        return definition.defaults().merge(nativeFacts).merge(new FactSlice(derived, missing));
    }
}

package cc.sighs.tactiweave.domain.character;

import cc.sighs.tactiweave.domain.actor.ActorStates;

/** Versioned content rules for character classes using the character sheet value model. */
public interface CharacterPolicy {
    record Reference(String id, int version) {
        public Reference {
            cc.sighs.tactiweave.domain.fact.FactKey.requireId(id);
            if (version < 1) throw new IllegalArgumentException("character policy version");
        }
    }
    CharacterState create(CharacterClass definition, CharacterRace race, ActorStates.Creation selection);
    int maxHealth(CharacterClass definition, CharacterState state);
    default void validateExtension(CharacterState.Extension extension) {
        if (extension != null) throw new IllegalArgumentException("character policy has no extension fields");
    }
    /** A negative value delegates AC to the body's native defensive attributes. */
    default int armorClass(CharacterState state, EquipmentRules.Armor worn, boolean shield) { return -1; }
    default int savingThrowBonus(CharacterClass definition, CharacterState state, Ability ability) { return state.modifier(ability); }
    default int movementTicks(CharacterRace race, int base) { return base; }
    default int weaponProficiency(CharacterState state, String item, EquipmentRules.Weapon weapon) { return 0; }
    default int meleeReach(EquipmentRules.Weapon weapon) { return 1; }
    record Feature(String origin, String ability, int version, int level, boolean prepared) {
        public Feature(String origin, String ability, int version, int level) { this(origin, ability, version, level, false); }
        public Feature {
            cc.sighs.tactiweave.domain.fact.FactKey.requireId(origin);
            cc.sighs.tactiweave.domain.fact.FactKey.requireId(ability);
            if (version < 1 || level < 1) throw new IllegalArgumentException("invalid feature grant");
        }
    }
    default java.util.List<Feature> features(CharacterState state) { return java.util.List.of(); }
}

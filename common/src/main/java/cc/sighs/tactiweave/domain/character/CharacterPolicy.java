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
    /** The same thresholds drive reward settlement and the player's sheet. */
    default ExperienceTable experienceTable(CatalogDefaults defaults) {
        return new ExperienceTable(defaults.experience());
    }
    record ExperienceTable(java.util.List<Integer> thresholds) {
        public ExperienceTable {
            thresholds = java.util.List.copyOf(thresholds);
            if (thresholds.size() > DndLeveling.MAX_LEVEL || !thresholds.isEmpty() && thresholds.get(0) != 0)
                throw new IllegalArgumentException("invalid experience table");
            for (int n = 1; n < thresholds.size(); n++)
                if (thresholds.get(n) <= thresholds.get(n - 1))
                    throw new IllegalArgumentException("experience thresholds must increase");
        }
        public int level(int xp) {
            if (thresholds.isEmpty()) throw new IllegalStateException("no experience progression installed");
            int level = 1;
            while (level < thresholds.size() && xp >= thresholds.get(level)) level++;
            return level;
        }
        public int threshold(int level) {
            return level < 1 || level > thresholds.size() ? 0 : thresholds.get(level - 1);
        }
    }
    default int carryingCapacity(CharacterState character) { return character.abilities().strength() * 15; }
    default void validateExtension(CharacterState.Extension extension) {
        if (extension != null) throw new IllegalArgumentException("character policy has no extension fields");
    }
    /** A negative value delegates AC to the body's native defensive attributes. */
    default int armorClass(CharacterState state, EquipmentRules.Armor worn, boolean shield) { return -1; }
    default int savingThrowBonus(CharacterClass definition, CharacterState state, Ability ability) { return state.modifier(ability); }
    default int movementTicks(CharacterRace race, int base) { return base; }
    default int movementTicks(CharacterState character, CharacterRace race, EquipmentRules.Armor armor, int base) {
        return movementTicks(race, base);
    }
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

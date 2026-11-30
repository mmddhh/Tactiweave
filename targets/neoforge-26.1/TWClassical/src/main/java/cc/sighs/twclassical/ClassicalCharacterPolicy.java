package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.*;

final class ClassicalCharacterPolicy implements CharacterPolicy {
    @Override public void validateExtension(CharacterState.Extension extension) {
        if (extension != null && (!extension.policy().equals(ClassicalDefaults.POLICY)
            || !extension.values().keySet().equals(java.util.Set.of("background"))
            || !ClassicalBackgrounds.BACKGROUNDS.containsKey(extension.values().get("background"))))
            throw new IllegalArgumentException("invalid Classical background");
    }
    private static final java.util.Set<String> SIMPLE = java.util.Set.of("club", "dagger", "greatclub", "handaxe", "javelin",
        "light_hammer", "mace", "quarterstaff", "sickle", "spear", "light_crossbow", "dart", "shortbow", "sling");
    public int movementTicks(CharacterRace race, int base) { return Math.clamp(race.speed(), 1, 120); }
    public int movementTicks(CharacterState character, CharacterRace race, EquipmentRules.Armor armor, int base) {
        int speed = movementTicks(race, base);
        if (armor != null && character.abilities().strength() < armor.strength() && !race.id().equals("dndturn:dwarf"))
            return Math.max(1, speed - 10);
        return speed;
    }
    public int weaponProficiency(CharacterState state, String item, EquipmentRules.Weapon weapon) {
        if (!cc.sighs.twclassical.characters.IronEquipment.WEAPONS.containsKey(item)) return 0;
        var name = item.substring("dndturn:iron_".length());
        boolean proficient = switch (state.progression().classId()) {
            case "dndturn:fighter", "dndturn:ranger", "dndturn:paladin", "dndturn:barbarian" -> true;
            case "dndturn:rogue" -> SIMPLE.contains(name) || weapon.finesse() || weapon.properties().contains(EquipmentRules.Property.LIGHT);
            default -> SIMPLE.contains(name);
        };
        return proficient ? state.progression().proficiencyBonus() : 0;
    }
    public int meleeReach(EquipmentRules.Weapon weapon) { return weapon.properties().contains(EquipmentRules.Property.REACH) ? 2 : 1; }
    public int armorClass(CharacterState state, EquipmentRules.Armor worn, boolean shield) {
        return CharacterRules.armorClass(worn == null ? ArmorCategory.NONE : worn.category(),
            worn == null ? 0 : worn.baseAc(), state.modifier(Ability.DEX), shield);
    }
    public int savingThrowBonus(CharacterClass definition, CharacterState state, Ability ability) {
        return CharacterRules.savingThrowBonus(definition, state, ability);
    }
    public CharacterState create(CharacterClass definition, CharacterRace race, ActorStates.Creation selection) {
        return selection.kit() == null ? CharacterCreation.create(definition, race, selection.bought(), null)
            : CharacterCreation.createFromScreen(definition, race, selection.bought(), selection.targets(),
                selection.subrace(), selection.subclass());
    }
    public int maxHealth(CharacterClass definition, CharacterState state) {
        int hp = CharacterCreation.maxHp(definition, state);
        return "dndturn:hill_dwarf".equals(state.progression().subraceId()) ? hp + state.progression().level() : hp;
    }
    public java.util.List<Feature> features(CharacterState state) {
        return switch (state.progression().classId()) {
            case "dndturn:fighter" -> {
                var grants = new java.util.ArrayList<Feature>();
                grants.add(new Feature("twclassical:fighter/1", "twclassical:second_wind", 1, 1));
                grants.add(new Feature("twclassical:fighter/2", "twclassical:action_surge", 1, 2));
                if ("dndturn:champion".equals(state.progression().subclassId()))
                    grants.add(new Feature("twclassical:champion/3", ClassFeatures.CHAMPION_RALLY, 1, 3));
                yield java.util.List.copyOf(grants);
            }
            case "dndturn:monk" -> java.util.List.of(new Feature("twclassical:monk/2", "twclassical:patient_defense", 1, 2));
            case "dndturn:bard", "dndturn:druid", "dndturn:cleric" -> {
                var grants = new java.util.ArrayList<Feature>();
                for (int rank = 1; rank <= 9; rank++) grants.add(new Feature("twclassical:spell_list",
                    "twclassical:healing_word_" + rank, 1, rank * 2 - 1, true));
                if ("dndturn:life".equals(state.progression().subclassId()))
                    grants.add(new Feature("twclassical:life/1", HealingWord.DISCIPLE, 1, 1));
                if ("dndturn:cleric".equals(state.progression().classId()))
                    grants.add(new Feature("twclassical:cleric/1", SacredFlame.ID, 1, 1));
                yield java.util.List.copyOf(grants);
            }
            default -> java.util.List.of();
        };
    }
}

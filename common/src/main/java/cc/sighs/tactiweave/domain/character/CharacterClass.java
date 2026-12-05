package cc.sighs.tactiweave.domain.character;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Content definition of a player class. JSON content resolves to this immutable value. */
public record CharacterClass(String id, String name, int hitDie, Set<Ability> saveProficiencies,
                             Set<Integer> asiLevels, int subclassLevel, List<Subclass> options,
                             Map<String, List<Stack>> equipment, CharacterPolicy.Reference policy) {
    public CharacterClass(String id, String name, int hitDie, Set<Ability> saveProficiencies,
                          Set<Integer> asiLevels, int subclassLevel, List<Subclass> options, Map<String, List<Stack>> equipment) {
        this(id, name, hitDie, saveProficiencies, asiLevels, subclassLevel, options, equipment, null);
    }
    public record Subclass(String id, String parent, List<CharacterPolicy.Feature> features) {
        public Subclass {
            requireId(id);
            requireId(parent);
            features = List.copyOf(features);
            if (features.size() > 64 || Set.copyOf(features).size() != features.size())
                throw new IllegalArgumentException("subclass features");
        }
    }
    public List<String> subclasses() { return options.stream().map(Subclass::id).toList(); }
    public List<CharacterPolicy.Feature> features(CharacterPolicy policy, CharacterState state) {
        var result = new java.util.ArrayList<>(policy.features(state));
        options.stream().filter(option -> option.id().equals(state.progression().subclassId()))
                .forEach(option -> result.addAll(option.features()));
        return List.copyOf(result);
    }
    public record Stack(String item, int count) {
        public Stack {
            requireId(item);
            if (count < 1 || count > 64) throw new IllegalArgumentException("equipment count");
        }
    }
    public CharacterClass {
        requireId(id);
        asiLevels = Set.copyOf(asiLevels);
        options = List.copyOf(options);
        if (subclassLevel < 1 || subclassLevel > 20 || options.size() > 64
            || options.stream().map(Subclass::id).distinct().count() != options.size()
            || asiLevels.stream().anyMatch(level -> level < 1 || level > 20) || equipment.size() > 64)
            throw new IllegalArgumentException("class creation options");
        if (options.stream().anyMatch(child -> !child.parent().equals(id))) throw new IllegalArgumentException("subclass parent");
        var kits = new LinkedHashMap<String,List<Stack>>();
        equipment.forEach((key, stacks) -> {
            if (!key.matches("[a-z0-9_.-]{1,64}") || stacks.size() > 64)
                throw new IllegalArgumentException("equipment option");
            kits.put(key, List.copyOf(stacks));
        });
        equipment = Map.copyOf(kits);
        Objects.requireNonNull(name);
        saveProficiencies = Set.copyOf(saveProficiencies);
        if (name.isBlank() || name.length() > 128 || hitDie < 2 || hitDie > 100
                || saveProficiencies.size() > Ability.values().length)
            throw new IllegalArgumentException("character class");
    }

    public int proficiencyBonus(int level) { return DndLeveling.proficiencyBonus(level); }

    public boolean proficientInSave(Ability ability) { return saveProficiencies.contains(ability); }

    private static void requireId(String id) {
        Objects.requireNonNull(id);
        if (id.isBlank() || id.length() > 128 || !id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
            throw new IllegalArgumentException("class id");
    }
}

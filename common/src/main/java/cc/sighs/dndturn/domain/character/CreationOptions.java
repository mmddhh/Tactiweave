package cc.sighs.dndturn.domain.character;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Authored ordering matters for command defaults, ability picks and equipment indices. */
public record CreationOptions(Map<String, Profession> classes, Map<String, Map<String, Ancestry>> races) {
    public CreationOptions {
        classes = ordered(classes);
        var copy = new LinkedHashMap<String, Map<String, Ancestry>>();
        races.forEach((key, variants) -> {
            if (variants.isEmpty()) throw new IllegalArgumentException("missing ancestry variants");
            copy.put(key, ordered(variants));
        });
        races = ordered(copy);
    }

    private static <T> Map<String,T> ordered(Map<String,T> entries) {
        if (entries.size() > 64) throw new IllegalArgumentException("too many character choices");
        entries.forEach((id, entry) -> {
            if (!id.matches("[a-z0-9_]{1,64}") || entry == null) throw new IllegalArgumentException("choice key");
        });
        return Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }

    public record Profession(int level, List<String> ids, List<String> primary, List<String> armor,
                             List<String> weapons, List<Integer> asi, List<List<String>> kits) {
        public Profession {
            ids = List.copyOf(ids);
            primary = List.copyOf(primary);
            armor = List.copyOf(armor);
            weapons = List.copyOf(weapons);
            asi = List.copyOf(asi);
            kits = kits.stream().map(List::copyOf).toList();
            if (level < 1 || level > 20 || ids.isEmpty() || ids.size() > 64
                    || ids.stream().distinct().count() != ids.size()
                    || ids.stream().anyMatch(id -> !id.matches("[a-z0-9_]{1,64}"))
                    || asi.stream().anyMatch(i -> i < 1 || i > 20)
                    || kits.isEmpty() || kits.size() > 32 || kits.stream().anyMatch(kit -> kit.isEmpty()
                            || kit.size() > 32 || kit.stream().anyMatch(id -> !id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))))
                throw new IllegalArgumentException("invalid profession options");
            primary.forEach(Ability::byId);
        }

        public String initial() { return level == 1 ? "dndturn:" + ids.get(0) : ""; }

        public void validateInitial(String choice) {
            if (level == 1 ? ids.stream().noneMatch(id -> choice.equals("dndturn:" + id)) : !choice.isEmpty())
                throw new IllegalArgumentException("invalid starting subclass");
        }
    }

    public record Ancestry(List<Integer> bonuses, List<String> traits) {
        public Ancestry {
            bonuses = List.copyOf(bonuses);
            traits = List.copyOf(traits);
            if (bonuses.isEmpty() || bonuses.size() > 6 || bonuses.stream().anyMatch(v -> v < 1 || v > 2))
                throw new IllegalArgumentException("invalid ability bonuses");
        }
    }

    public Profession profession(String key) {
        var options = classes.get(key);
        if (options == null) throw new IllegalArgumentException("unknown class");
        return options;
    }

    public List<Integer> bonuses(CharacterCreation.Choice choice) {
        profession(choice.classId()).validateInitial(choice.subclass());
        var ancestry = races.getOrDefault(choice.raceId(), Map.of()).get(choice.subrace());
        if (ancestry == null) throw new IllegalArgumentException("invalid subrace");
        return ancestry.bonuses();
    }

    public CharacterCreation.Choice commandChoice(String profession, String race, AbilityScores scores) {
        String key = profession.replaceFirst("^dndturn:", "");
        String ancestry = race.replaceFirst("^dndturn:", "");
        var options = races.get(ancestry);
        if (options == null) throw new IllegalArgumentException("unknown race");
        var base = options.entrySet().iterator().next();
        return new CharacterCreation.Choice(key, ancestry, base.getKey(), profession(key).initial(), scores,
                List.of(Ability.values()).subList(0, base.getValue().bonuses().size()), 0);
    }
}

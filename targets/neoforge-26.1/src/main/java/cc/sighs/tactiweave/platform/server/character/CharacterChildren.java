package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.*;
import cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.*;

import static cc.sighs.tactiweave.platform.server.character.CharacterContentLoader.*;

final class CharacterChildren {
    private final Map<String, CharacterClass.Subclass> subclasses = new LinkedHashMap<>();
    private final Map<String, CharacterRace.Subrace> subraces = new LinkedHashMap<>();

    void add(String kind, JsonObject value, Path file) {
        String id = string(value, "id", file);
        String parent = string(value, "parent", file);
        if (kind.equals("subclasses")) {
            MobDefinitionLoader.rejectUnknown(value, Set.of("id", "parent", "features"), file);
            var features = new ArrayList<CharacterPolicy.Feature>();
            for (var element : array(value, "features", file)) {
                var grant = element.getAsJsonObject();
                MobDefinitionLoader.rejectUnknown(grant, Set.of("origin", "ability", "level"), file);
                String ability = string(grant, "ability", file);
                var registered = AbilityAdapterRegistry.definitions().require(ability);
                if (registered.learning() == cc.sighs.tactiweave.domain.ability.AbilityDefinition.Learning.UNAVAILABLE)
                    throw new IllegalArgumentException(file + " " + id + " features.ability cannot be learned: " + ability);
                features.add(new CharacterPolicy.Feature(string(grant, "origin", file), ability, integer(grant, "level", file), registered.learning() == cc.sighs.tactiweave.domain.ability.AbilityDefinition.Learning.PREPARED));
            }
            put(subclasses, id, new CharacterClass.Subclass(id, parent, features), file);
        } else {
            MobDefinitionLoader.rejectUnknown(value, Set.of("id", "parent", "slots", "health_per_level"), file);
            var slots = new ArrayList<Integer>();
            for (var n : array(value, "slots", file)) slots.add(n.getAsBigDecimal().intValueExact());
            put(subraces, id, new CharacterRace.Subrace(id, parent, slots, integer(value, "health_per_level", file)), file);
        }
    }

    private static <T> void put(Map<String, T> entries, String id, T child, Path file) {
        if (entries.putIfAbsent(id, child) != null || entries.size() > RulesCatalog.MAX_ENTRIES)
            throw new IllegalArgumentException("duplicate or excessive option " + id + " in " + file);
    }

    void bind(Map<String, CharacterClass> classes, Map<String, CharacterRace> races) {
        for (var child : subclasses.values()) {
            var parent = classes.get(child.parent());
            if (parent == null) throw new IllegalArgumentException(child.id() + " unknown parent " + child.parent());
            var options = new ArrayList<>(parent.options());
            options.add(child);
            classes.put(parent.id(), new CharacterClass(parent.id(), parent.name(), parent.hitDie(), parent.saveProficiencies(),
                    parent.asiLevels(), parent.subclassLevel(), options, parent.equipment(), parent.policy()));
        }
        for (var child : subraces.values()) {
            var parent = races.get(child.parent());
            if (parent == null) throw new IllegalArgumentException(child.id() + " unknown parent " + child.parent());
            var options = new LinkedHashMap<>(parent.subraces());
            options.put(child.id(), child);
            races.put(parent.id(), new CharacterRace(parent.id(), parent.name(), parent.speed(), parent.size(), parent.abilityBoosts(), options));
        }
    }
}

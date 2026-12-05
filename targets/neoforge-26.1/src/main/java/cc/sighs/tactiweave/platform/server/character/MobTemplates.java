package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.RulesCatalog;
import cc.sighs.tactiweave.domain.fact.FactKey;
import cc.sighs.tactiweave.domain.mob.MobDefinition;
import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import cc.sighs.tactiweave.domain.mob.MobTemplate;
import java.nio.file.Path;
import java.util.*;

final class MobTemplates {
    private record Entry(MobTemplate<JsonElement> template, Path file, boolean local) {}
    private final Map<String, MobDefinition.Behavior> behaviors = new LinkedHashMap<>();

    private final Map<String, String> behaviorPacks = new HashMap<>();

    void addBehavior(JsonObject value, Path file) {
        String id = CharacterContentLoader.string(value, "id", file);
        MobDefinitionLoader.rejectUnknown(value, Set.of("id", "groups", "abilities"), file);
        if (pack(file) != null) behaviorPacks.put(id, pack(file));
        var groups = new HashSet<String>();
        for (var group : CharacterContentLoader.array(value, "groups", file)) groups.add(group.getAsString());
        var abilities = new HashSet<String>();
        for (var ability : CharacterContentLoader.array(value, "abilities", file)) {
            String key = ability.getAsString();
            cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry.definitions().require(key);
            abilities.add(key);
        }
        if (behaviors.putIfAbsent(id, new MobDefinition.Behavior(id, groups, abilities)) != null
                || behaviors.size() > RulesCatalog.MAX_ENTRIES) throw new IllegalArgumentException(file + " duplicate or excessive behavior " + id);
    }

    private final Map<String, Entry> families = new LinkedHashMap<>();
    private final Map<String, Entry> entities = new LinkedHashMap<>();

    void add(JsonObject value, Path file, boolean family, boolean local) {
        String id = CharacterContentLoader.string(value, "id", file);
        var entries = family ? families : entities;
        try {
            FactKey.requireId(id);
            MobDefinitionLoader.validateFields(value, file);
            var prior = entries.get(id);
            if (prior != null && (!local || prior.local())) throw new IllegalArgumentException("duplicate id");
            var fields = new LinkedHashMap<String, JsonElement>();
            var keyed = new LinkedHashMap<String, Map<String, JsonElement>>();
            for (var field : value.deepCopy().entrySet()) {
                String key = field.getKey();
                if (key.equals("parent")) continue;
                if (MobTemplate.KEYED_FIELDS.contains(key)) {
                    if (!field.getValue().isJsonObject()) throw new IllegalArgumentException("invalid " + key);
                    keyed.put(key, field.getValue().getAsJsonObject().asMap());
                } else fields.put(key, field.getValue());
            }
            var parent = value.has("parent") ? CharacterContentLoader.string(value, "parent", file) : null;
            var template = new MobTemplate<>(id, parent, file.toString(), local ? null : pack(file), fields, keyed);
            entries.put(id, new Entry(template, file, local));
            if (entries.size() > RulesCatalog.MAX_ENTRIES) throw new IllegalArgumentException("template capacity");
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(file + " " + id + ": " + invalid.getMessage(), invalid);
        }
    }

    Map<String, MobDefinition> resolve() {
        var parents = new LinkedHashMap<String, MobTemplate<JsonElement>>();
        families.forEach((id, entry) -> parents.put(id, entry.template()));
        for (var family : families.values()) parse(family, family.template().resolve(parents), true);
        var result = new LinkedHashMap<String, MobDefinition>();
        entities.forEach((id, entry) -> result.put(id, parse(entry, entry.template().resolve(parents), false)));
        return result;
    }

    // Installed resource paths are relative to the mod root. World overrides use absolute paths.
    private static String pack(Path file) {
        return !file.isAbsolute() && file.getNameCount() >= 3 && file.getName(0).toString().equals("data")
                ? file.getName(1).toString() : null;
    }

    private MobDefinition parse(Entry entry, MobTemplate.Resolved<JsonElement> template, boolean family) {
        try {
            var value = new JsonObject();
            template.fields().forEach(value::add);
            template.keyed().forEach((name, fields) -> {
                var map = new JsonObject();
                fields.forEach(map::add);
                value.add(name, map);
            });
            // Families can provide a subset of required fields. Complete this private
            // validation object only. Concrete entities always read their actual inherited fields.
            if (family) {
                if (!value.has("abilities")) value.add("abilities", new JsonObject());
                var scores = value.getAsJsonObject("abilities");
                for (var ability : cc.sighs.tactiweave.domain.character.Ability.values()) {
                    String key = ability.name().toLowerCase(Locale.ROOT);
                    if (!scores.has(key)) scores.addProperty(key, 0);
                }
                if (!value.has("speeds")) value.add("speeds", new JsonObject());
                if (!value.has("actions")) value.add("actions", new com.google.gson.JsonArray());
            }
            var packs = new HashSet<>(template.packs());
            if (value.has("behaviors")) for (var ref : value.getAsJsonArray("behaviors")) {
                String pack = behaviorPacks.get(ref.getAsString());
                if (pack != null) packs.add(pack);
            }
            return MobDefinitionLoader.read(value, entry.file(), behaviors, packs);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(entry.file() + " " + entry.template().id() + ": " + invalid.getMessage(), invalid);
        }
    }
}

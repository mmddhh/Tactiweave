package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.domain.mob.DamageComponent;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.domain.mob.MovementMode;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Parses the normalized monster JSON. HP/AC fields are deliberately rejected as runtime authority. */
final class MobDefinitionLoader {
    private static final Set<String> FIELDS = Set.of("id", "version", "abilities", "saves", "speeds",
        "resistances", "immunities", "vulnerabilities", "condition_immunities", "traits", "actions",
        "nonmagical_resistances", "senses", "passives", "legendary_resistance");

    private MobDefinitionLoader() {}

    static MobDefinition read(JsonObject json, Path file) {
        CharacterContentLoader.requireFields(json, FIELDS, file);
        String id = CharacterContentLoader.string(json, "id", file);
        int version = CharacterContentLoader.integer(json, "version", file);
        JsonObject scores = json.getAsJsonObject("abilities");
        AbilityScores abilities = new AbilityScores(
            CharacterContentLoader.integer(scores, "str", file), CharacterContentLoader.integer(scores, "dex", file),
            CharacterContentLoader.integer(scores, "con", file), CharacterContentLoader.integer(scores, "int", file),
            CharacterContentLoader.integer(scores, "wis", file), CharacterContentLoader.integer(scores, "cha", file));
        Map<Ability, Integer> saves = new EnumMap<>(Ability.class);
        if (json.has("saves")) for (var entry : json.getAsJsonObject("saves").entrySet())
            saves.put(Ability.byId(entry.getKey()), entry.getValue().getAsInt());
        Map<MovementMode, Integer> speeds = new EnumMap<>(MovementMode.class);
        for (var entry : json.getAsJsonObject("speeds").entrySet())
            speeds.put(MovementMode.valueOf(entry.getKey().toUpperCase(java.util.Locale.ROOT)), entry.getValue().getAsInt());
        List<String> traits = strings(json, "traits", file);
        List<MobAction> actions = new ArrayList<>();
        for (JsonElement value : CharacterContentLoader.array(json, "actions", file))
            actions.add(action(value.getAsJsonObject(), file));
        return new MobDefinition(id, version, abilities, saves, speeds,
            damageTypes(json, "resistances"), damageTypes(json, "immunities"), damageTypes(json, "vulnerabilities"),
            damageTypes(json, "nonmagical_resistances"),
            new HashSet<>(strings(json, "condition_immunities", file)), traits, actions,
            senses(json.getAsJsonObject("senses"), file), strings(json, "passives", file).stream()
                    .map(MobDefinition.Trait::valueOf).collect(java.util.stream.Collectors.toSet()),
            CharacterContentLoader.integer(json, "legendary_resistance", file));
    }

    private static MobDefinition.Senses senses(JsonObject value, Path file) {
        CharacterContentLoader.requireFields(value, Set.of("darkvision", "blindsight", "truesight", "blind_outside", "sound"), file);
        return new MobDefinition.Senses(CharacterContentLoader.integer(value, "darkvision", file),
                CharacterContentLoader.integer(value, "blindsight", file), CharacterContentLoader.integer(value, "truesight", file),
                value.get("blind_outside").getAsBoolean(), value.get("sound").getAsBoolean());
    }

    private static MobAction action(JsonObject json, Path file) {
        String id = CharacterContentLoader.string(json, "id", file);
        MobAction.Kind kind = MobAction.Kind.valueOf(CharacterContentLoader.string(json, "kind", file)
            .toUpperCase(java.util.Locale.ROOT));
        List<DamageComponent> damage = new ArrayList<>();
        if (json.has("damage")) for (JsonElement value : json.getAsJsonArray("damage")) {
            JsonObject part = value.getAsJsonObject();
            damage.add(new DamageComponent(part.has("dice") ? part.get("dice").getAsInt() : 0,
                part.has("sides") ? part.get("sides").getAsInt() : 0,
                part.has("flat") ? part.get("flat").getAsInt() : 0,
                DamageType.byId(CharacterContentLoader.string(part, "type", file))));
        }
        return new MobAction(id, kind,
            json.has("attack_bonus") ? json.get("attack_bonus").getAsInt() : 0,
            json.get("reach").getAsDouble(),
            json.get("range").getAsDouble(), json.get("long_range").getAsDouble(),
            damage,
            json.has("save_ability") ? Ability.byId(json.get("save_ability").getAsString()) : null,
            json.has("save_dc") ? json.get("save_dc").getAsInt() : 0,
            json.has("half_on_save") && json.get("half_on_save").getAsBoolean(),
            json.has("condition") ? json.get("condition").getAsString() : null,
            json.has("duration_rounds") ? json.get("duration_rounds").getAsInt() : 0,
            json.get("radius").getAsDouble(),
            json.has("recharge_min") ? json.get("recharge_min").getAsInt() : 0,
            json.has("summon_id") ? json.get("summon_id").getAsString() : null,
            json.has("summon_count") ? json.get("summon_count").getAsInt() : 0,
            json.get("magical").getAsBoolean(), CharacterContentLoader.integer(json, "save_from", file),
            MobAction.Shape.valueOf(CharacterContentLoader.string(json, "shape", file)),
            json.get("creatures").getAsBoolean(), strings(json, "combo", file),
            MobAction.Activation.valueOf(CharacterContentLoader.string(json, "activation", file)));
    }

    private static Set<DamageType> damageTypes(JsonObject json, String key) {
        Set<DamageType> out = new HashSet<>();
        if (json.has(key)) for (JsonElement value : json.getAsJsonArray(key))
            out.add(DamageType.byId(value.getAsString()));
        return out;
    }

    private static List<String> strings(JsonObject json, String key, Path file) {
        List<String> out = new ArrayList<>();
        if (json.has(key)) for (JsonElement value : CharacterContentLoader.array(json, key, file))
            out.add(value.getAsString());
        return out;
    }
}

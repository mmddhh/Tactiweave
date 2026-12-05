package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.mob.DamageComponent;
import cc.sighs.tactiweave.domain.mob.DamageType;
import cc.sighs.tactiweave.domain.mob.MobAction;
import cc.sighs.tactiweave.domain.mob.MobDefinition;
import cc.sighs.tactiweave.domain.mob.MovementMode;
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
    private static final Set<String> FIELDS = Set.of("id", "parent", "abilities", "saves", "speeds",
        "resistances", "immunities", "vulnerabilities", "condition_immunities", "traits", "actions", "behaviors",
        "multiattack", "recharge_min", "legendary_resistance");

    private MobDefinitionLoader() {}

    static MobDefinition read(JsonObject json, Path file, Map<String, MobDefinition.Behavior> behaviors, Set<String> requiredPacks) {
        rejectUnknown(json, FIELDS, file);
        String id = CharacterContentLoader.string(json, "id", file);

        CharacterContentLoader.requireFields(json, Set.of("abilities", "speeds", "actions"), file);
        JsonObject scores = json.getAsJsonObject("abilities");
        rejectUnknown(scores, Set.of("str", "dex", "con", "int", "wis", "cha"), file);
        var abilities = new EnumMap<Ability, Integer>(Ability.class);
        for (Ability ability : Ability.values())
            abilities.put(ability, CharacterContentLoader.integer(scores, ability.name().toLowerCase(java.util.Locale.ROOT), file));
        Map<Ability, Integer> saves = new EnumMap<>(Ability.class);
        if (json.has("saves")) for (var entry : json.getAsJsonObject("saves").entrySet())
            saves.put(Ability.byId(entry.getKey()), CharacterContentLoader.integer(json.getAsJsonObject("saves"), entry.getKey(), file));
        Map<MovementMode, Integer> speeds = new EnumMap<>(MovementMode.class);
        for (var entry : json.getAsJsonObject("speeds").entrySet())
            speeds.put(MovementMode.valueOf(entry.getKey().toUpperCase(java.util.Locale.ROOT)), CharacterContentLoader.integer(json.getAsJsonObject("speeds"), entry.getKey(), file));
        List<String> traits = strings(json, "traits", file);
        List<MobAction> actions = new ArrayList<>();
        for (JsonElement value : CharacterContentLoader.array(json, "actions", file)) {
            if (actions.size() >= MobDefinition.MAX_ACTIONS) throw new IllegalArgumentException("actions exceed " + MobDefinition.MAX_ACTIONS);
            try { actions.add(action(value.getAsJsonObject(), file)); }
            catch (RuntimeException invalid) { throw new IllegalArgumentException("actions[" + actions.size() + "]: " + invalid.getMessage(), invalid); }
        }
        var contributions = new ArrayList<MobDefinition.Behavior>();
        for (String reference : strings(json, "behaviors", file)) {
            var entry = behaviors.get(reference);
            if (entry == null) throw new IllegalArgumentException("unknown behaviors entry " + reference);
            contributions.add(entry);
        }
        return new MobDefinition(id, abilities, saves, speeds,
            damageTypes(json, "resistances"), damageTypes(json, "immunities"), damageTypes(json, "vulnerabilities"),
            new HashSet<>(strings(json, "condition_immunities", file)), traits, actions, contributions,
            json.has("multiattack") ? CharacterContentLoader.integer(json, "multiattack", file) : 1,
            json.has("recharge_min") ? CharacterContentLoader.integer(json, "recharge_min", file) : 0,
            json.has("legendary_resistance") ? CharacterContentLoader.integer(json, "legendary_resistance", file) : 0, requiredPacks);
    }

    static void rejectUnknown(JsonObject json, Set<String> allowed, Path file) {
        for (String key : json.keySet()) if (!allowed.contains(key))
            throw new IllegalArgumentException("unknown field " + key + " in " + file);
    }

    static void validateFields(JsonObject value, Path file) { rejectUnknown(value, FIELDS, file); }

    private static MobAction action(JsonObject json, Path file) {
        String id = CharacterContentLoader.string(json, "id", file);
        String kind = CharacterContentLoader.string(json, "kind", file);
        List<DamageComponent> damage = new ArrayList<>();
        if (json.has("damage")) for (JsonElement value : json.getAsJsonArray("damage")) {
            JsonObject part = value.getAsJsonObject();
            rejectUnknown(part, Set.of("type", "dice", "sides", "flat"), file);
            damage.add(new DamageComponent(part.has("dice") ? CharacterContentLoader.integer(part, "dice", file) : 0,
                part.has("sides") ? CharacterContentLoader.integer(part, "sides", file) : 0,
                part.has("flat") ? CharacterContentLoader.integer(part, "flat", file) : 0,
                DamageType.byId(CharacterContentLoader.string(part, "type", file))));
        }
        return switch (kind) {
            case "ATTACK" -> {
                rejectUnknown(json, Set.of("id", "kind", "attack_bonus", "reach_ticks", "range_ticks", "damage", "main_hand_tag", "pack_tactics", "windup"), file);
                yield new MobAction.Attack(id, CharacterContentLoader.integer(json, "attack_bonus", file),
                    json.has("reach_ticks") ? CharacterContentLoader.integer(json, "reach_ticks", file) : 0,
                    json.has("range_ticks") ? CharacterContentLoader.integer(json, "range_ticks", file) : 0, damage,
                    json.has("main_hand_tag") ? CharacterContentLoader.string(json, "main_hand_tag", file) : null,
                    optionalBoolean(json, "pack_tactics", file), optionalBoolean(json, "windup", file));
            }
            case "SAVE_AREA" -> {
                rejectUnknown(json, Set.of("id", "kind", "save_ability", "save_dc", "half_on_save", "radius_ticks", "range_ticks", "damage", "participant_area", "max_health_percent"), file);
                yield new MobAction.SaveArea(id, Ability.byId(json.get("save_ability").getAsString()), CharacterContentLoader.integer(json, "save_dc", file),
                    requiredBoolean(json, "half_on_save", file), CharacterContentLoader.integer(json, "radius_ticks", file),
                    json.has("range_ticks") ? CharacterContentLoader.integer(json, "range_ticks", file) : 0, damage, optionalBoolean(json, "participant_area", file),
                    json.has("max_health_percent") ? CharacterContentLoader.integer(json, "max_health_percent", file) : 0);
            }
            default -> throw new IllegalArgumentException("Unsupported mob action executor: " + kind);
        };
    }

    private static boolean optionalBoolean(JsonObject json, String field, Path file) {
        if (!json.has(field)) return false;
        return requiredBoolean(json, field, file);
    }

    private static boolean requiredBoolean(JsonObject json, String field, Path file) {
        var value = json.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException(field + " must be boolean in " + file);
        return value.getAsBoolean();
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

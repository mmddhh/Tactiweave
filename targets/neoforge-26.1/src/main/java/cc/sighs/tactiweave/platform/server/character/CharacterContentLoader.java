package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.EquipmentRules;
import java.util.List;
import cc.sighs.tactiweave.domain.character.CatalogDefaults;
import java.util.ArrayList;
import java.io.StringReader;
import com.google.gson.stream.JsonReader;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.character.CharacterClass;
import cc.sighs.tactiweave.domain.character.CharacterPolicy;
import cc.sighs.tactiweave.domain.character.CharacterRace;
import cc.sighs.tactiweave.domain.character.RulesCatalog;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/** Loads creator-authored class/race JSON. A failed file rejects the whole revision, never a partial list. */
public final class CharacterContentLoader {
    private static final int MAX_FILES = RulesCatalog.MAX_ENTRIES;
    private static final int MAX_FILE_BYTES = 64 * 1024;
    private static final Set<String> CLASS_FIELDS = Set.of("id", "name", "hit_die", "saves");
    private static final Set<String> RACE_FIELDS = Set.of("id", "name", "speed", "size", "ability_boosts");

    private static final Map<String, EquipmentRules.Weapon> weapons = new LinkedHashMap<>();
    private static final Map<String, EquipmentRules.Armor> armor = new LinkedHashMap<>();
    private static CatalogDefaults defaults = CatalogDefaults.EMPTY;
    private static boolean frozen;
    private static final Set<String> ordinaryAmmo = new java.util.HashSet<>(Set.of("minecraft:arrow"));

    public static synchronized void registerOrdinaryAmmo(Set<String> ids) {
        ids.forEach(cc.sighs.tactiweave.domain.fact.FactKey::requireId);
        if (frozen || !java.util.Collections.disjoint(ordinaryAmmo, ids) || ordinaryAmmo.size() + ids.size() > RulesCatalog.MAX_ENTRIES)
            throw new IllegalStateException("duplicate, excessive or late ammunition registration");
        ordinaryAmmo.addAll(ids);
    }
    public static boolean ordinaryAmmo(String id) { return ordinaryAmmo.contains(id); }
    private static boolean hasTurnDefaults;
    private static final Map<CharacterPolicy.Reference, CharacterPolicy> policies = new LinkedHashMap<>();
    private static CharacterPolicy.Reference defaultPolicy;

    public static synchronized void registerPolicy(CharacterPolicy.Reference reference, CharacterPolicy policy, boolean useAsDefault) {
        java.util.Objects.requireNonNull(reference);
        java.util.Objects.requireNonNull(policy);
        if (frozen || policies.size() >= RulesCatalog.MAX_ENTRIES || policies.containsKey(reference) || useAsDefault && defaultPolicy != null)
            throw new IllegalStateException("character policy registration conflict");
        policies.put(reference, policy);
        if (useAsDefault) defaultPolicy = reference;
    }
    static CharacterPolicy policy(CharacterClass definition) {
        var reference = definition.policy() == null ? defaultPolicy : definition.policy();
        var policy = policies.get(reference);
        if (policy == null) throw new IllegalStateException("character policy unavailable for " + definition.id());
        return policy;
    }
    public static CharacterPolicy registeredPolicy(CharacterPolicy.Reference reference) { return policies.get(reference); }

    public static synchronized void registerDefaults(CatalogDefaults value) {
        if (frozen || hasTurnDefaults || value.equals(CatalogDefaults.EMPTY))
            throw new IllegalStateException("default rules already registered, empty or frozen");
        var merged = mergeClasses(value.classes());
        defaults = new CatalogDefaults(value.mob(), value.experience(), value.turns(), merged);
        hasTurnDefaults = true;
    }

    /** Additional packs can supply resource and attack curves without replacing the installed turn rules. */
    public static synchronized void registerClassEconomies(Map<String, cc.sighs.tactiweave.domain.character.ClassEconomy> entries) {
        if (frozen) throw new IllegalStateException("class rules registration is closed");
        defaults = new CatalogDefaults(defaults.mob(), defaults.experience(), defaults.turns(), mergeClasses(entries));
    }

    private static Map<String, cc.sighs.tactiweave.domain.character.ClassEconomy> mergeClasses(
            Map<String, cc.sighs.tactiweave.domain.character.ClassEconomy> entries) {
        if (!java.util.Collections.disjoint(defaults.classes().keySet(), entries.keySet())
                || defaults.classes().size() + entries.size() > RulesCatalog.MAX_ENTRIES)
            throw new IllegalArgumentException("duplicate or excessive class rules");
        var combined = new LinkedHashMap<>(defaults.classes());
        combined.putAll(entries);
        return combined;
    }
    public static CatalogDefaults installedDefaults() { return defaults; }

    public static synchronized void registerEquipment(Map<String, EquipmentRules.Weapon> newWeapons,
                                                      Map<String, EquipmentRules.Armor> newArmor) {
        if (frozen) throw new IllegalStateException("equipment registration is closed");
        var validated = new RulesCatalog("registration", Map.of(), Map.of(), Map.of(), newWeapons, newArmor, defaults);
        if (weapons.size() + newWeapons.size() > RulesCatalog.MAX_ENTRIES
                || armor.size() + newArmor.size() > RulesCatalog.MAX_ENTRIES
                || !java.util.Collections.disjoint(weapons.keySet(), newWeapons.keySet())
                || !java.util.Collections.disjoint(armor.keySet(), newArmor.keySet()))
            throw new IllegalArgumentException("duplicate or excessive equipment profiles");
        weapons.putAll(validated.weapons());
        armor.putAll(validated.armor());
    }

    public static synchronized void freezeEquipment() { frozen = true; }

    private CharacterContentLoader() {}

    public static RulesCatalog load(Path root) {
        Map<String, CharacterClass> classes = new LinkedHashMap<>();
        Map<String, CharacterRace> races = new LinkedHashMap<>();
        var characterPacks = new LinkedHashMap<String, String>();
        var mobs = new MobTemplates();
        var options = new CharacterChildren();
        try {
            loadInstalledCatalogs(classes, races, mobs, options, characterPacks);
            loadClasses(root.resolve("classes"), classes, characterPacks);
            loadRaces(root.resolve("races"), races, characterPacks);
            for (String key : List.of("subclasses", "subraces"))
                for (Path file : files(root.resolve(key))) options.add(key, read(file), file);
            options.bind(classes, races);
            for (Path file : files(root.resolve("mob_behaviors"))) mobs.addBehavior(read(file), file);
            for (Path file : files(root.resolve("mob_families"))) mobs.add(read(file), file, true, true);
            for (Path file : files(root.resolve("mobs"))) mobs.add(read(file), file, false, true);
        } catch (IOException error) {
            throw new IllegalStateException("cannot load character content from " + root, error);
        }
        return new RulesCatalog(UUID.randomUUID().toString(), classes, races, mobs.resolve(), weapons, armor, defaults, characterPacks);
    }

    private static void loadInstalledCatalogs(Map<String, CharacterClass> classes, Map<String, CharacterRace> races,
                                              MobTemplates mobs, CharacterChildren options, Map<String, String> characterPacks)
            throws IOException {
        var seenClasses = new HashSet<String>();
        var seenRaces = new HashSet<String>();
        for (var mod : net.neoforged.fml.ModList.get().getMods()) {
            var contents = mod.getOwningFile().getFile().getContents();
            String prefix = "data/" + mod.getModId();
            String resource = prefix + "/tactiweave/catalog.json";
            var stream = contents.openFile(resource);
            Path file = Path.of(resource);
            JsonObject catalog;
            try (var input = stream) {
                if (input == null) continue;
                catalog = read(input, file);
            }
            MobDefinitionLoader.rejectUnknown(catalog, Set.of("classes", "races", "subclasses", "subraces", "mobs", "mob_families", "mob_behaviors"), file);
            for (String key : List.of("classes", "races", "subclasses", "subraces")) if (catalog.has(key))
                for (var value : array(catalog, key, file))
                    characterPacks.put(key + "/" + string(value.getAsJsonObject(), "id", file), mod.getModId());
            for (String key : List.of("subclasses", "subraces")) if (catalog.has(key))
                for (var value : array(catalog, key, file)) options.add(key, value.getAsJsonObject(), file);
            if (catalog.has("mob_behaviors")) for (var value : array(catalog, "mob_behaviors", file))
                mobs.addBehavior(value.getAsJsonObject(), file);
            if (catalog.has("classes"))
                for (var value : array(catalog, "classes", file))
                    loadClass(value.getAsJsonObject(), file, classes, seenClasses);
            if (catalog.has("races"))
                for (var value : array(catalog, "races", file))
                    loadRace(value.getAsJsonObject(), file, races, seenRaces);
            for (String key : List.of("mob_families", "mobs")) if (catalog.has(key))
                for (var value : array(catalog, key, file))
                    mobs.add(value.getAsJsonObject(), file, key.equals("mob_families"), false);
        }
    }

    private static void loadClasses(Path directory, Map<String, CharacterClass> target, Map<String, String> packs) throws IOException {
        Set<String> seen = new HashSet<>();
        for (Path file : files(directory)) {
            JsonObject json = read(file);
            loadClass(json, file, target, seen);
            packs.remove("classes/" + string(json, "id", file));
        }
    }

    private static void loadClass(JsonObject json, Path file, Map<String, CharacterClass> target,
                                  Set<String> seen) {
        requireFields(json, CLASS_FIELDS, file);
        MobDefinitionLoader.rejectUnknown(json, Set.of("id", "name", "hit_die", "saves", "asi_levels", "subclass_level", "equipment", "policy"), file);
        String id = string(json, "id", file);
        String name = string(json, "name", file);
        int hitDie = integer(json, "hit_die", file);
        var saves = new HashSet<Ability>();
        for (JsonElement value : array(json, "saves", file))
            if (!saves.add(Ability.byId(value.getAsString()))) throw new IllegalArgumentException("duplicate save proficiency");
        var levels = new HashSet<Integer>();
        for (var value : array(json, "asi_levels", file))
            if (!levels.add(value.getAsBigDecimal().intValueExact())) throw new IllegalArgumentException("duplicate ASI level");
        var kits = new LinkedHashMap<String, List<CharacterClass.Stack>>();
        object(json, "equipment", file).entrySet().forEach(entry -> {
            var stacks = new ArrayList<CharacterClass.Stack>();
            for (var value : entry.getValue().getAsJsonArray()) {
                var item = value.getAsJsonObject();
                var stack = new CharacterClass.Stack(string(item, "item", file), integer(item, "count", file));
                CharacterEquipment.resolve(stack.item());
                stacks.add(stack);
            }
            kits.put(entry.getKey(), stacks);
        });
        var reference = defaultPolicy;
        if (json.has("policy")) reference = new CharacterPolicy.Reference(string(json, "policy", file));
        CharacterClass characterClass = new CharacterClass(id, name, hitDie, saves, levels,
            integer(json, "subclass_level", file), List.of(), kits, reference);
        policy(characterClass);
        if (seen != null && !seen.add(id))
            throw new IllegalArgumentException("duplicate class id " + id + " in " + file);
        target.put(id, characterClass);
    }

    private static void loadRaces(Path directory, Map<String, CharacterRace> target, Map<String, String> packs) throws IOException {
        Set<String> seen = new HashSet<>();
        for (Path file : files(directory)) {
            JsonObject json = read(file);
            loadRace(json, file, target, seen);
            packs.remove("races/" + string(json, "id", file));
        }
    }

    private static void loadRace(JsonObject json, Path file, Map<String, CharacterRace> target,
                                 Set<String> seen) {
        requireFields(json, RACE_FIELDS, file);
        MobDefinitionLoader.rejectUnknown(json, RACE_FIELDS, file);
        String id = string(json, "id", file);
        String name = string(json, "name", file);
        int speed = integer(json, "speed", file);
        String size = string(json, "size", file);
        var boosts = new EnumMap<Ability, Integer>(Ability.class);
        JsonObject boostJson = object(json, "ability_boosts", file);
        for (var entry : boostJson.entrySet()) {
            boosts.put(Ability.byId(entry.getKey()), integer(boostJson, entry.getKey(), file));
        }
        CharacterRace race = new CharacterRace(id, name, speed, size, boosts, Map.of());
        if (seen != null && !seen.add(id))
            throw new IllegalArgumentException("duplicate race id " + id + " in " + file);
        target.put(id, race);
    }

    private static java.util.List<Path> files(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) return java.util.List.of();
        try (Stream<Path> stream = Files.list(directory)) {
            var files = stream.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".json"))
                .limit(MAX_FILES + 1L)
                .sorted()
                .toList();
            if (files.size() > MAX_FILES) throw new IllegalArgumentException("too many content files in " + directory);
            return files;
        }
    }

    private static JsonObject read(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return read(input, file);
        }
    }

    private static JsonObject read(java.io.InputStream input, Path file) throws IOException {
        byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        if (bytes.length > MAX_FILE_BYTES) throw new IllegalArgumentException("content file too large: " + file);
        String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        try (var reader = new JsonReader(new StringReader(text))) {
            checkKeys(reader, 0);
        }
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) throw new IllegalArgumentException("content file must be an object: " + file);
        return parsed.getAsJsonObject();
    }

    private static void checkKeys(JsonReader reader, int depth) throws IOException {
        if (depth > 48) throw new IllegalArgumentException("content nesting limit");
        switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                var names = new HashSet<String>();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if (!names.add(key)) throw new IllegalArgumentException("duplicate content key: " + key);
                    checkKeys(reader, depth + 1);
                }
                reader.endObject();
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                while (reader.hasNext()) checkKeys(reader, depth + 1);
                reader.endArray();
            }
            default -> reader.skipValue();
        }
    }

    static void requireFields(JsonObject json, Set<String> fields, Path file) {
        for (String field : fields) if (!json.has(field)) throw new IllegalArgumentException("missing " + field + " in " + file);
    }

    static String string(JsonObject json, String field, Path file) {
        JsonElement value = json.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException(field + " must be a string in " + file);
        return value.getAsString();
    }

    static int integer(JsonObject json, String field, Path file) {
        JsonElement value = json.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException(field + " must be a number in " + file);
        return value.getAsBigDecimal().intValueExact();
    }

    private static JsonObject object(JsonObject json, String field, Path file) {
        JsonElement value = json.get(field);
        if (value == null || !value.isJsonObject())
            throw new IllegalArgumentException(field + " must be an object in " + file);
        return value.getAsJsonObject();
    }

    static Iterable<JsonElement> array(JsonObject json, String field, Path file) {
        JsonElement value = json.get(field);
        if (value == null || !value.isJsonArray())
            throw new IllegalArgumentException(field + " must be an array in " + file);
        return value.getAsJsonArray();
    }
}

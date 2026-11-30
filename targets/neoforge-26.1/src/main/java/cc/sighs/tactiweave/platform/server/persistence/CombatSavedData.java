package cc.sighs.tactiweave.platform.server.persistence;

import cc.sighs.tactiweave.domain.encounter.EncounterStateSnapshot;
import cc.sighs.tactiweave.platform.bootstrap.TactiweaveNeoForge;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** Current-format SavedData wrapper. The serialized body contains only common value records. */
public final class CombatSavedData extends SavedData {
    private static final Gson GSON = new GsonBuilder().serializeNulls().registerTypeAdapter(cc.sighs.tactiweave.domain.mob.MobAction.class, new MobActionCodec()).create();
    private static final int NBT_STRING_CHUNK = 30000;
    private static final Codec<CombatSavedData> CODEC = Codec.STRING.listOf().xmap(
        chunks -> new CombatSavedData(String.join("", chunks)), data -> split(data.json));
    public static final SavedDataType<CombatSavedData> TYPE = new SavedDataType<>(
        Identifier.fromNamespaceAndPath("dndturn", "combat_state"),
        CombatSavedData::new, CODEC);

    private String json;
    private EncounterStateSnapshot encodedRules;
    private String encodedRuleJson;
    private record EncodedState(long version, long structuralRevision, String json) {}
    private final java.util.Map<java.util.UUID, EncodedState> activeEncoding = new java.util.HashMap<>();
    private final java.util.Map<java.util.UUID, EncodedState> closedEncoding = new java.util.HashMap<>();

    public CombatSavedData() { this(""); }

    CombatSavedData(String json) { this.json = java.util.Objects.requireNonNull(json); }

    private static List<String> split(String value) {
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < value.length(); start += NBT_STRING_CHUNK)
            chunks.add(value.substring(start, Math.min(value.length(), start + NBT_STRING_CHUNK)));
        if (chunks.isEmpty()) chunks.add("");
        return chunks;
    }

    public String json() { return json; }

    public CombatPersistenceEnvelope envelope() {
        if (json.isEmpty()) return null;
        var root = JsonParser.parseString(json).getAsJsonObject();
        requireFields(root, CombatPersistenceEnvelope.class);
        if (!root.get("rules").isJsonObject()) throw new IllegalArgumentException("invalid rules object");
        requireFields(root.getAsJsonObject("rules"), EncounterStateSnapshot.class);
        if (!root.get("capturedSettings").isJsonObject())
            throw new IllegalArgumentException("invalid capturedSettings object");
        for (var entry : root.getAsJsonObject("capturedSettings").entrySet()) {
            if (!entry.getValue().isJsonObject())
                throw new IllegalArgumentException("invalid capturedSettings entry: " + entry.getKey());
            requireFields(entry.getValue().getAsJsonObject(), CombatPersistenceEnvelope.CapturedSettings.class);
        }
        // Older checkpoints stored the catalog before default profiles became provider-owned.
        for (var value : root.getAsJsonObject("encounterContent").asMap().values()) {
            var encounter = value.getAsJsonObject();
            restoreCatalogDefaults(encounter.getAsJsonObject("content"));
            for (var catalog : encounter.getAsJsonObject("catalogs").asMap().values())
                restoreCatalogDefaults(catalog.getAsJsonObject());
        }
        return GSON.fromJson(root, CombatPersistenceEnvelope.class);
    }

    private static void restoreCatalogDefaults(com.google.gson.JsonObject catalog) {
        if (catalog.has("defaults")) return;
        if (!catalog.keySet().equals(java.util.Set.of("revision", "classes", "races", "mobs", "weapons", "armor")))
            throw new IllegalStateException("unrecognized legacy catalog layout");
        var defaults = cc.sighs.tactiweave.platform.server.character.CharacterContentLoader.preDefaultsCatalog();
        catalog.add("defaults", GSON.toJsonTree(defaults));
    }

    private static void requireFields(com.google.gson.JsonObject value, Class<?> type) {
        for (var field : type.getRecordComponents())
            if (!value.has(field.getName()) || value.get(field.getName()).isJsonNull())
                throw new IllegalArgumentException("missing checkpoint field: " + field.getName());
        if (value.size() != type.getRecordComponents().length)
            throw new IllegalArgumentException("unexpected checkpoint fields: " + type.getSimpleName());
    }

    public void update(CombatPersistenceEnvelope envelope) {
        // Clock-only saves reuse immutable rule/history encoding; metadata remains independently dirty.
        if (encodedRules != envelope.rules()) {
            encodedRuleJson = encodeRules(envelope.rules());
            encodedRules = envelope.rules();
        }
        java.util.Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        metadata.put("cumulativeServerTicks", envelope.cumulativeServerTicks());
        metadata.put("nextSessionSequence", envelope.nextSessionSequence());
        metadata.put("sessionSequences", envelope.sessionSequences());
        metadata.put("capturedSettings", envelope.capturedSettings());
        metadata.put("projectileOrigins", envelope.projectileOrigins());
        metadata.put("projectileDomains", envelope.projectileDomains());
        metadata.put("pendingProjectileAttacks", envelope.pendingProjectileAttacks());
        metadata.put("pendingMerges", envelope.pendingMerges());
        metadata.put("startReceipts", envelope.startReceipts());
        metadata.put("exitReceipts", envelope.exitReceipts());
        metadata.put("exitAuthorizations", envelope.exitAuthorizations());
        metadata.put("leases", envelope.leases());
        metadata.put("abilities", envelope.abilities());
        metadata.put("processes", envelope.processes());
        metadata.put("encounterContent", envelope.encounterContent());
        metadata.put("mergeBindings", envelope.mergeBindings());
        metadata.put("projectileAbilities", envelope.projectileAbilities());
        metadata.put("recoveryAudits", envelope.recoveryAudits());
        metadata.put("participantEffects", envelope.participantEffects());
        metadata.put("turnSettlements", envelope.turnSettlements());
        metadata.put("quarantinedProjectiles", envelope.quarantinedProjectiles());
        String encoded = "{\"rules\":" + encodedRuleJson + "," + GSON.toJson(metadata).substring(1);
        if (!encoded.equals(json)) {
            json = encoded;
            setDirty();
        }
    }

    private String encodeRules(EncounterStateSnapshot rules) {
        java.util.Set<java.util.UUID> activeIds = new java.util.HashSet<>();
        List<String> active = new ArrayList<>();
        for (var encounter : rules.encounters()) {
            activeIds.add(encounter.id());
            EncodedState cached = activeEncoding.get(encounter.id());
            if (cached == null || cached.version() != encounter.version()
                || cached.structuralRevision() != encounter.structuralRevision()) {
                cached = new EncodedState(encounter.version(), encounter.structuralRevision(), GSON.toJson(encounter));
                activeEncoding.put(encounter.id(), cached);
            }
            active.add(cached.json());
        }
        activeEncoding.keySet().retainAll(activeIds);
        java.util.Set<java.util.UUID> closedIds = new java.util.HashSet<>();
        List<String> closed = new ArrayList<>();
        for (var encounter : rules.closed()) {
            closedIds.add(encounter.id());
            EncodedState cached = closedEncoding.get(encounter.id());
            if (cached == null || cached.version() != encounter.version()) {
                cached = new EncodedState(encounter.version(), 0, GSON.toJson(encounter));
                closedEncoding.put(encounter.id(), cached);
            }
            closed.add(cached.json());
        }
        closedEncoding.keySet().retainAll(closedIds);
        return "{\"movementTicksPerTurn\":" + rules.movementTicksPerTurn()
            + ",\"environmentTicks\":" + rules.environmentTicks()
            + ",\"encounters\":[" + String.join(",", active)
            + "],\"closed\":[" + String.join(",", closed)
            + "],\"mergedInto\":" + GSON.toJson(rules.mergedInto())
            + ",\"mergeReceipts\":" + GSON.toJson(rules.mergeReceipts()) + "}";
    }

    private static final class MobActionCodec implements com.google.gson.JsonSerializer<cc.sighs.tactiweave.domain.mob.MobAction>, com.google.gson.JsonDeserializer<cc.sighs.tactiweave.domain.mob.MobAction> {
        public com.google.gson.JsonElement serialize(cc.sighs.tactiweave.domain.mob.MobAction value, java.lang.reflect.Type type, com.google.gson.JsonSerializationContext context) {
            var result = new com.google.gson.JsonObject();
            result.addProperty("kind", value instanceof cc.sighs.tactiweave.domain.mob.MobAction.Attack ? "attack" : "save_area");
            result.add("value", context.serialize(value, value.getClass())); return result;
        }
        public cc.sighs.tactiweave.domain.mob.MobAction deserialize(com.google.gson.JsonElement value, java.lang.reflect.Type type, com.google.gson.JsonDeserializationContext context) {
            var json = value.getAsJsonObject();
            if (!json.keySet().equals(java.util.Set.of("kind", "value"))) throw new IllegalArgumentException("mob action fields");
            return switch (json.get("kind").getAsString()) {
                case "attack" -> context.deserialize(json.get("value"), cc.sighs.tactiweave.domain.mob.MobAction.Attack.class);
                case "save_area" -> context.deserialize(json.get("value"), cc.sighs.tactiweave.domain.mob.MobAction.SaveArea.class);
                default -> throw new IllegalArgumentException("Unsupported saved mob action");
            };
        }
    }
}

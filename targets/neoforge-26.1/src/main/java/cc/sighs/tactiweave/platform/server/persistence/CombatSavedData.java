package cc.sighs.tactiweave.platform.server.persistence;

import cc.sighs.tactiweave.domain.encounter.EncounterStateSnapshot;
import cc.sighs.tactiweave.platform.bootstrap.TactiweaveNeoForge;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.LinkedHashMap;
import com.google.gson.JsonObject;
import cc.sighs.tactiweave.domain.character.RulesCatalog;
import cc.sighs.tactiweave.platform.server.character.EncounterContent;
import cc.sighs.tactiweave.platform.server.character.ParticipantContent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** Current-format SavedData wrapper. The serialized body contains only common value records. */
public final class CombatSavedData extends SavedData {
    private static final Gson GSON = new GsonBuilder().registerTypeAdapterFactory(new cc.sighs.tactiweave.platform.network.RecordFields()).serializeNulls().registerTypeAdapter(cc.sighs.tactiweave.domain.mob.MobAction.class, new MobActionCodec()).create();
    private static final int NBT_STRING_CHUNK = 30000;
    private static final Codec<CombatSavedData> CODEC = Codec.STRING.listOf().xmap(
        chunks -> new CombatSavedData(String.join("", chunks)), data -> split(data.json));
    public static final SavedDataType<CombatSavedData> TYPE = new SavedDataType<>(
        Identifier.fromNamespaceAndPath("dndturn", "combat_state"),
        CombatSavedData::new, CODEC);

    private record Binding(String catalog, Map<UUID, ParticipantContent> participants) {}
    private final Map<UUID, com.google.gson.JsonElement> retainedBindings = new LinkedHashMap<>();
    private final JsonObject retainedCatalogs = new JsonObject();
    boolean contentUnavailable(UUID encounter) { return retainedBindings.containsKey(encounter); }
    Set<UUID> unavailableEncounters() { return Set.copyOf(retainedBindings.keySet()); }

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
        var catalogs = root.remove("catalogs");
        requireFields(root, CombatPersistenceEnvelope.class);
        if (catalogs == null || !catalogs.isJsonObject()) throw new IllegalArgumentException("missing catalog table for encounters " + root.getAsJsonObject("encounterContent").keySet());
        if (!root.get("rules").isJsonObject()) throw new IllegalArgumentException("invalid rules object");
        requireFields(root.getAsJsonObject("rules"), EncounterStateSnapshot.class);
        if (!root.get("capturedSettings").isJsonObject())
            throw new IllegalArgumentException("invalid capturedSettings object");
        for (var entry : root.getAsJsonObject("capturedSettings").entrySet()) {
            if (!entry.getValue().isJsonObject())
                throw new IllegalArgumentException("invalid capturedSettings entry: " + entry.getKey());
            requireFields(entry.getValue().getAsJsonObject(), CombatPersistenceEnvelope.CapturedSettings.class);
        }
        var rawCatalogs = catalogs.getAsJsonObject();
        var decoded = new LinkedHashMap<String, RulesCatalog>();
        var bindings = new LinkedHashMap<UUID, EncounterContent>();
        var unavailable = new LinkedHashMap<UUID, com.google.gson.JsonElement>();
        for (var entry : root.getAsJsonObject("encounterContent").entrySet()) {
            var id = UUID.fromString(entry.getKey());
            try {
                var raw = entry.getValue().getAsJsonObject();
                requireFields(raw, Binding.class);
                for (var member : raw.getAsJsonObject("participants").entrySet())
                    requireFields(member.getValue().getAsJsonObject(), ParticipantContent.class);
                var binding = GSON.fromJson(raw, Binding.class);
                var keys = new java.util.LinkedHashSet<String>();
                keys.add(binding.catalog());
                binding.participants().values().forEach(member -> keys.add(member.catalogRevision()));
                var bound = new LinkedHashMap<String, RulesCatalog>();
                for (String key : keys) {
                    var catalog = decoded.computeIfAbsent(key, name -> {
                        if (!rawCatalogs.has(name)) throw new IllegalArgumentException("missing catalog " + name);
                        var value = rawCatalogs.getAsJsonObject(name);
                        requireFields(value, RulesCatalog.class);
                        return GSON.fromJson(value, RulesCatalog.class);
                    });
                    bound.put(key, catalog);
                }
                bindings.put(id, new EncounterContent(id.toString(), bound.get(binding.catalog()), binding.participants(), bound));
            } catch (RuntimeException invalid) {
                unavailable.put(id, entry.getValue());
                com.mojang.logging.LogUtils.getLogger().error("Preserving unreadable content for encounter {}", id, invalid);
            }
        }
        var index = new JsonObject();
        bindings.forEach((id, content) -> index.addProperty(id.toString(), id.toString()));
        root.add("encounterContent", index);
        var reader = GSON.newBuilder().registerTypeAdapter(EncounterContent.class,
            (com.google.gson.JsonDeserializer<EncounterContent>) (value, type, context) ->
                bindings.get(UUID.fromString(value.getAsString()))).create();
        var envelope = reader.fromJson(root, CombatPersistenceEnvelope.class);
        retainedBindings.clear();
        retainedBindings.putAll(unavailable);
        retainedCatalogs.asMap().clear();
        for (var raw : unavailable.values()) {
            // A malformed reference list may still own any catalog in the original table.
            try {
                var value = raw.getAsJsonObject();
                preserveCatalog(rawCatalogs, value.get("catalog").getAsString());
                for (var member : value.getAsJsonObject("participants").entrySet())
                    preserveCatalog(rawCatalogs, member.getValue().getAsJsonObject().get("catalogRevision").getAsString());
            } catch (RuntimeException incomplete) {
                rawCatalogs.entrySet().forEach(entry -> retainedCatalogs.add(entry.getKey(), entry.getValue()));
                break;
            }
        }
        return envelope;
    }

    private void preserveCatalog(JsonObject source, String key) {
        if (source.has(key)) retainedCatalogs.add(key, source.get(key));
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
        metadata.put("mobTurnGaps", envelope.mobTurnGaps());
        metadata.put("turnProjectileFlights", envelope.turnProjectileFlights());
        var catalogs = new LinkedHashMap<String, RulesCatalog>();
        var bindings = new JsonObject();
        retainedBindings.forEach((id, raw) -> bindings.add(id.toString(), raw));
        envelope.encounterContent().forEach((id, content) -> {
            if (retainedBindings.containsKey(id)) throw new IllegalStateException("encounter content is quarantined: " + id);
            content.catalogs().forEach((key, value) -> {
                var previous = catalogs.putIfAbsent(key, value);
                if (previous != null && !previous.equals(value)) throw new IllegalStateException("catalog identity conflict: " + key);
            });
            bindings.add(id.toString(), GSON.toJsonTree(new Binding(content.content().revision(), content.participants())));
        });
        var catalogTable = retainedCatalogs.deepCopy();
        catalogs.forEach((key, value) -> {
            var raw = GSON.toJsonTree(value);
            if (catalogTable.has(key) && !raw.equals(catalogTable.get(key)))
                throw new IllegalStateException("retained catalog identity conflict: " + key);
            catalogTable.add(key, raw);
        });
        metadata.put("catalogs", catalogTable);
        metadata.put("encounterContent", bindings);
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

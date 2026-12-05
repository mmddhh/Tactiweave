package cc.sighs.tactiweave.platform.server.persistence;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.actor.ActorRuntimeState;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.effect.EffectDefinition;
import cc.sighs.tactiweave.domain.effect.EffectInstance;
import cc.sighs.tactiweave.domain.encounter.operation.TriggeredExecutionRecord;
import cc.sighs.tactiweave.domain.encounter.operation.NativeObservation;
import cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry;
import com.google.gson.*;
import com.mojang.serialization.Codec;
import java.util.*;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** Actor checkpoint validated against current value contracts. SavedData dirty is not a world transaction. */
public final class ActorSavedData extends SavedData {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private ActorDependencyPartition partition = new ActorDependencyPartition();
    private ActorRecordStore records;
    private final Set<UUID> indexed = new LinkedHashSet<>();
    private final Map<UUID, String> unreadable = new HashMap<>();
    public String unavailable(UUID id) { return unreadable.getOrDefault(id, partition.reason(id)); }
    private static final class MissingDefinition extends IllegalStateException {
        MissingDefinition(String id) { super("Missing content: " + id); }
    }
    private static AbilityDefinition ability(String id) {
        var definition = AbilityAdapterRegistry.definitions().find(id);
        if (definition == null) throw new MissingDefinition(id);
        return definition;
    }
    private static final Map<String, Class<? extends ActorStates.Change>> CHANGES = Map.ofEntries(
            Map.entry("learn", ActorStates.Learn.class), Map.entry("forget", ActorStates.Forget.class), Map.entry("prepare", ActorStates.Prepare.class),
            Map.entry("reserve_costs", ActorStates.ReserveCosts.class), Map.entry("settle_costs", ActorStates.SettleCosts.class),
            Map.entry("recover_pools", ActorStates.RecoverPools.class), Map.entry("resource", ActorStates.Resource.class), Map.entry("character", ActorStates.Character.class),
            Map.entry("apply", ActorStates.Apply.class), Map.entry("remove", ActorStates.Remove.class),
            Map.entry("advance", ActorStates.Advance.class), Map.entry("death", ActorStates.Death.class),
            Map.entry("add_stacks", ActorStates.AddStacks.class), Map.entry("consume_stacks", ActorStates.ConsumeStacks.class),
            Map.entry("refresh_duration", ActorStates.RefreshDuration.class));
    private static final Gson GSON = new GsonBuilder().registerTypeAdapterFactory(new cc.sighs.tactiweave.platform.network.RecordFields()).registerTypeAdapter(ActorStates.Change.class, new ChangeCodec())
            .registerTypeAdapter(NativeObservation.class, (JsonDeserializer<NativeObservation>) ActorSavedData::readObservation)
            .registerTypeAdapter(EffectDefinition.class, new DefinitionCodec())
            .registerTypeAdapter(AbilityDefinition.class, new AbilityDefinitionCodec()).create();
    private static NativeObservation readObservation(JsonElement json, java.lang.reflect.Type type, JsonDeserializationContext context) {
        var value = json.getAsJsonObject();
        if (!value.keySet().equals(Set.of("type", "operation", "subject", "certainty", "fields")))
            throw new IllegalArgumentException("unexpected native observation fields");
        return new NativeObservation(value.get("type").getAsString(),
                context.deserialize(value.get("operation"), UUID.class), context.deserialize(value.get("subject"), UUID.class),
                context.deserialize(value.get("certainty"), NativeObservation.Certainty.class),
                context.deserialize(value.get("fields"), new com.google.gson.reflect.TypeToken<Map<String, NativeObservation.Value>>() {}.getType()));
    }

    private static final class AbilityDefinitionCodec implements JsonSerializer<AbilityDefinition>, JsonDeserializer<AbilityDefinition> {
        public JsonElement serialize(AbilityDefinition value, java.lang.reflect.Type type, JsonSerializationContext context) {
            var result = new JsonObject(); result.addProperty("id", value.id()); return result;
        }
        public AbilityDefinition deserialize(JsonElement json, java.lang.reflect.Type type, JsonDeserializationContext context) {
            var value = json.getAsJsonObject();
            if (!value.keySet().equals(Set.of("id"))) throw new IllegalArgumentException("invalid definition reference");
            return ability(value.get("id").getAsString());
        }
    }
    /** Persistent references resolve only against the startup-frozen definitions; no embedded executable semantics. */
    private static final class DefinitionCodec implements JsonSerializer<EffectDefinition>, JsonDeserializer<EffectDefinition> {
        public JsonElement serialize(EffectDefinition value, java.lang.reflect.Type type, JsonSerializationContext context) {
            var result = new JsonObject(); result.addProperty("id", value.id()); return result;
        }
        public EffectDefinition deserialize(JsonElement json, java.lang.reflect.Type type, JsonDeserializationContext context) {
            var value = json.getAsJsonObject();
            if (!value.keySet().equals(Set.of("id"))) throw new IllegalArgumentException("invalid definition reference");
            String id = value.get("id").getAsString();
            try { return AbilityAdapterRegistry.effects().require(id); }
            catch (IllegalStateException absent) { throw new MissingDefinition(id); }
        }
    }
    private static final class ChangeCodec implements JsonSerializer<ActorStates.Change>, JsonDeserializer<ActorStates.Change> {
        public JsonElement serialize(ActorStates.Change value, java.lang.reflect.Type type, JsonSerializationContext context) {
            var result = new JsonObject();
            String kind = CHANGES.entrySet().stream().filter(e -> e.getValue() == value.getClass()).findFirst().orElseThrow().getKey();
            result.addProperty("kind", kind); result.add("value", context.serialize(value, value.getClass())); return result;
        }
        public ActorStates.Change deserialize(JsonElement json, java.lang.reflect.Type type, JsonDeserializationContext context) {
            var root = json.getAsJsonObject();
            if (!root.keySet().equals(Set.of("kind", "value"))) throw new IllegalArgumentException("invalid actor command fields");
            var target = CHANGES.get(root.get("kind").getAsString());
            if (target == null) throw new JsonParseException("unknown actor command kind");
            if (target == ActorStates.Character.class) {
                var fields = root.getAsJsonObject("value");
                if (!fields.has("state") || !Set.of("state", "creation").containsAll(fields.keySet()))
                    throw new JsonParseException("invalid character command fields");
            }
            ActorStates.Change change = context.deserialize(root.get("value"), target);
            if (change instanceof ActorStates.Character character) validateExtension(character.state());
            return change;
        }
    }
    private record Checkpoint(Map<UUID, ActorStates.State> actors, List<ActorStates.Receipt> receipts,
                              List<ActorStates.Upgrade> upgrades, Map<UUID, ActorStates.CreationOutcome> creations,
                              Map<UUID, String> faults, List<ActorStates.ReactionDelivery> deliveries, List<TriggeredExecutionRecord> invocations,
                              Map<UUID, List<ActorStates.SimulationRange>> simulationArchive) {
        Checkpoint {
            actors = Map.copyOf(actors); receipts = List.copyOf(receipts); creations = Map.copyOf(creations);
            upgrades = List.copyOf(upgrades);
            faults = Map.copyOf(faults);
            deliveries = List.copyOf(deliveries);
            invocations = List.copyOf(invocations);
            simulationArchive = Map.copyOf(simulationArchive);
        }
    }
    private static final Codec<ActorSavedData> CODEC = Codec.STRING.listOf().xmap(
            chunks -> new ActorSavedData(join(chunks)), data -> split(data.json));
    public static final SavedDataType<ActorSavedData> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath("dndturn", "actor_state"), ActorSavedData::new, CODEC);
    private String json;
    public ActorSavedData() { this(""); }
    ActorSavedData(String json) { this.json = json; }
    private static String join(List<String> chunks) {
        long length = chunks.stream().mapToLong(s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum();
        if (length > MAX_BYTES || chunks.size() > 1024) throw new IllegalArgumentException("actor checkpoint size");
        return String.join("", chunks);
    }
    private static List<String> split(String json) {
        var chunks = new ArrayList<String>();
        for (int start = 0; start < json.length(); start += 30000) chunks.add(json.substring(start, Math.min(start + 30000, json.length())));
        return List.copyOf(chunks);
    }
    String json() { return json; }
    public ActorStates restore(java.nio.file.Path directory) {
        records = new ActorRecordStore(directory);
        var document = emptyCheckpoint();
        indexed.clear();
        unreadable.clear();
        if (!json.isEmpty()) {
            var root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.keySet().equals(Set.of("actors"))) throw new IllegalArgumentException("invalid actor index");
            for (var value : root.getAsJsonArray("actors")) {
                if (!indexed.add(UUID.fromString(value.getAsString())) || indexed.size() > 4096)
                    throw new IllegalArgumentException("duplicate actor or index capacity");
            }
        }
        boolean discovered;
        try {
            discovered = indexed.addAll(records.discover());
        } catch (java.io.IOException invalid) { throw new java.io.UncheckedIOException(invalid); }
        if (indexed.size() > 4096) throw new IllegalArgumentException("actor index capacity");
        boolean needsPartition = false;
        for (UUID actor : indexed) {
            try {
                var sections = records.read(actor);
                var local = emptyCheckpoint();
                for (var section : ActorStates.Section.values()) {
                    var rows = sections.get(section);
                    if (!rows.keySet().equals(fields(section))) throw new IllegalArgumentException("invalid " + section + " fields");
                    append(local, rows);
                }
                if (!local.getAsJsonObject("actors").keySet().equals(Set.of(actor.toString())))
                    throw new IllegalArgumentException("actor record identity mismatch");
                try { restoreValues(local); }
                catch (MissingDefinition missing) {
                    needsPartition = true;
                    com.mojang.logging.LogUtils.getLogger().warn("Actor {} awaits {}", actor, missing.getMessage());
                }
                append(document, local);
            } catch (RuntimeException | java.io.IOException invalid) {
                unreadable.put(actor, "Unreadable actor checkpoint: " + invalid.getMessage());
                com.mojang.logging.LogUtils.getLogger().error("Preserving unreadable actor {}", actor, invalid);
            }
        }
        partition = new ActorDependencyPartition();
        var available = needsPartition || !unreadable.isEmpty()
            ? partition.available(document, ActorSavedData::missingDefinition, unreadable) : document;
        var owner = restoreValues(available);
        owner.changedActors().forEach(owner::checkpointed);
        if (discovered) updateIndex();
        return owner;
    }

    private void updateIndex() {
        json = GSON.toJson(Map.of("actors", indexed));
        setDirty();
    }

    private static Set<String> fields(ActorStates.Section section) {
        return switch (section) {
            case CURRENT -> Set.of("actors", "faults");
            case PENDING -> Set.of("receipts", "creations", "invocations", "deliveries");
            case HISTORY -> Set.of("receipts", "upgrades", "creations", "invocations", "deliveries", "simulationArchive");
        };
    }

    private static JsonObject emptyCheckpoint() {
        var result = new JsonObject();
        for (String field : List.of("actors", "faults", "simulationArchive", "creations")) result.add(field, new JsonObject());
        for (String field : List.of("receipts", "upgrades", "invocations", "deliveries")) result.add(field, new JsonArray());
        return result;
    }

    private static void append(JsonObject target, JsonObject source) {
        for (var entry : source.entrySet()) {
            var current = target.get(entry.getKey());
            if (current.isJsonArray()) current.getAsJsonArray().addAll(entry.getValue().getAsJsonArray());
            else for (var row : entry.getValue().getAsJsonObject().entrySet()) {
                if (current.getAsJsonObject().has(row.getKey())) throw new IllegalArgumentException("duplicate actor checkpoint row " + row.getKey());
                current.getAsJsonObject().add(row.getKey(), row.getValue());
            }
        }
    }

    private static String missingDefinition(ActorDependencyPartition.Entry entry) {
        try {
            switch (entry.section()) {
                case "actors" -> validateGrants(GSON.fromJson(entry.value(), ActorStates.State.class));
                case "receipts" -> GSON.fromJson(entry.value(), ActorStates.Receipt.class);
                case "invocations" -> GSON.fromJson(entry.value(), TriggeredExecutionRecord.class);
                case "deliveries" -> GSON.fromJson(entry.value(), ActorStates.ReactionDelivery.class);
            }
        } catch (MissingDefinition missing) { return missing.getMessage(); }
        return null;
    }
    private static void validateGrants(ActorStates.State state) {
        validateExtension(state.persistent().character());
        state.persistent().grants().values().forEach(grant ->
            ability(grant.ability()).validateLearning(grant.requiresPreparation()));
    }
    private static void validateExtension(cc.sighs.tactiweave.domain.character.CharacterState character) {
        var extension = character.extension();
        if (extension == null) return;
        var policy = cc.sighs.tactiweave.platform.server.character.CharacterContentLoader.registeredPolicy(extension.policy());
        if (policy == null) throw new MissingDefinition(extension.policy().id());
        policy.validateExtension(extension);
    }
    private static ActorStates restoreValues(JsonObject document) {
        var owner = new ActorStates();
        var saved = GSON.fromJson(document, Checkpoint.class);
        var states = new LinkedHashMap<UUID, ActorStates.State>();
        saved.actors().forEach((id, state) -> {
            validateGrants(state);
            var effects = new LinkedHashMap<UUID, EffectInstance>();
            state.runtime().effects().forEach((key, value) -> { if (value.definition().persist()) effects.put(key, value); });
            long revision = effects.size() == state.runtime().effects().size() ? state.revision() : Math.addExact(state.revision(), 1);
            states.put(id, new ActorStates.State(revision, state.persistent(), new ActorRuntimeState(effects), state.clocks()));
        });
        owner.restore(states, saved.receipts()); owner.restoreUpgrades(saved.upgrades()); owner.restoreFaults(saved.faults()); owner.restoreDeliveries(saved.deliveries());
        saved.creations().forEach(owner::finishCreation);
        owner.restoreInvocations(saved.invocations());
        owner.restoreSimulationArchive(saved.simulationArchive());
        return owner;
    }
    public void update(ActorStates owner) {
        for (var actor : owner.changedActors()) {
            if (unavailable(actor) != null) throw new IllegalStateException("cannot overwrite unavailable actor " + actor);
            var sections = indexed.contains(actor) ? owner.changedSections(actor) : EnumSet.allOf(ActorStates.Section.class);
            var changed = new EnumMap<ActorStates.Section, JsonObject>(ActorStates.Section.class);
            for (var section : sections) changed.put(section, encode(owner, actor, section));
            records.commit(actor, changed);
            if (indexed.add(actor)) updateIndex();
            owner.checkpointed(actor);
        }
    }

    private static JsonObject encode(ActorStates owner, UUID actor, ActorStates.Section section) {
        var rows = new JsonObject();
        if (section == ActorStates.Section.CURRENT) {
            rows.add("actors", GSON.toJsonTree(Map.of(actor, owner.state(actor))));
            String fault = owner.faultReason(actor);
            rows.add("faults", GSON.toJsonTree(fault == null ? Map.of() : Map.of(actor, fault)));
            return rows;
        }
        boolean pending = section == ActorStates.Section.PENDING;
        rows.add("deliveries", GSON.toJsonTree(owner.deliveries(actor, pending)));
        rows.add("invocations", GSON.toJsonTree(owner.invocations(actor, pending)));
        var receipts = owner.receipts(actor, pending);
        var creations = new LinkedHashMap<UUID, ActorStates.CreationOutcome>();
        for (var receipt : receipts) {
            var id = receipt.command().operation();
            var outcome = owner.creation(id);
            if (outcome != null) creations.put(id, outcome);
        }
        rows.add("receipts", GSON.toJsonTree(receipts));
        rows.add("creations", GSON.toJsonTree(creations));
        if (!pending) {
            rows.add("upgrades", GSON.toJsonTree(owner.upgrades(actor)));
            var archive = owner.simulationArchive(actor);
            rows.add("simulationArchive", GSON.toJsonTree(archive.isEmpty() ? Map.of() : Map.of(actor, archive)));
        }
        return rows;
    }
}

package cc.sighs.tactiweave.platform.server.persistence;

import com.google.gson.*;
import java.util.*;

/** Keeps unavailable definitions and the records referring to the same actors or operations together. */
final class ActorDependencyPartition {
    record Entry(String section, String key, JsonElement value) {
        void append(JsonObject document) {
            if (key == null) document.getAsJsonArray(section).add(value);
            else {
                var map = document.getAsJsonObject(section);
                if (map.has(key)) throw new IllegalStateException("retained actor checkpoint key conflict");
                map.add(key, value);
            }
        }
    }
    private final List<Entry> retained = new ArrayList<>();
    private final Map<UUID, String> reasons = new HashMap<>();
    String reason(UUID id) { return reasons.get(id); }
    boolean empty() { return retained.isEmpty(); }

    JsonObject available(JsonObject document, java.util.function.Function<Entry, String> missing) {
        var entries = new ArrayList<Entry>();
        var result = new JsonObject();
        document.entrySet().forEach(section -> {
            String name = section.getKey();
            if (section.getValue().isJsonArray()) {
                result.add(name, new JsonArray());
                for (var row : section.getValue().getAsJsonArray()) entries.add(new Entry(name, null, row));
            } else {
                result.add(name, new JsonObject());
                section.getValue().getAsJsonObject().entrySet().forEach(row ->
                    entries.add(new Entry(name, row.getKey(), row.getValue())));
            }
        });
        var index = new HashMap<UUID, List<Integer>>();
        var identities = new ArrayList<Set<UUID>>();
        var blocked = new HashMap<Integer, String>();
        var queue = new ArrayDeque<Integer>();
        for (int i = 0; i < entries.size(); i++) {
            var row = entries.get(i);
            var ids = new HashSet<UUID>();
            if (row.key() != null) ids.add(UUID.fromString(row.key()));
            switch (row.section()) {
                case "actors", "receipts", "deliveries", "creations", "invocations" -> collect(row.value(), ids);
                case "faults", "simulationArchive" -> { /* Only the owning map key is a reference. */ }
                default -> throw new IllegalArgumentException("unknown checkpoint section " + row.section());
            }
            identities.add(ids);
            for (var id : ids) index.computeIfAbsent(id, ignored -> new ArrayList<>()).add(i);
            String reason = missing.apply(row);
            if (reason != null) { blocked.put(i, reason); queue.add(i); }
        }
        while (!queue.isEmpty()) {
            int i = queue.remove();
            for (var id : identities.get(i)) {
                if (reasons.putIfAbsent(id, blocked.get(i)) != null) continue;
                for (int linked : index.get(id))
                    if (blocked.putIfAbsent(linked, blocked.get(i)) == null) queue.add(linked);
            }
        }
        for (int i = 0; i < entries.size(); i++) {
            if (blocked.containsKey(i)) retained.add(entries.get(i));
            else entries.get(i).append(result);
        }
        return result;
    }
    private static final Set<String> REFERENCES = Set.of("id", "operation", "root", "actor", "other", "cause",
        "source", "subject", "target", "entity", "directSource", "instance", "effect", "grant", "event",
        "reservation", "sourceOperation", "sourceActor", "application", "dropEntity", "prepared");
    private static final Set<String> KEYED_REFERENCES = Set.of("grants", "effects", "resourceHolds");

    private static final Set<String> VALUE_FIELDS = Set.of("character", "dependencies", "resources", "costs", "capacities", "item");
    private static void collect(JsonElement value, Set<UUID> ids) {
        if (value.isJsonArray()) {
            value.getAsJsonArray().forEach(item -> collect(item, ids));
            return;
        }
        if (!value.isJsonObject()) return;
        for (var field : value.getAsJsonObject().entrySet()) {
            var name = field.getKey();
            var child = field.getValue();
            // These maps contain provider or Minecraft values, not ledger references.
            if (VALUE_FIELDS.contains(name)) continue;
            if (name.equals("fields") && child.isJsonObject()) {
                for (var observation : child.getAsJsonObject().entrySet()) {
                    var typed = observation.getValue().getAsJsonObject();
                    if ("IDENTITY".equals(typed.get("type").getAsString())) addIdentity(typed.get("encoded").getAsString(), ids);
                }
            } else if (KEYED_REFERENCES.contains(name) && child.isJsonObject()) {
                for (var entry : child.getAsJsonObject().entrySet()) {
                    addIdentity(entry.getKey(), ids);
                    if (!name.equals("resourceHolds")) collect(entry.getValue(), ids);
                }
            } else if (child.isJsonArray() && (name.equals("prepared") || name.equals("grants"))) {
                for (var item : child.getAsJsonArray()) {
                    if (item.isJsonPrimitive()) addIdentity(item.getAsString(), ids);
                    else collect(item, ids);
                }
            } else if (REFERENCES.contains(name) && child.isJsonPrimitive()) {
                addIdentity(child.getAsString(), ids);
            } else collect(child, ids);
        }
    }
    private static void addIdentity(String text, Set<UUID> ids) {
        if (text.length() != 36) return;
        try { ids.add(UUID.fromString(text)); } catch (IllegalArgumentException ignored) { }
    }
    void preserve(JsonObject document) { retained.forEach(entry -> entry.append(document)); }
}

package cc.sighs.tactiweave.domain.mob;

import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.*;

/** A content entry before inheritance. Leaf values belong to the content reader. */
public record MobTemplate<T>(String id, String parent, String source, String pack,
                             Map<String, T> fields, Map<String, Map<String, T>> keyed) {
    public static final Set<String> KEYED_FIELDS = Set.of("abilities", "saves", "speeds");

    public MobTemplate {
        FactKey.requireId(id);
        if (parent != null) FactKey.requireId(parent);
        Objects.requireNonNull(source);
        fields = Map.copyOf(fields);
        if (!Collections.disjoint(fields.keySet(), KEYED_FIELDS) || !KEYED_FIELDS.containsAll(keyed.keySet()))
            throw new IllegalArgumentException(source + " " + id + " invalid template fields");
        var maps = new LinkedHashMap<String, Map<String, T>>();
        keyed.forEach((key, value) -> maps.put(key, Map.copyOf(value)));
        keyed = Map.copyOf(maps);
    }

    public record Resolved<T>(Map<String, T> fields, Map<String, Map<String, T>> keyed, Set<String> packs) {}

    public Resolved<T> resolve(Map<String, MobTemplate<T>> families) {
        var ancestors = new ArrayDeque<MobTemplate<T>>();
        var visited = new HashSet<String>();
        var entry = this;
        while (true) {
            ancestors.push(entry);
            if (entry.parent == null) break;
            if (!visited.add(entry.parent)) throw new IllegalArgumentException(entry.source + " " + entry.id + " parent cycle");
            var next = families.get(entry.parent);
            if (next == null) throw new IllegalArgumentException(entry.source + " " + entry.id + " unknown parent " + entry.parent);
            entry = next;
        }
        var values = new LinkedHashMap<String, T>();
        var maps = new LinkedHashMap<String, Map<String, T>>();
        var packs = new LinkedHashSet<String>();
        for (var ancestor : ancestors) {
            if (ancestor.pack != null) packs.add(ancestor.pack);
            values.putAll(ancestor.fields);
            ancestor.keyed.forEach((key, patch) -> maps.computeIfAbsent(key, ignored -> new LinkedHashMap<>()).putAll(patch));
        }
        maps.replaceAll((key, value) -> Map.copyOf(value));
        return new Resolved<>(Map.copyOf(values), Map.copyOf(maps), Set.copyOf(packs));
    }
}

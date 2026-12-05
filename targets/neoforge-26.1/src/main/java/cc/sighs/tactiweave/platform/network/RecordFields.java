package cc.sighs.tactiweave.platform.network;

import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.Progression;
import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Reject unknown record fields and missing required values before decoding. */
public final class RecordFields implements TypeAdapterFactory {
    private static final Map<Class<?>, Set<String>> REQUIRED = Map.of(
        Progression.class, Set.of("raceId", "classId", "level", "pendingAsi", "asiLevels"),
        ActorStates.Upgrade.class, Set.of("operation", "actor", "expectedRevision", "level", "cost"),
        ActorStates.CreationOutcome.class, Set.of("grants", "unknown"));

    public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
        var raw = type.getRawType();
        if (!raw.isRecord() || !raw.getPackageName().startsWith("cc.sighs.tactiweave.domain.")) return null;
        if (ActorStates.Change.class.isAssignableFrom(raw) || cc.sighs.tactiweave.domain.mob.MobAction.class.isAssignableFrom(raw)) return null;
        var required = new java.util.HashSet<>(REQUIRED.getOrDefault(raw, Set.of()));
        for (var field : raw.getRecordComponents()) if (field.getType().isPrimitive()) required.add(field.getName());
        var allowed = Arrays.stream(type.getRawType().getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName).collect(Collectors.toUnmodifiableSet());
        var delegate = gson.getDelegateAdapter(this, type);
        return new TypeAdapter<T>() {
            public void write(JsonWriter writer, T value) throws IOException { delegate.write(writer, value); }
            public T read(JsonReader reader) {
                var fields = JsonParser.parseReader(reader).getAsJsonObject();
                if (!allowed.containsAll(fields.keySet()) || required.stream().anyMatch(name ->
                    !fields.has(name) || fields.get(name).isJsonNull()))
                    throw new JsonParseException("invalid checkpoint fields for " + type);
                return delegate.fromJsonTree(fields);
            }
        }.nullSafe();
    }
}

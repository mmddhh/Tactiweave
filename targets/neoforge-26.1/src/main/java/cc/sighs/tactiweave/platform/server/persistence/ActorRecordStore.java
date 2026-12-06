package cc.sighs.tactiweave.platform.server.persistence;

import cc.sighs.tactiweave.domain.actor.ActorStates.Section;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** A pointer switch commits all changed sections for one actor together. */
final class ActorRecordStore {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private final Path root;
    private final Map<UUID, Map<Section, UUID>> committed = new HashMap<>();

    private final Set<UUID> cleanup = new HashSet<>();

    ActorRecordStore(Path root) { this.root = root; }

    Set<UUID> discover() throws IOException {
        var actors = new LinkedHashSet<UUID>();
        if (Files.notExists(root)) return actors;
        try (var dirs = Files.newDirectoryStream(root)) {
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir)) continue;
                actors.add(UUID.fromString(dir.getFileName().toString()));
                if (actors.size() > 4096) throw new IOException("actor directory capacity");
            }
        }
        return actors;
    }

    private static JsonObject read(Path path) throws IOException {
        if (Files.size(path) > MAX_BYTES) throw new IOException("actor record exceeds capacity: " + path);
        String json = Files.readString(path);
        var reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(json));
        reader.setNestingLimit(64);
        var value = JsonParser.parseReader(reader).getAsJsonObject();
        if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) throw new IOException("trailing actor record data");
        return value;
    }

    Map<Section, JsonObject> read(UUID actor) throws IOException {
        Path dir = root.resolve(actor.toString());
        var index = read(dir.resolve("index.json"));
        if (index.size() != Section.values().length) throw new IOException("incomplete actor record index");
        var pointers = new EnumMap<Section, UUID>(Section.class);
        var values = new EnumMap<Section, JsonObject>(Section.class);
        for (var section : Section.values()) {
            var ref = UUID.fromString(index.get(section.name()).getAsString());
            pointers.put(section, ref);
            values.put(section, read(dir.resolve(ref + ".json")));
        }
        committed.put(actor, Map.copyOf(pointers));
        cleanup.add(actor);
        return values;
    }

    void commit(UUID actor, Map<Section, JsonObject> changes) {
        Path dir = root.resolve(actor.toString());
        var previous = committed.getOrDefault(actor, Map.of());
        if (previous.isEmpty() && Files.exists(dir.resolve("index.json")))
            throw new IllegalStateException("actor record has not been validated: " + actor);
        var next = new EnumMap<Section, UUID>(Section.class);
        next.putAll(previous);
        try {
            Files.createDirectories(dir);
            for (var entry : changes.entrySet()) {
                var ref = UUID.randomUUID();
                write(dir.resolve(ref + ".json"), entry.getValue());
                next.put(entry.getKey(), ref);
            }
            if (next.size() != Section.values().length) throw new IllegalStateException("incomplete actor checkpoint");
            var index = new JsonObject();
            next.forEach((section, ref) -> index.addProperty(section.name(), ref.toString()));
            Path pending = dir.resolve(UUID.randomUUID() + ".tmp");
            write(pending, index);
            Files.move(pending, dir.resolve("index.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            committed.put(actor, Map.copyOf(next));
        } catch (IOException error) {
            cleanup.add(actor);
            throw new UncheckedIOException("writing actor " + actor, error);
        }
        for (var old : previous.values()) {
            if (next.containsValue(old)) continue;
            try { Files.deleteIfExists(dir.resolve(old + ".json")); }
            catch (IOException error) { cleanup.add(actor); }
        }
        if (cleanup.remove(actor)) {
            try (var files = Files.newDirectoryStream(dir)) {
                for (var file : files) {
                    String name = file.getFileName().toString();
                    if (!name.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(json|tmp)")) continue;
                    if (!next.containsValue(UUID.fromString(name.substring(0, 36)))) Files.deleteIfExists(file);
                }
            } catch (IOException error) {
                cleanup.add(actor);
                com.mojang.logging.LogUtils.getLogger().warn("Could not remove superseded records for actor {}", actor, error);
            }
        }
    }

    private static void write(Path path, JsonObject value) throws IOException {
        byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("actor record exceeds capacity");
        try (var channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            var buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            // No per-record fsync: the previous force(true) per section file dominated the
            // server tick once a few actors changed (hundreds of milliseconds per persist).
        }
    }
}

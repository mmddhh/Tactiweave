package cc.sighs.dndturn.platform.client.ui;

import static cc.sighs.dndturn.platform.client.ui.CharacterUi.*;

import cc.sighs.dndturn.domain.character.DndLeveling;
import cc.sighs.dndturn.platform.ModIdentity;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Element;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/** Localized descriptions shared by the creation preview and the read-only sheet. */
final class CharacterFeatures {
    private static final Identifier DATA = Identifier.fromNamespaceAndPath(ModIdentity.MOD_ID, "class_features.json");
    private static Map<String, Progression> cache;

    private record Progression(Map<Integer, List<String>> levels,
                               Map<String, Map<Integer, List<String>>> subclasses) {
        Progression {
            levels = Map.copyOf(levels);
            subclasses = subclasses.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                Map.Entry::getKey, entry -> Map.copyOf(entry.getValue())));
        }
    }

    private CharacterFeatures() {}

    static void invalidate() { cache = null; }

    private static Progression progression(String classId) {
        if (cache == null) {
            try (var reader = Minecraft.getInstance().getResourceManager().openAsReader(DATA)) {
                var type = new TypeToken<Map<String, Progression>>() {};
                cache = Map.copyOf(new Gson().fromJson(reader, type));
            } catch (IOException | RuntimeException error) {
                LogUtils.getLogger().warn("Could not load character feature descriptions from {}", DATA, error);
                cache = Map.of();
            }
        }
        return cache.get(path(classId));
    }

    private static String path(String id) { return id.substring(id.indexOf(':') + 1); }

    static void overview(Element parent, String classId) {
        var data = progression(classId);
        if (data == null) return;
        node(parent, "div", "section-label", tr("screen.dndclasses.creation.level_features"));
        row(parent, 1, data.levels.getOrDefault(1, List.of()));
    }

    static void levels(Element parent, String classId, String subclassId) {
        var data = progression(classId);
        boolean base = subclassId.isEmpty();
        var levels = data == null ? null : base ? data.levels : data.subclasses.get(path(subclassId));
        if (levels == null) {
            node(parent, "div", "empty-state", tr(base ? "screen.dndclasses.creation.no_level_data"
                : "screen.dndclasses.creation.no_subclass_data"));
            return;
        }
        if (base) node(parent, "div", "section-label", tr("screen.dndclasses.creation.level_features"));
        for (int level = 1; level <= DndLeveling.MAX_LEVEL; level++) {
            var items = levels.getOrDefault(level, List.of());
            if (base || !items.isEmpty()) row(parent, level, items);
        }
    }

    static void gained(Element parent, String classId, String subclassId, int currentLevel) {
        node(parent, "div", "section-label", tr("screen.dndclasses.sheet.gained_features"));
        var data = progression(classId);
        boolean any = false;
        if (data != null) {
            var subclass = data.subclasses.getOrDefault(path(subclassId), Map.of());
            for (int level = 1; level <= DndLeveling.clampLevel(currentLevel); level++) {
                var items = new ArrayList<>(data.levels.getOrDefault(level, List.of()));
                items.addAll(subclass.getOrDefault(level, List.of()));
                if (items.isEmpty()) continue;
                row(parent, level, items);
                any = true;
            }
        }
        if (!any) node(parent, "div", "empty-state", tr("screen.dndclasses.sheet.no_features"));
    }

    private static void row(Element parent, int level, List<String> items) {
        var row = node(parent, "div", items.isEmpty() ? "level-row empty" : "level-row", "");
        var head = node(row, "div", "level-head", "");
        node(head, "span", "level-badge", "Lv " + level);
        node(head, "span", "level-prof", tr("screen.dndclasses.creation.level_prof") + DndLeveling.proficiencyBonus(level));
        var list = node(row, "div", "level-items", "");
        if (items.isEmpty()) node(list, "div", "level-none", "-");
        for (String item : items) {
            var feature = node(list, "div", "feature", "");
            var title = node(feature, "div", "feature-title", "");
            String key = "feature.dndclasses." + item;
            node(title, "span", "feature-name", tr(key) + tr(key + ".subtitle"));
        }
    }
}

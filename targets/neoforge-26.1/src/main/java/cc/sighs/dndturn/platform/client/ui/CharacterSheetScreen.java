package cc.sighs.dndturn.platform.client.ui;

import static cc.sighs.dndturn.platform.client.ui.CharacterUi.*;

import cc.sighs.dndturn.domain.character.DndLeveling;
import cc.sighs.dndturn.platform.client.ClientSession;
import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Read-only sheet mode of the same classes page. */
public final class CharacterSheetScreen extends ApricityScreen {
    private static final String SHEET = "screen.dndclasses.sheet.";
    private record Slot(int cur, int max) {}
    private record Sheet(@SerializedName("class") String classId, String hitDie, String subclass,
                         int level, int proficiency, int exp, int expLevelStart, int expToNext,
                         float hp, float hpMax, int ac, int weightCapacity, Map<String, Integer> abilities,
                         Map<String, Slot> slots, int pendingAsi, boolean subclassAvailable) {}

    private final Sheet sheet;
    private Document bound;
    private long generation = -1;

    public CharacterSheetScreen(String json) {
        super("dndturn/class_creation.html");
        sheet = new Gson().fromJson(json, Sheet.class);
    }

    public static void receiveSheet(CharacterProtocol.Sheet payload, IPayloadContext context) {
        ClientSession.enqueue(context, () -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null && minecraft.level != null) {
                minecraft.setScreen(new CharacterSheetScreen(payload.json()));
            }
        });
    }

    @Override
    public void tick() {
        super.tick();
        Document document = getLinkedDocument();
        if (document == null || !document.isActive() || document == bound && document.isCurrentGeneration(generation)) return;
        var body = document.getElementById("character-sheet-body");
        if (body == null) return;
        bound = document;
        generation = document.getRefreshGeneration();
        try (var ignored = Document.withContext(document)) {
            text(document.getElementById("tome-title"), tr(SHEET + "character"));
            for (var id : List.of("col-left", "col-mid", "col-right", "step-tabs", "grimoire-footer", "page-loading"))
                hidden(document.getElementById(id), true);
            hidden(document.getElementById("sheet-view"), false);
            hidden(document.getElementById("sheet-actions"), sheet.pendingAsi <= 0 && !sheet.subclassAvailable);
            bindAction(document, "asi", sheet.pendingAsi > 0);
            bindAction(document, "subclass", sheet.subclassAvailable);
            clear(body);
            if (sheet.classId == null || sheet.classId.isBlank()) {
                node(body, "div", "empty-state", tr(SHEET + "unknown_class"));
                return;
            }
            profile(node(body, "div", "sheet-profile", ""));
            CharacterFeatures.gained(node(body, "div", "sheet-features", ""), sheet.classId, sheet.subclass, sheet.level);
        }
    }

    private void bindAction(Document document, String action, boolean available) {
        var button = document.getElementById("sheet-" + action);
        hidden(button, !available);
        if (!available) return;
        long expectedGeneration = generation;
        button.addEventListener("click", event -> {
            Minecraft game = Minecraft.getInstance();
            if (game.screen == this && game.getConnection() != null && document == getLinkedDocument()
                    && document.isCurrentGeneration(expectedGeneration))
                ClientPacketDistributor.sendToServer(new CharacterProtocol.SheetAction(action));
        });
    }

    private void profile(Element parent) {
        String key = "class.dndclasses." + sheet.classId;
        hero(parent, sheet.classId, tr(key), tr(key + ".subtitle") + (sheet.subclass.isEmpty() ? ""
            : "  " + tr("subclass.dndclasses." + sheet.subclass + ".name")));
        var stats = node(parent, "div", "stat-grid", "");
        stat(stats, SHEET + "level", "Lv " + sheet.level);
        stat(stats, SHEET + "proficiency", "+" + sheet.proficiency);
        stat(stats, "screen.dndclasses.creation.hit_die", sheet.hitDie);
        experience(parent);
        node(parent, "div", "section-label", tr(SHEET + "resources"));
        var resources = node(parent, "div", "stat-grid", "");
        stat(resources, SHEET + "hp", Math.round(sheet.hp) + " / " + Math.round(sheet.hpMax));
        stat(resources, SHEET + "ac", Integer.toString(sheet.ac));
        stat(resources, SHEET + "carry", Integer.toString(sheet.weightCapacity));
        node(parent, "div", "section-label", tr("screen.dndclasses.creation.abilities"));
        abilities(parent, ability -> sheet.abilities.get(ability.id()));
        if (sheet.slots != null) {
            node(parent, "div", "section-label", tr(SHEET + "slots"));
            var row = node(parent, "div", "rune-row", "");
            if (sheet.slots.isEmpty()) node(row, "span", "rune", "-");
            sheet.slots.forEach((ring, slot) -> node(row, "span", "rune",
                tr(SHEET + "slot_ring") + " " + ring + "  " + slot.cur + "/" + slot.max));
        }
        node(parent, "p", "detail-desc", tr(key + ".desc"));
    }

    private void experience(Element parent) {
        var block = node(parent, "div", "exp-block", "");
        var line = node(block, "div", "exp-line", "");
        boolean maxed = sheet.level >= DndLeveling.MAX_LEVEL;
        node(line, "span", "exp-label", tr(SHEET + "experience"));
        node(line, "span", "exp-value", sheet.exp + " / " + (maxed ? tr(SHEET + "max_level") : sheet.expToNext));
        int span = sheet.expToNext - sheet.expLevelStart;
        int percent = maxed ? 100 : span <= 0 ? 0
            : Math.clamp(Math.round(100.0 * (sheet.exp - sheet.expLevelStart) / span), 0, 100);
        var track = node(block, "div", "progress", "");
        node(track, "div", "progress-bar", "").setAttribute("style", "width: " + percent + "%");
    }
}

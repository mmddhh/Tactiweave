package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.state.ClientInspection;
import cc.sighs.dndturn.platform.client.ui.TacticalOverlay.LayoutKey;
import java.util.List;
import net.minecraft.client.Minecraft;

import static cc.sighs.dndturn.platform.client.ui.TacticalBindings.attribute;

final class TacticalLayout {
    private TacticalLayout() {}

    static final int DOCK_WIDTH = 224, DOCK_HEIGHT = 72;
    static LayoutKey layoutKey;

    static void anchorContextMenu() {
        if (!TacticalOverlay.isOpen()) return;
        TacticalOverlay.document.applyViewport(false);
        var point = TacticalOverlay.document.getMouseDocumentPosition();
        var size = TacticalOverlay.document.getViewportSize();
        TacticalOverlay.contextX = Math.clamp(point.x / Math.max(1, size.width()), 0, 1);
        TacticalOverlay.contextY = Math.clamp(point.y / Math.max(1, size.height()), 0, 1);
    }

    static void updateLayout() {
        TacticalOverlay.document.applyViewport(false);
        var size = TacticalOverlay.document.getViewportSize();
        int width = Math.max(1, (int) size.width()), height = Math.max(1, (int) size.height());
        LayoutKey next = new LayoutKey(width, height, TacticalInventory.inventoryOpen, TacticalOverlay.abilitiesTab, ClientInspection.open(),
            ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.CONTEXT_MENU, TacticalMembers.members.size(), TacticalOverlay.contextX, TacticalOverlay.contextY);
        if (next.equals(layoutKey)) return;
        layoutKey = next;
        int top = (int) Math.round(dockTop(width, height));
        double scale = dockScale(width, height);
        int left = (int) Math.round((width - DOCK_WIDTH * scale) / 2);
        layoutDock(left, top, scale);
        double headerBottom = layoutInitiative(width, height);
        TacticalOverlay.journal.layout(width, top, headerBottom);
        layoutPanels(width, height, top);
    }

    // Scale actual rectangles so AUI input, item sprites, labels and the frame share coordinates.
    private static void layoutDock(int left, int top, double s) {
        var doc = TacticalOverlay.document;
        attribute("actions", "style", box(left, top, DOCK_WIDTH * s, DOCK_HEIGHT * s));
        attribute("dock-frame", "style", scaledBox(0, 0, DOCK_WIDTH, DOCK_HEIGHT, s));
        attribute("resources", "style", scaledBox(7, 2, 149, 9, s) + "; " + textSize(6, 9, s));
        attribute("dock-tabs", "style", scaledBox(6, 12, 56, 10, s) + "; gap: " + s + "px");
        boolean abilities = TacticalOverlay.abilitiesTab;
        for (String id : List.of("items-tab", "abilities-tab")) {
            boolean selected = abilities == id.equals("abilities-tab");
            attribute(id, "style", "width: " + 26 * s + "px; height: " + 10 * s + "px; border-width: " + .5 * s + "px; " + textSize(6, 8, s));
            attribute(id, "class", selected ? "active-tab" : "");
            attribute(id, "aria-selected", Boolean.toString(selected));
        }
        attribute("target", "style", scaledBox(62, 12, 57, 10, s) + "; " + textSize(5.5, 10, s));
        attribute("investigate", "style", scaledBox(122, 12, 36, 10, s)
            + "; padding: 0; border-width: " + .5 * s + "px; " + textSize(5.5, 8, s));
        String page = "; " + scaledBox(6, 23, 152, 31, s);
        attribute("items-page", "style", display(!abilities) + page);
        attribute("abilities-page", "style", display(abilities) + page);
        attribute("hotbar", "style", grid(9, 16, 1, s));
        attribute("action-grid", "style", grid(7, 20, 2, s));
        for (String id : TacticalOverlay.ACTION_SLOTS)
            TacticalButton.layout(doc.getElementById(id), 20 * s, 2 * s, s, "position: relative");
        for (int i = 0; i < 9; i++)
            TacticalButton.layout(doc.getElementById("hotbar-slot-" + i), 16 * s, 1.5 * s, s, "position: relative");
        attribute("behavior-options", "style", scaledBox(0, 17, 152, 14, s) + "; gap: " + s + "px");
        for (var button : TacticalAbilities.behaviorButtons)
            TacticalButton.layout(button, 14 * s, 1.5 * s, s, "position: relative");
        attribute("behavior-empty", "style", display(TacticalAbilities.behaviorButtons.isEmpty()) + "; " + textSize(5.5, 13, s));
        TacticalButton.layout(doc.getElementById("end"), 23 * s, 3.5 * s, s,
            "position: absolute; left: " + 180 * s + "px; top: " + 10 * s + "px");
        TacticalOverlay.movementRing.layout(s);
        attribute("end-label", "style", scaledBox(165, 39, 53, 9, s) + "; " + textSize(6, 9, s));
        TacticalOverlay.playerEffects.layout(left, top, DOCK_HEIGHT * s, s);
        attribute("utilities", "style", scaledBox(165, 52, 54, 13, s) + "; gap: " + 1.5 * s + "px");
        for (String id : List.of("behavior-hand", "cancel-plan", "inventory-toggle", "exit"))
            TacticalButton.layout(doc.getElementById(id), 12 * s, 1.3 * s, s, "position: relative");
        attribute("description", "style", scaledBox(6, 55, 152, 7, s) + "; " + textSize(5.5, 7, s));
        attribute("status", "style", scaledBox(6, 62, 152, 7, s) + "; " + textSize(5.5, 7, s));
    }

    private static String grid(int count, int slot, int gap, double scale) {
        return "grid-template-columns: repeat(" + count + ", " + slot * scale + "px); grid-template-rows: "
            + slot * scale + "px; gap: " + gap * scale + "px; width: " + 152 * scale + "px; height: " + slot * scale + "px";
    }

    private static double layoutInitiative(int width, int height) {
        double s = Math.min(height * .17 / 54, width / 305.0);
        double banner = 79 * s;
        attribute("turn-banner", "style", box(6, 5, banner, 76 * s) + "; padding-top: " + 2 * s + "px");
        attribute("vitals", "style", "margin: " + 4 * s + "px; " + textSize(6, 11, s));
        attribute("life-track", "style", "height: " + 3 * s + "px; margin: " + s + "px 0");
        attribute("round", "style", textSize(8, 14, s));
        attribute("turn-owner", "style", textSize(7, 13, s));
        attribute("environment", "style", textSize(5.5, 11, s));
        double w = Math.min(TacticalMembers.members.size() * 30 * s, width - banner - 18);
        attribute("initiative", "style", box(Math.max(banner + 12, (width - w) / 2), 4, w, 54 * s));
        for (var entry : TacticalMembers.members.entrySet()) {
            ParticipantPortraits.layout(TacticalMembers.memberPortraits.get(entry.getKey()), s);
            TacticalButton.style(entry.getValue(), "width: " + 30 * s + "px; min-width: " + 30 * s
                + "px; height: " + 48 * s + "px; padding: " + 2 * s + "px; border-width: " + .5 * s + "px");
            TacticalButton.style(TacticalMembers.memberLabels.get(entry.getKey()), "left: " + 2 * s
                + "px; right: " + 2 * s + "px; bottom: " + 2 * s + "px; height: " + 8 * s + "px; " + textSize(5, 8, s));
        }
        return 4 + 54 * s;
    }

    private static void layoutPanels(int width, int height, int top) {
        int inspectWidth = Math.min(365, width - 12), inspectHeight = Math.min(345, height - 16);
        attribute("inspection-panel", "style", display(ClientInspection.open()) + "; "
            + box((width - inspectWidth) / 2, (height - inspectHeight) / 2, inspectWidth, inspectHeight));
        attribute("inspection-content", "style", "height: " + Math.max(20, inspectHeight - 90) + "px");
        boolean interactive = Minecraft.getInstance().screen == null;
        attribute("inventory-panel", "style", display(TacticalInventory.inventoryOpen && interactive) + "; "
            + box((width - 278) / 2, Math.max(4, top - 204), 278, 196));
        boolean contextVisible = interactive && ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.CONTEXT_MENU;
        int menuWidth = Math.min(175, width - 8), menuHeight = Math.min(148, height - 8);
        int x = (int) Math.clamp(TacticalOverlay.contextX * width + 6, 4, Math.max(4, width - menuWidth - 4));
        int y = (int) Math.clamp(TacticalOverlay.contextY * height + 6, 4, Math.max(4, height - menuHeight - 4));
        attribute("context-menu", "style", display(contextVisible) + "; " + box(x, y, menuWidth, menuHeight));
        attribute("context-options", "style", "height: " + Math.max(18, menuHeight - 35) + "px");
    }

    private static String display(boolean visible) { return visible ? "display: block" : "display: none"; }

    private static String scaledBox(double x, double y, double width, double height, double scale) {
        return box(x * scale, y * scale, width * scale, height * scale);
    }

    private static String textSize(double font, double line, double scale) {
        return "font-size: " + font * scale + "px; line-height: " + line * scale + "px";
    }

    private static double dockScale(int width, int height) {
        return Math.min(height * .276 / DOCK_HEIGHT, width / 305.0);
    }

    static double dockTop(int width, int height) {
        return height - DOCK_HEIGHT * dockScale(width, height) - 3;
    }

    static String box(double x, double y, double width, double height) {
        return "left: " + x + "px; top: " + y + "px; width: " + width + "px; height: " + height + "px";
    }
}

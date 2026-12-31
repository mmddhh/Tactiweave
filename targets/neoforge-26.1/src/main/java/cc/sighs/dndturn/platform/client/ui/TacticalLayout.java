package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.state.ClientInspection;
import com.sighs.apricityui.init.Element;
import java.util.List;
import net.minecraft.client.Minecraft;
import cc.sighs.dndturn.platform.client.ui.TacticalOverlay.*;

final class TacticalLayout {
    private TacticalLayout() {}

    private static final double PANEL_HEIGHT_FRACTION = 0.20;

    private static final double DOCK_HEIGHT_FRACTION = 0.25;

    private static final int SLOT_SIZE = 13;

    private static final int DOCK_DESIGN_HEIGHT = SLOT_SIZE * 2 + 35;

    private static final int DOCK_SLOTS_TOP = 19;

    private static final int INITIATIVE_DESIGN_HEIGHT = 54;

    static void anchorContextMenu() {
        if (!TacticalOverlay.isOpen()) return;
        TacticalOverlay.document.applyViewport(false);
        var point = TacticalOverlay.document.getMouseDocumentPosition();
        var size = TacticalOverlay.document.getViewportSize();
        TacticalOverlay.contextX = Math.clamp(point.x / Math.max(1, size.width()), 0, 1);
        TacticalOverlay.contextY = Math.clamp(point.y / Math.max(1, size.height()), 0, 1);
    }

    static LayoutKey layoutKey;

    static void updateLayout() {
        TacticalOverlay.document.applyViewport(false);
        var size = TacticalOverlay.document.getViewportSize();
        int width = Math.max(1, (int) size.width()), height = Math.max(1, (int) size.height());
        LayoutKey next = new LayoutKey(width, height, TacticalInventory.inventoryOpen, TacticalOverlay.abilitiesTab, ClientInspection.open(),
            ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.CONTEXT_MENU, TacticalMembers.members.size(), TacticalOverlay.contextX, TacticalOverlay.contextY);
        if (next.equals(layoutKey)) return;
        layoutKey = next;
        boolean chatting = false;
        TacticalBindings.attribute("initiative", "class", chatting ? "chat-hidden" : "");
        TacticalBindings.attribute("journal", "class", "combat-panel journal" + (chatting ? " chat-hidden" : ""));
        double panelHeight = height * PANEL_HEIGHT_FRACTION;
        double dockScale = height * DOCK_HEIGHT_FRACTION / DOCK_DESIGN_HEIGHT;
        double slot = SLOT_SIZE * dockScale;
        double grid = slot * 9, dockWidth = (SLOT_SIZE * 9 + 60) * dockScale;
        int left = (int) Math.round((width - dockWidth) / 2);
        int top = (int) Math.round(dockTop(height));
        // AUI 1.2.5 hit testing reads layout Rects, not the drawing transform matrix.
        // Scale actual layout lengths so rendering and input share document coordinates.
        TacticalBindings.attribute("actions", "style", box((width - dockWidth) / 2,
            dockTop(height), dockWidth, DOCK_DESIGN_HEIGHT * dockScale)
            + "; border-width: " + .5 * dockScale + "px; " + textSize(6.5, 9, dockScale));
        TacticalBindings.attribute("resources", "style", scaledBox(3, 2, 117, 7, dockScale)
            + "; gap: " + 3 * dockScale + "px; " + textSize(5, 7, dockScale));
        TacticalBindings.attribute("environment", "style", textSize(5.5, 7, dockScale));
        TacticalBindings.attribute("dock-tabs", "style", scaledBox(3, 9, 117, 10, dockScale));
        TacticalBindings.attribute("investigate", "style", scaledBox(94, 9, 26, 10, dockScale)
            + "; padding: 0; " + textSize(5.5, 8, dockScale));
        int inspectWidth = Math.min(260, Math.max(1, width - 8));
        int inspectHeight = Math.min(220, Math.max(1, height - 8));
        TacticalBindings.attribute("inspection-panel", "style", (ClientInspection.open() && !chatting ? "display: block; " : "display: none; ")
            + box((width - inspectWidth) / 2, Math.max(4, (height - inspectHeight) / 2), inspectWidth, inspectHeight));
        TacticalBindings.attribute("inspection-content", "style", "height: " + Math.max(20, inspectHeight - 122) + "px");
        for (String id : List.of("items-tab", "abilities-tab"))
            TacticalBindings.attribute(id, "style", "height: " + 10 * dockScale + "px; padding: 0 "
                + 5 * dockScale + "px; border-width: " + .5 * dockScale + "px; " + textSize(5.5, 8, dockScale));
        String gridStyle = "grid-template-columns: repeat(9, " + slot + "px); grid-template-rows: " + slot + "px; width: " + grid + "px; height: " + slot + "px";
        TacticalBindings.attribute("action-grid", "style", gridStyle);
        TacticalBindings.attribute("hotbar", "style", gridStyle + "; position: absolute; left: 0; top: 0");
        TacticalBindings.attribute("spell-slots", "style", gridStyle + "; position: absolute; left: 0; top: " + slot + "px");
        // Canvas bitmap resolution must not determine the grid item's minimum size.
        for (String id : TacticalOverlay.ACTION_SLOTS) TacticalButton.layout(TacticalOverlay.document.getElementById(id), slot, 1.5 * dockScale, dockScale, "position: relative");
        for (int i = 0; i < 9; i++) TacticalButton.layout(TacticalOverlay.document.getElementById("hotbar-slot-" + i), slot, 1.5 * dockScale, dockScale, "position: relative");
        for (Element empty : TacticalOverlay.document.getElementById("spell-slots").getChildren())
            TacticalButton.style(empty, "border-width: " + .5 * dockScale + "px");
        TacticalBindings.attribute("behavior-options", "style", "position: absolute; left: 0; top: " + slot
            + "px; width: " + grid + "px; height: " + slot + "px");
        for (var button : TacticalAbilities.behaviorButtons)
            TacticalButton.layout(button, slot, 1.5 * dockScale, dockScale, "position: relative");
        TacticalBindings.attribute("behavior-empty", "style", (TacticalAbilities.behaviorButtons.isEmpty() ? "display: block; " : "display: none; ")
            + textSize(5, 11, dockScale));
        String pageBox = "; " + scaledBox(3, DOCK_SLOTS_TOP, SLOT_SIZE * 9, SLOT_SIZE * 2, dockScale);
        TacticalBindings.attribute("items-page", "style", (TacticalOverlay.abilitiesTab ? "display: none" : "display: block") + pageBox);
        TacticalBindings.attribute("abilities-page", "style", (TacticalOverlay.abilitiesTab ? "display: block" : "display: none") + pageBox);
        TacticalBindings.attribute("items-tab", "class", TacticalOverlay.abilitiesTab ? "" : "active-tab");
        TacticalBindings.attribute("abilities-tab", "class", TacticalOverlay.abilitiesTab ? "active-tab" : "");
        TacticalBindings.attribute("items-tab", "aria-selected", Boolean.toString(!TacticalOverlay.abilitiesTab));
        TacticalBindings.attribute("abilities-tab", "aria-selected", Boolean.toString(TacticalOverlay.abilitiesTab));
        TacticalButton.layout(TacticalOverlay.document.getElementById("end"), 23 * dockScale, 4.5 * dockScale, dockScale,
            "position: absolute; left: " + (grid + 20 * dockScale) + "px; top: " + (DOCK_SLOTS_TOP + SLOT_SIZE - 11.5) * dockScale + "px");
        TacticalOverlay.movementRing.layout(dockScale);
        TacticalOverlay.playerEffects.layout(left, top, DOCK_DESIGN_HEIGHT * dockScale, dockScale);
        TacticalBindings.attribute("utilities", "style", scaledBox(SLOT_SIZE * 9 + 7, DOCK_DESIGN_HEIGHT - 14, 50.5, 11.5, dockScale)
            + "; gap: " + 1.5 * dockScale + "px");
        for (String id : List.of("behavior-hand", "cancel-plan", "inventory-toggle", "exit"))
            TacticalButton.layout(TacticalOverlay.document.getElementById(id), 11.5 * dockScale, 1.5 * dockScale, dockScale, "position: relative");
        TacticalBindings.attribute("description", "style", scaledBox(3, DOCK_SLOTS_TOP + SLOT_SIZE * 2, SLOT_SIZE * 9, 7, dockScale)
            + "; " + textSize(5.5, 7, dockScale));
        TacticalBindings.attribute("status", "style", scaledBox(3, DOCK_SLOTS_TOP + SLOT_SIZE * 2 + 7, SLOT_SIZE * 9, 7, dockScale)
            + "; " + textSize(5.5, 7, dockScale));
        int journalWidth = Math.min(280, Math.max(170, width / 3));
        int journalHeight = Math.min(220, Math.max(116, top - 150));
        double initiativeScale = panelHeight / INITIATIVE_DESIGN_HEIGHT;
        double initiativeWidth = Math.min(TacticalMembers.members.size() * 30 * initiativeScale, width);
        TacticalBindings.attribute("initiative", "style", box((width - initiativeWidth) / 2,
            0, initiativeWidth, panelHeight) + "; justify-content: flex-start");
        for (var entry : TacticalMembers.members.entrySet()) {
            ParticipantPortraits.layout(TacticalMembers.memberPortraits.get(entry.getKey()), initiativeScale);
            TacticalButton.style(entry.getValue(), "width: " + 30 * initiativeScale + "px; min-width: "
                + 30 * initiativeScale + "px; height: " + 48 * initiativeScale + "px; padding: "
                + 2 * initiativeScale + "px; border-width: " + .5 * initiativeScale + "px");
            TacticalButton.style(TacticalMembers.memberLabels.get(entry.getKey()), "left: " + 2 * initiativeScale
                + "px; right: " + 2 * initiativeScale + "px; bottom: " + 2 * initiativeScale
                + "px; height: " + 8 * initiativeScale + "px; " + textSize(5, 8, initiativeScale));
        }
        TacticalBindings.attribute("journal", "style", box(width - journalWidth, Math.max(4, top - journalHeight - 10), journalWidth, journalHeight));
        TacticalBindings.attribute("log", "style", "height: " + Math.max(24, journalHeight - 102) + "px");
        boolean interactive = Minecraft.getInstance().screen == null;
        TacticalBindings.attribute("inventory-panel", "style", (TacticalInventory.inventoryOpen && interactive ? "display: block; " : "display: none; ")
            + box(left, Math.max(4, top - 190), Math.min(338, width - 8), 182));
        boolean contextVisible = interactive && ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.CONTEXT_MENU;
        int menuWidth = Math.min(150, width - 8);
        // Reserve the final panel while discovery is pending; response size must not resize it.
        int menuHeight = Math.min(144, height - 8);
        int x = (int) Math.clamp(TacticalOverlay.contextX * width + 6, 4, Math.max(4, width - menuWidth - 4));
        int y = (int) Math.clamp(TacticalOverlay.contextY * height + 6, 4, Math.max(4, height - menuHeight - 4));
        TacticalBindings.attribute("context-menu", "style", (contextVisible ? "display: block; " : "display: none; ") + box(x, y, menuWidth, menuHeight));
        TacticalBindings.attribute("context-options", "style", "height: " + Math.max(18, menuHeight - 8) + "px");
    }

    private static String scaledBox(double x, double y, double width, double height, double scale) {
        return box(x * scale, y * scale, width * scale, height * scale);
    }

    private static String textSize(double font, double line, double scale) {
        return "font-size: " + font * scale + "px; line-height: " + line * scale + "px";
    }

    static double dockTop(int height) {
        return height * (1 - DOCK_HEIGHT_FRACTION);
    }

    private static String box(double x, double y, double width, double height) {
        return "left: " + x + "px; top: " + y + "px; width: " + width + "px; height: " + height + "px";
    }
}

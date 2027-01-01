package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.input.ClientControl;
import cc.sighs.dndturn.platform.client.state.ClientCombatState;
import cc.sighs.dndturn.platform.client.state.ClientInspection;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;

/** Client-only projection. No DOM value is accepted as a cost, roll, or permission. */
public final class TacticalOverlay {
    static Document document;
    static MovementRing movementRing;
    static TacticalJournal journal;
    static PlayerEffects playerEffects;
    static long refreshGeneration = -1;
    private static UUID encounterId;
    private static int retryDelay;
    static boolean projectionPending = true;
    static boolean abilitiesTab;
    static double contextX = .5, contextY = .5;
    static final List<String> ACTION_SLOTS = List.of("move", "attack", "dash", "dodge", "disengage", "use-block", "break-block");

    private TacticalOverlay() {}

    public static boolean isOpen() { return encounterId != null && document != null && document.isActive(); }

    /** The shell survives encounters; no vanilla screen shares its input or visible HUD. */
    public static boolean hudVisible() {
        var game = Minecraft.getInstance();
        return ClientCombatState.encounter() != null && game.level != null && game.player != null
            && game.player.isAlive() && OverlayUi.unobstructed();
    }

    static void prepareFrame() {
        var state = ClientCombatState.encounter();
        var player = Minecraft.getInstance().player;
        if (state == null || player == null) return;
        if (document.getRefreshGeneration() != refreshGeneration || projectionPending) {
            if (document.getRefreshGeneration() != refreshGeneration) TacticalInput.bind();
            TacticalBindings.renderProjection(state, player.getUUID(), ClientCombatState.latestStatus());
            TacticalInventory.updateInventory();
        }
        TacticalLayout.updateLayout();
    }

    /** GUI pixels reserved below chat; recomputed from the same geometry as the action dock. */
    public static int chatBottomInset() {
        if (!isOpen() || !hudVisible()) return 0;
        document.applyViewport(false);
        var size = document.getViewportSize();
        int height = Math.max(1, (int) size.height());
        double top = TacticalLayout.dockTop((int) size.width(), height);
        double guiTop = document.documentToGuiPosition(new com.sighs.apricityui.layout.Position(0, top)).y;
        int guiHeight = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        return Math.clamp((int) Math.ceil(guiHeight - guiTop + 4), 0, Math.max(0, guiHeight - 60));
    }

    public static void hideVanillaHotbar(net.neoforged.neoforge.client.event.RenderGuiLayerEvent.Pre event) {
        if (!hudVisible()) return;
        if (event.getName().equals(net.neoforged.neoforge.client.gui.VanillaGuiLayers.OVERLAY_MESSAGE)) {
            // NeoForge positions action-bar notices above the taller HUD stack each frame.
            var gui = Minecraft.getInstance().gui;
            gui.leftHeight = Math.max(gui.leftHeight, chatBottomInset());
        }
        if (event.getName().equals(net.neoforged.neoforge.client.gui.VanillaGuiLayers.HOTBAR)
            || event.getName().equals(net.neoforged.neoforge.client.gui.VanillaGuiLayers.SELECTED_ITEM_NAME)
            || event.getName().equals(net.neoforged.neoforge.client.gui.VanillaGuiLayers.EFFECTS))
            event.setCanceled(true);
    }

    public static void extractEffects(net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
        if (playerEffects != null && hudVisible() && !ConsentOverlay.isOpen()
            && OverlayUi.prepareForDraw(document)) {
            try (var ignored = Document.withContext(document)) { playerEffects.extract(graphics); }
        }
    }

    public static UUID selectedTarget() { return ClientTacticalPlan.inspected(); }

    public static Document document() { return document; }

    static Map<UUID, Element> portraits() {
        return TacticalMembers.portraits();
    }

    static void select(UUID target) { ClientTacticalPlan.inspect(target); }

    public static void cancelGesture() {
        TacticalInput.cancelGesture();
    }

    public static boolean hit(com.sighs.apricityui.layout.Position position) {
        return TacticalInput.hit(position);
    }

    public static boolean closePanel() {
        if (ClientInspection.close()) return true;
        if (!TacticalInventory.inventoryOpen && journal != null && journal.closeDetail()) return true;
        if (!TacticalInventory.inventoryOpen) return false;
        TacticalInventory.inventoryOpen = false; TacticalBindings.attribute("inventory-panel", "style", "display: none"); return true;
    }

    public static void toggleInventory() {
        TacticalInventory.toggleInventory();
    }

    public static void close() {
        ClientInspection.close();
        if (encounterId == null) return;
        TacticalInput.cancelGesture(); ClientControl.documentClosed(document);
        encounterId = null;
        if (playerEffects != null) playerEffects.clear();
        if (journal != null) journal.clear();
        TacticalMembers.clearMembers();
        TacticalAbilities.clearBehaviors();
        if (document != null && document.isActive()) {
            for (int i = 0; i < TacticalInventory.inventory.length; i++) {
                if (document.getElementById("inventory-" + i) instanceof com.sighs.apricityui.element.AUIItem item)
                    item.setIngredientStack(net.minecraft.world.item.ItemStack.EMPTY);
                if (i < 9 && document.getElementById("hotbar-item-" + i) instanceof com.sighs.apricityui.element.AUIItem item)
                    item.setIngredientStack(net.minecraft.world.item.ItemStack.EMPTY);
            }
            for (String id : List.of("description", "status", "target", "inspection-content")) TacticalBindings.text(id, "");
        }
        java.util.Arrays.fill(TacticalInventory.inventory, null);
        TacticalInventory.inventoryOpen = false;
        abilitiesTab = false;
        contextX = contextY = .5;
        TacticalLayout.layoutKey = null;
        TacticalMembers.lastMembersState = null;
        projectionPending = true;
        TacticalBindings.values.clear();
        OverlayUi.resetSession(document);
    }

    public static void tick() {
        ClientInspection.tick();
        var state = ClientCombatState.encounter();
        Minecraft game = Minecraft.getInstance();
        if (state == null || game.player == null || !game.player.isAlive()) { close(); return; }
        if (!state.encounterId().equals(encounterId)) { close(); encounterId = state.encounterId(); }
        if (hudVisible()) {
            TacticalBindings.renderProjection(state, game.player.getUUID(), ClientCombatState.latestStatus());
            TacticalInventory.updateInventory();
        } else projectionPending = true;
    }

    static void ensureDocument() {
        if (document != null && document.isActive()) {
            if (document.getRefreshGeneration() != refreshGeneration) TacticalInput.bind();
            return;
        }
        if (retryDelay-- > 0 || com.sighs.apricityui.parser.HTML.getTemple("dndturn/tactical.html") == null) return;
        ClientControl.documentClosed(document);
        document = ApricityUI.createDocument("dndturn/tactical.html");
        if (document == null) { retryDelay = 100; return; }
        TacticalInput.bind();
    }

    static void renderProjection(EncounterProtocol.EncounterState state, UUID viewer,
                                 EncounterProtocol.IntentStatus status) {
        TacticalBindings.renderProjection(state, viewer, status);
    }
    static final class MemberNodes {
        final Element row, label, portrait, globe;
        UUID target;
        boolean entity;
        MemberNodes(Element row, Element label, Element portrait, Element globe) {
            this.row = row; this.label = label; this.portrait = portrait; this.globe = globe;
        }
        void clear() {
            target = null; entity = false;
            TacticalButton.style(row, "display: none");
            OverlayUi.text(label, "");
            row.setAttribute("class", "member");
        }
    }

    /** Capture the click in document space, keeping a relative anchor across resizes. */
    public static void anchorContextMenu() {
        TacticalLayout.anchorContextMenu();
    }
    record LayoutKey(int width, int height, boolean inventory, boolean abilities, boolean inspection,
                             boolean context, int members, double contextX, double contextY) {}
}

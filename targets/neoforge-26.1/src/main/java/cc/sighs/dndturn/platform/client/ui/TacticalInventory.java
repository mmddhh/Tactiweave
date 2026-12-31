package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;

final class TacticalInventory {
    private TacticalInventory() {}

    static final net.minecraft.world.item.ItemStack[] inventory = new net.minecraft.world.item.ItemStack[36];

    static boolean inventoryOpen;

    static void toggleInventory() {
        if (!TacticalOverlay.isOpen()) return;
        inventoryOpen = !inventoryOpen;
        TacticalBindings.attribute("inventory-panel", "style", inventoryOpen ? "display: block" : "display: none");
    }

    static void updateInventory() {
        var player = Minecraft.getInstance().player;
        if (player == null || !TacticalOverlay.isOpen()) return;
        for (int i = 0; i < inventory.length; i++) {
            var stack = player.getInventory().getItem(i);
            if (i < 9) {
                TacticalBindings.attribute("hotbar-slot-" + i, "class", "action-slot" + (ClientTacticalPlan.selectedSlot(i) ? " selected" : ""));
                TacticalBindings.attribute("hotbar-slot-" + i, "aria-label", "物品 " + (i + 1) + " · " + stack.getHoverName().getString());
            }
            if (inventory[i] != null && net.minecraft.world.item.ItemStack.matches(inventory[i], stack)) continue;
            inventory[i] = stack.copy();
            Element node = TacticalOverlay.document.getElementById("inventory-" + i);
            if (node instanceof com.sighs.apricityui.element.Item item) item.setIngredientStack(stack);
            if (i < 9 && TacticalOverlay.document.getElementById("hotbar-item-" + i) instanceof com.sighs.apricityui.element.Item item)
                item.setIngredientStack(stack);
        }
    }
}

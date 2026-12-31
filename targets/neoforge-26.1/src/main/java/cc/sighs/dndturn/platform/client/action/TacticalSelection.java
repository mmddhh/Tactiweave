package cc.sighs.dndturn.platform.client.action;

import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.platform.client.state.ClientCombatState;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import net.minecraft.client.Minecraft;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan.*;

final class TacticalSelection {
    private TacticalSelection() {}

    static int slot;

    static String itemName = "";

    static String behavior;

    static ActionIntent.Target selectedTarget;

    static ActionIntent.Capability preferredCost;

    static java.util.List<ActionProtocol.Ability> abilities = java.util.List.of();

    static ActionProtocol.SelectionProof proof;
    static ActionIntent.ItemReference confirmedItem;

    static boolean itemSelected;

    static boolean useItem;

    static String attackBehavior;

    static java.util.List<ActionProtocol.Ability> abilities() { return confirmedItem == null ? java.util.List.of() : abilities; }

    static void selectItemUse() {
        if (TacticalExecution.running() || abilities().stream().noneMatch(ItemUseSelection::includes)) return;
        TacticalExecution.terminalFailure = ""; ClientTacticalPlan.invalidate(); selectedTarget = null;
        itemSelected = true; useItem = true; ClientTacticalPlan.arming = false; behavior = null;
        preferredCost = ActionIntent.Capability.USE_ITEM; ClientTacticalPlan.phase = Phase.TARGETING;
        ClientTacticalPlan.reason = "使用物品 · 请选择光标目标";
        var self = ItemUseSelection.resolve(abilities(), ActionIntent.TargetKind.SELF);
        if (self != null && !self.id().equals("dndturn:native_use")) { behavior = self.id(); ClientTacticalPlan.target(null, null, true); }
    }

    static void selectBehavior(ActionProtocol.Ability value) {
        if (TacticalExecution.running() || !abilities().contains(value)) return;
        if (ItemUseSelection.includes(value)) { selectItemUse(); return; }
        useItem = false;
        TacticalExecution.terminalFailure = "";
        if (value.source().kind() == GrantEvidence.Kind.EQUIPMENT) itemSelected = true;
        ClientTacticalPlan.invalidate(); ClientTacticalPlan.arming = false; behavior = value.id(); preferredCost = value.kind(); ClientTacticalPlan.phase = Phase.TARGETING;
        ClientTacticalPlan.reason = (value.kind() == ActionIntent.Capability.ATTACK ? "攻击" : value.label()) + " · 请选择目标";
        if (value.targets().contains(ActionIntent.TargetKind.SELF)) ClientTacticalPlan.target(null, null, true);
    }

    static void selectSlot(int value) {
        DebugDiagnostics.log("GUI_SELECT_SLOT", () -> "wantedSlot=" + value + " " + ClientTacticalPlan.diagnosticState());
        if (TacticalExecution.running()) { ClientTacticalPlan.reason = "执行中不能换槽，请先取消计划"; return; }
        TacticalExecution.terminalFailure = "";
        useItem = false;
        itemSelected = true; preferredCost = null; confirmedItem = null; ClientTacticalPlan.invalidate(); slot = value; hand = ActionIntent.Hand.MAIN_HAND; behavior = null; ClientTacticalPlan.phase = Phase.TARGETING; ClientTacticalPlan.arming = true;
        ClientTacticalPlan.target(null, null);
    }

    static ActionIntent.Hand hand = ActionIntent.Hand.MAIN_HAND;

    static void toggleHand() { if (TacticalExecution.running()) return; useItem = false; itemSelected = true; preferredCost = null; confirmedItem = null; ClientTacticalPlan.invalidate(); hand = hand == ActionIntent.Hand.MAIN_HAND ? ActionIntent.Hand.OFF_HAND : ActionIntent.Hand.MAIN_HAND; ClientTacticalPlan.arming = true; ClientTacticalPlan.phase = Phase.TARGETING; behavior = null; ClientTacticalPlan.target(null, null); }

    static String attackForSelection(boolean selected, boolean empty, String preferred, java.util.List<ActionProtocol.Ability> candidates) {
        if (!selected || empty) return "dndturn:intrinsic_melee";
        return candidates.stream().filter(a -> a.kind() == ActionIntent.Capability.ATTACK && !a.id().equals("dndturn:intrinsic_melee"))
            .sorted(java.util.Comparator.comparing(a -> !a.id().equals(preferred)))
            .map(ActionProtocol.Ability::id).findFirst().orElse(null);
    }

    static boolean selectedSlot(int value) { return itemSelected && hand == ActionIntent.Hand.MAIN_HAND && slot == value; }

    static void select(ActionIntent.Capability value) {
        if (TacticalExecution.running()) return;
        if (value == ActionIntent.Capability.USE_ITEM && confirmedItem != null) { selectItemUse(); return; }
        useItem = value == ActionIntent.Capability.USE_ITEM;
        TacticalExecution.terminalFailure = "";
        preferredCost = value;
        behavior = switch (value) { case MOVE -> "dndturn:move"; case ATTACK -> null; case PLACE -> "dndturn:place"; case BREAK -> "dndturn:break"; case USE_BLOCK -> "dndturn:block"; case USE_ITEM -> null; case EQUIP -> "dndturn:equip"; };
        var p = Minecraft.getInstance().player; if (p == null) return;
        confirmedItem = null; if (!itemSelected) slot = p.getInventory().getSelectedSlot(); ClientTacticalPlan.phase = Phase.TARGETING; ClientTacticalPlan.arming = true; ClientTacticalPlan.target(null, null);
    }

    static void refreshSelection() {
        var state = ClientCombatState.encounter(); var player = Minecraft.getInstance().player;
        DebugDiagnostics.log("GUI_SELECTION_REFRESH", () -> "current=" + (state == null ? null : state.current())
            + " player=" + (player == null ? null : player.getUUID()) + " " + ClientTacticalPlan.diagnosticState());
        if (state == null || player == null || !player.getUUID().equals(state.current()) || TacticalExecution.running()
            || !hasSelection()) return;
        ClientTacticalPlan.arming = true; ClientTacticalPlan.phase = Phase.TARGETING; ClientTacticalPlan.target(null, null);
    }

    static boolean hasSelection() { return itemSelected || behavior != null || preferredCost != null; }

    static void reset() {
        slot = 0;
        hand = ActionIntent.Hand.MAIN_HAND;
        useItem = itemSelected = false;
        itemName = "";
        behavior = attackBehavior = null;
        preferredCost = null;
        selectedTarget = null;
        confirmedItem = null;
        proof = null;
        abilities = java.util.List.of();
    }
}

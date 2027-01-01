package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.input.ClientControl;
import cc.sighs.dndturn.platform.client.input.CombatControls;
import cc.sighs.dndturn.platform.client.state.ClientInspection;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import com.sighs.apricityui.init.Element;
import java.util.List;
import net.minecraft.client.Minecraft;

final class TacticalInput {
    private TacticalInput() {}

    static void cancelGesture() {
        if (TacticalOverlay.document == null) return;
        var pressed = TacticalOverlay.document.getPressedElement();
        if (pressed != null && pressed.isScrollbarInteractionActive()) pressed.handleScrollbarMouseUp(null);
        TacticalOverlay.document.setPressedElement(null); TacticalOverlay.document.clearFocus();
    }

    static boolean hit(com.sighs.apricityui.layout.Position position) {
        return TacticalOverlay.isOpen() && TacticalOverlay.hudVisible() && OverlayUi.stylesReady(TacticalOverlay.document) && Minecraft.getInstance().screen == null
            && TacticalOverlay.document.hitTest(TacticalOverlay.document.screenToDocumentPosition(position)) != null;
    }

    static void bind() {
        TacticalOverlay.refreshGeneration = TacticalOverlay.document.getRefreshGeneration();
        TacticalOverlay.journal = new TacticalJournal(TacticalOverlay.document);
        TacticalIcons.dock(TacticalOverlay.document);
        TacticalOverlay.document.getElementById("investigate").addEventListener("click", event -> {
            if ("true".equals(TacticalBindings.values.get("investigate:enabled"))) ClientInspection.request(TacticalOverlay.selectedTarget(), ClientControl.modal());
        });
        TacticalOverlay.document.getElementById("inspection-refresh").addEventListener("click", event -> ClientInspection.refresh(ClientControl.modal()));
        TacticalOverlay.document.getElementById("inspection-close").addEventListener("click", event -> ClientInspection.close());
        TacticalOverlay.document.getElementById("inspection-section").addEventListener("click", event -> ClientInspection.nextSection(ClientControl.modal()));
        TacticalOverlay.document.getElementById("inspection-prev").addEventListener("click", event -> ClientInspection.page(-1, ClientControl.modal()));
        TacticalOverlay.document.getElementById("inspection-next").addEventListener("click", event -> ClientInspection.page(1, ClientControl.modal()));
        TacticalAbilities.renderedOffers = List.of(); TacticalAbilities.renderedAbilities = List.of(); TacticalAbilities.renderedPhase = null;
        TacticalAbilities.behaviorButtons.clear(); TacticalAbilities.offerButtons.clear(); TacticalAbilities.behaviorPool.clear(); TacticalAbilities.offerPool.clear();
        TacticalAbilities.abilityBindings.clear(); TacticalAbilities.offerBindings.clear(); TacticalAbilities.abilityIcons.clear();
        TacticalMembers.memberPool.clear(); TacticalMembers.memberNodes.clear();
        TacticalMembers.lastMembersState = null; TacticalLayout.layoutKey = null; TacticalOverlay.projectionPending = true;
        TacticalBindings.values.clear(); TacticalMembers.members.clear(); TacticalMembers.memberLabels.clear(); TacticalMembers.memberPortraits.clear(); TacticalMembers.memberOrder = List.of();
        java.util.Arrays.fill(TacticalInventory.inventory, null);
        TacticalAbilities.ability("move", ActionIntent.Capability.MOVE, "移动按实际获准位移计费；再次点击停止。结束回合会先结算移动。");
        TacticalAbilities.ability("attack", ActionIntent.Capability.ATTACK, "消耗动作。d20＋5 对目标 AC；自然 1 未命中，自然 20 暴击。选择目标后自动接近并攻击。");
        action("dash", EncounterProtocol.IntentKind.DASH, "消耗动作，增加本会话捕获的一份基础移动预算。");
        action("dodge", EncounterProtocol.IntentKind.DODGE, "消耗动作，直到下次自身回合开始前，对你的命中检定有劣势。");
        action("disengage", EncounterProtocol.IntentKind.DISENGAGE, "消耗动作，设置本回合撤离状态。借机攻击流程尚未开放。");
        action("end", EncounterProtocol.IntentKind.END_TURN, "先结束并结算正在进行的移动，然后请求结束回合。");
        action("exit", EncounterProtocol.IntentKind.EXIT, "自己回合且无执行中行动或反应时可免费逃跑；距本场所有存活敌人的水平距离须达到建场配置（默认16格）。无敌人可直接退出，最后玩家退出后结束场次。");
        TacticalAbilities.ability("use-block", ActionIntent.Capability.USE_BLOCK, "使用方块自身，不消耗动作；接近仍消耗移动。");
        TacticalAbilities.ability("break-block", ActionIntent.Capability.BREAK, "选择要破坏的方块。");
        TacticalOverlay.document.getElementById("items-tab").addEventListener("click", event -> { TacticalOverlay.abilitiesTab = false; TacticalLayout.updateLayout(); });
        TacticalOverlay.document.getElementById("abilities-tab").addEventListener("click", event -> { TacticalOverlay.abilitiesTab = true; TacticalLayout.updateLayout(); });
        TacticalOverlay.document.getElementById("inventory-close").addEventListener("click", event -> {
            if (TacticalInventory.inventoryOpen) TacticalInventory.toggleInventory();
        });
        TacticalOverlay.document.getElementById("behavior-hand").addEventListener("click", event -> { ClientTacticalPlan.toggleHand(); });
        TacticalOverlay.document.getElementById("cancel-plan").addEventListener("click", event -> ClientTacticalPlan.cancel());
        TacticalOverlay.document.getElementById("inventory-toggle").addEventListener("click", event -> TacticalInventory.toggleInventory());
        TacticalBindings.attribute("inventory-panel", "style", TacticalInventory.inventoryOpen ? "display: block" : "display: none");
        Element slots = TacticalOverlay.document.getElementById("inventory");
        for (int i = 0; i < TacticalInventory.inventory.length; i++) {
            Element slot = TacticalOverlay.document.createElement("slot");
            slot.setAttribute("class", i < 9 ? "inventory-slot hotkey" : "inventory-slot");
            final int selectedSlot = i;
            slot.addEventListener("click", event -> {
                var player = Minecraft.getInstance().player;
                if (player == null) return;
                if (selectedSlot > 8) { Minecraft.getInstance().setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(player)); return; }
                ClientTacticalPlan.selectSlot(selectedSlot);
            });
            Element item = TacticalOverlay.document.createElement("item");
            item.setAttribute("id", "inventory-" + i);
            slot.appendChild(item);
            slots.appendChild(slot);
        }
        for (String id : TacticalOverlay.ACTION_SLOTS) {
            var button = TacticalOverlay.document.getElementById(id);
            TacticalIcons.append(TacticalOverlay.document, button, id);
            var label = TacticalButton.host(button).getLastElementChild().appendChild(TacticalOverlay.document.createElement("span"));
            label.setAttribute("class", "action-label");
            OverlayUi.text(label, button.getAttribute("aria-label"));
        }
        for (String id : List.of("end", "exit", "inventory-toggle", "behavior-hand", "cancel-plan")) {
            Element button = TacticalOverlay.document.getElementById(id);
            TacticalIcons.append(TacticalOverlay.document, button, id);
            if (id.equals("behavior-hand") || id.equals("cancel-plan") || id.equals("inventory-toggle"))
                button.addEventListener("mouseenter", event -> TacticalBindings.text("description", switch (id) {
                    case "behavior-hand" -> "切换主 / 副手 · 重新查询物品能力";
                    case "cancel-plan" -> "取消当前选择或请求停止行动";
                    default -> "随身物品 · 选择热栏物品准备行动";
                }));
        }
        Element hotbar = TacticalOverlay.document.getElementById("hotbar");
        TacticalOverlay.movementRing = new MovementRing(TacticalOverlay.document, TacticalOverlay.document.getElementById("end"));
        TacticalOverlay.playerEffects = new PlayerEffects(TacticalOverlay.document);
        for (int i = 0; i < 9; i++) {
            final int index = i;
            Element button = TacticalOverlay.document.createElement("button");
            button.setAttribute("id", "hotbar-slot-" + i);
            button.setAttribute("class", "action-slot");
            button = hotbar.appendChild(button);
            Element visual = TacticalButton.visual(TacticalOverlay.document, button);
            button.addEventListener("click", event -> {
                if ("true".equals(TacticalBindings.values.get("hotbar-slot-" + index + ":enabled"))) ClientTacticalPlan.selectSlot(index);
            });
            button.addEventListener("mouseenter", event -> {
                var player = Minecraft.getInstance().player;
                if (player != null) TacticalBindings.text("description", "物品 " + (index + 1) + " · " + player.getInventory().getItem(index).getHoverName().getString() + " · 点击准备能力");
            });
            Element item = TacticalOverlay.document.createElement("item");
            item.setAttribute("id", "hotbar-item-" + i);
            item.setAttribute("class", "hotbar-item");
            visual.appendChild(item);
            Element number = TacticalOverlay.document.createElement("span");
            number.setAttribute("class", "slot-number");
            OverlayUi.text(number, Integer.toString(i + 1));
            visual.appendChild(number);
        }
        for (int i = 0; i < 9; i++) { TacticalAbilities.behaviorSlot(i); TacticalAbilities.offerSlot(i); }
        for (int i = 0; i < 8; i++) TacticalMembers.memberPool.add(TacticalMembers.newMemberNodes());
    }

    private static void action(String id, EncounterProtocol.IntentKind kind, String description) {
        Element element = TacticalOverlay.document.getElementById(id);
        element.addEventListener("click", event -> {
            if (!"true".equals(TacticalBindings.values.get(id + ":enabled"))) return;
            CombatControls.requestFromUi(kind);
        });
        element.addEventListener("mouseenter", event -> TacticalBindings.text("description", element.getAttribute("aria-label") + " · " + CombatControls.keyLabel(id) + " · " + TacticalBindings.values.getOrDefault(id + ":description", description)));
    }
}

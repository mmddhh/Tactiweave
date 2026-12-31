package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.input.ClientControl;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import com.sighs.apricityui.init.Element;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class TacticalAbilities {
    private TacticalAbilities() {}

    static ClientTacticalPlan.Phase renderedPhase;

    static List<ActionProtocol.Ability> renderedAbilities = List.of();

    static List<ActionProtocol.Offer> renderedOffers = List.of();

    static final java.util.List<Element> behaviorButtons = new java.util.ArrayList<>();

    static final java.util.List<Element> offerButtons = new java.util.ArrayList<>();

    static final java.util.List<Element> behaviorPool = new java.util.ArrayList<>();

    static final java.util.List<Element> offerPool = new java.util.ArrayList<>();

    static final Map<Element, ActionProtocol.Ability> abilityBindings = new HashMap<>();

    static final Map<Element, ActionProtocol.Offer> offerBindings = new HashMap<>();

    static final Map<Element, String> abilityIcons = new HashMap<>();

    static Element behaviorSlot(int index) {
        while (behaviorPool.size() <= index) {
            Element button = TacticalOverlay.document.getElementById("behavior-options").appendChild(TacticalOverlay.document.createElement("button"));
            button.addEventListener("click", event -> {
                var ability = abilityBindings.get(button);
                if (ability != null && !button.hasAttribute("disabled") && ClientControl.allowDocument(TacticalOverlay.document))
                    ClientTacticalPlan.selectBehavior(ability);
            });
            button.addEventListener("mouseenter", event -> TacticalBindings.text("description", button.getAttribute("aria-label")));
            TacticalIcons.append(TacticalOverlay.document, button, "use-item");
            abilityIcons.put(button, "use-item");
            TacticalButton.style(TacticalButton.host(button), "display: none");
            behaviorPool.add(button);
        }
        return behaviorPool.get(index);
    }

    static Element offerSlot(int index) {
        while (offerPool.size() <= index) {
            Element button = TacticalOverlay.document.getElementById("context-options").appendChild(TacticalOverlay.document.createElement("button"));
            button.addEventListener("click", event -> {
                var offer = offerBindings.get(button);
                if (offer != null && offer.reason().isEmpty() && ClientControl.allowDocument(TacticalOverlay.document)) ClientTacticalPlan.choose(offer);
            });
            button.addEventListener("mouseenter", event -> {
                var offer = offerBindings.get(button);
                if (offer != null) TacticalBindings.text("description", offer.reason());
            });
            TacticalButton.style(button, "display: none");
            offerPool.add(button);
        }
        return offerPool.get(index);
    }

    static void clearBehaviors() {
        abilityBindings.clear(); offerBindings.clear();
        for (var button : behaviorPool) TacticalButton.style(TacticalButton.host(button), "display: none");
        for (var button : offerPool) { TacticalButton.style(button, "display: none"); OverlayUi.text(button, ""); }
        behaviorButtons.clear(); offerButtons.clear();
        renderedAbilities = List.of(); renderedOffers = List.of(); renderedPhase = null;
    }

    static void renderBehaviors() {
        var offers = ClientTacticalPlan.offers();
        var abilities = ClientTacticalPlan.abilities();
        if (!abilities.equals(renderedAbilities)) {
            OverlayUi.resetInteraction(TacticalOverlay.document);
            abilityBindings.clear(); behaviorButtons.clear();
            boolean itemUseAdded = false;
            for (var ability : abilities) {
                if (ability.kind() == ActionIntent.Capability.MOVE || ability.kind() == ActionIntent.Capability.USE_BLOCK) continue;
                boolean itemUse = cc.sighs.dndturn.platform.client.action.ItemUseSelection.includes(ability);
                if (itemUse && itemUseAdded) continue;
                itemUseAdded |= itemUse;
                Element button = behaviorSlot(behaviorButtons.size());
                String label = itemUse ? "使用物品" : ability.kind() == ActionIntent.Capability.ATTACK ? "攻击" : ability.label();
                button.setAttribute("aria-label", label);
                abilityBindings.put(button, ability); behaviorButtons.add(button);
                String icon = itemUse ? "use-item" : switch (ability.kind()) {
                    case MOVE -> "move"; case ATTACK -> "attack"; case PLACE -> "place";
                    case BREAK -> "break-block"; case USE_BLOCK -> "use-block"; case USE_ITEM, EQUIP -> "use-item";
                };
                if (!icon.equals(abilityIcons.put(button, icon))) TacticalIcons.update(button, icon);
            }
            for (int i = behaviorButtons.size(); i < behaviorPool.size(); i++)
                TacticalButton.style(TacticalButton.host(behaviorPool.get(i)), "display: none");
            renderedAbilities = abilities;
            TacticalLayout.layoutKey = null;
        }
        if (!offers.equals(renderedOffers) || renderedPhase != ClientTacticalPlan.phase()) {
            OverlayUi.resetInteraction(TacticalOverlay.document);
            offerBindings.clear(); offerButtons.clear();
            if (ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.CONTEXT_MENU) for (var offer : offers) {
                Element button = offerSlot(offerButtons.size());
                OverlayUi.text(button, cc.sighs.dndturn.platform.client.action.ItemUseSelection.includes(offer.intent())
                    ? "使用物品" : offer.intent().capability() == ActionIntent.Capability.ATTACK ? "攻击" : offer.label());
                if (offer.reason().isEmpty()) button.removeAttribute("disabled"); else button.setAttribute("disabled", "");
                TacticalButton.style(button, "display: block");
                offerBindings.put(button, offer); offerButtons.add(button);
            }
            for (int i = offerButtons.size(); i < offerPool.size(); i++) TacticalButton.style(offerPool.get(i), "display: none");
            renderedOffers = offers;
            renderedPhase = ClientTacticalPlan.phase();
        }
        TacticalBindings.text("behavior-empty", ClientTacticalPlan.abilityStatus());
        TacticalBindings.text("context-status", ClientTacticalPlan.contextStatus());
        TacticalBindings.attribute("context-status", "style", offerButtons.isEmpty() ? "display: block" : "display: none");
    }

    static void ability(String id, ActionIntent.Capability capability, String description) {
        var element = TacticalOverlay.document.getElementById(id);
        element.addEventListener("click", event -> { if (!"false".equals(TacticalBindings.values.get(id + ":enabled"))) ClientTacticalPlan.select(capability); });
        element.addEventListener("mouseenter", event -> TacticalBindings.text("description", element.getAttribute("aria-label") + " · " + TacticalBindings.values.getOrDefault(id + ":description", description)));
    }
}

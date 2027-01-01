package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.domain.encounter.TurnParticipant;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.input.ClientControl;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import com.sighs.apricityui.init.Element;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import cc.sighs.dndturn.platform.client.ui.TacticalOverlay.*;

final class TacticalMembers {
    private TacticalMembers() {}

    static final Map<UUID, Element> members = new LinkedHashMap<>();

    static final Map<UUID, Element> memberLabels = new HashMap<>();

    static final Map<UUID, Element> memberPortraits = new LinkedHashMap<>();

    static List<UUID> memberOrder = List.of();

    static Map<UUID, Element> portraits() { return java.util.Collections.unmodifiableMap(memberPortraits); }

    static final java.util.ArrayDeque<MemberNodes> memberPool = new java.util.ArrayDeque<>();

    static final Map<UUID, MemberNodes> memberNodes = new HashMap<>();

    static EncounterProtocol.EncounterState lastMembersState;

    private static UUID lastSelectedMember;
    private static UUID revealTurn;

    static MemberNodes newMemberNodes() {
        Element row = TacticalOverlay.document.getElementById("initiative").appendChild(TacticalOverlay.document.createElement("div"));
        Element rank = row.appendChild(TacticalOverlay.document.createElement("span"));
        rank.setAttribute("class", "member-rank");
        Element portrait = ParticipantPortraits.append(TacticalOverlay.document, row, false);
        Element globe = ParticipantPortraits.append(TacticalOverlay.document, row, true);
        Element label = row.appendChild(TacticalOverlay.document.createElement("span")); label.setAttribute("class", "member-name");
        MemberNodes nodes = new MemberNodes(row, label, portrait, globe);
        row.addEventListener("click", event -> {
            if (nodes.entity && nodes.target != null && ClientControl.allowDocument(TacticalOverlay.document)) ClientTacticalPlan.inspect(nodes.target);
        });
        row.addEventListener("mouseenter", event -> TacticalBindings.text("description", TacticalBindings.values.getOrDefault(nodes.target + ":detail", "")));
        nodes.clear();
        return nodes;
    }

    private static void releaseMember(UUID id) {
        MemberNodes nodes = memberNodes.remove(id);
        OverlayUi.text(nodes.row.getFirstElementChild(), "");
        nodes.row.removeAttribute("aria-label");
        nodes.clear(); memberPool.add(nodes);
        members.remove(id); memberLabels.remove(id); memberPortraits.remove(id);
        TacticalBindings.values.keySet().removeIf(key -> key.startsWith(id.toString()));
    }

    static void clearMembers() {
        for (UUID id : List.copyOf(memberNodes.keySet())) releaseMember(id);
        memberOrder = List.of(); lastSelectedMember = null; revealTurn = null;
    }

    /** Use committed bounds once per turn, leaving any subsequent manual scrolling alone. */
    static void revealCurrent(Element host) {
        if (revealTurn == null) return;
        Element row = members.get(revealTurn);
        revealTurn = null;
        if (row == null || host.isHover || host.isScrollbarInteractionActive() || !host.hasHorizontalScrollRange()) return;
        var view = host.getBoundingClientRect();
        var card = row.getBoundingClientRect();
        double shift = card.left < view.left ? card.left - view.left : Math.max(0, card.right - view.right);
        if (shift != 0) host.setScrollLeft(host.getScrollLeft() + shift);
    }

    static void updateMembers(EncounterProtocol.EncounterState state) {
        if (lastMembersState == state && java.util.Objects.equals(lastSelectedMember, TacticalOverlay.selectedTarget())) return;
        if (lastMembersState == null || !java.util.Objects.equals(lastMembersState.current(), state.current()))
            revealTurn = state.current();
        lastMembersState = state; lastSelectedMember = TacticalOverlay.selectedTarget();
        List<UUID> order = state.members().stream().map(EncounterProtocol.MemberNotice::id).toList();
        var ids = new java.util.HashSet<>(order);
        Element host = TacticalOverlay.document.getElementById("initiative");
        for (UUID id : List.copyOf(members.keySet())) if (!ids.contains(id)) releaseMember(id);
        for (var member : state.members()) {
            MemberNodes nodes = memberNodes.get(member.id());
            if (nodes == null) {
                nodes = memberPool.isEmpty() ? newMemberNodes() : memberPool.removeFirst();
                nodes.target = member.id(); nodes.entity = member.kind() == TurnParticipant.Kind.ENTITY;
                nodes.row.setAttribute("role", nodes.entity ? "button" : "img");
                nodes.row.setAttribute("tabindex", nodes.entity ? "0" : "-1");
                TacticalButton.style(nodes.entity ? nodes.globe : nodes.portrait, "display: none");
                memberNodes.put(member.id(), nodes); members.put(member.id(), nodes.row);
                memberLabels.put(member.id(), nodes.label);
                memberPortraits.put(member.id(), nodes.entity ? nodes.portrait : nodes.globe);
                TacticalLayout.layoutKey = null;
            }
            Element row = nodes.row;
            boolean selected = member.id().equals(lastSelectedMember), current = member.id().equals(state.current());
            boolean waiting = member.eligibleRound() > state.round();
            String flags = (member.dodging() ? " · 回避" : "") + (member.disengaged() ? " · 撤离" : "")
                + (waiting ? " · 第 " + member.eligibleRound() + " 轮起行动" : "");
            String detail = member.name() + (current ? " · 当前回合" : "") + (nodes.entity
                ? " · 先攻 " + member.initiative() + " · 动作 " + (member.action() ? 1 : 0)
                    + " · 附赠 " + (member.bonus() ? 1 : 0) + " · 反应 " + (member.reaction() ? 1 : 0)
                    + " · 移动 " + member.movementTicks() + flags
                : " · 剩余 " + state.environmentRemaining() + " 步");
            if (!detail.equals(TacticalBindings.values.put(member.id() + ":detail", detail))) {
                row.setAttribute("aria-label", detail);
                if (row.isHover) TacticalBindings.text("description", detail);
            }
            String rank = nodes.entity ? (current ? "行动 " : waiting ? "待命 " : "先攻 ") + member.initiative()
                : state.environmentRemaining() + " 步";
            if (!rank.equals(TacticalBindings.values.put(member.id() + ":rank", rank))) OverlayUi.text(row.getFirstElementChild(), rank);
            String label = member.name();
            if (!label.equals(TacticalBindings.values.put(member.id() + ":text", label))) OverlayUi.text(memberLabels.get(member.id()), label);
            String css = "member" + (nodes.entity ? "" : " environment") + (waiting ? " waiting" : "")
                + (selected ? " selected" : "") + (current ? " current" : "");
            if (!css.equals(TacticalBindings.values.put(member.id() + ":class", css))) row.setAttribute("class", css);
        }
        if (!memberOrder.equals(order)) {
            OverlayUi.resetInteraction(TacticalOverlay.document);
            for (UUID id : order) host.appendChild(members.get(id));
            memberOrder = order;
        }
        TacticalBindings.text("target", TacticalOverlay.selectedTarget() == null ? "未选择目标" : state.members().stream()
            .filter(member -> member.id().equals(TacticalOverlay.selectedTarget())).map(member -> "目标 · " + member.name())
            .findFirst().orElse("未选择目标"));
    }
}

package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.TurnParticipant;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.state.ClientInspection;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import com.sighs.apricityui.init.Element;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class TacticalBindings {
    private TacticalBindings() {}

    static final Map<String, String> values = new HashMap<>();

    static void renderProjection(EncounterProtocol.EncounterState state, UUID viewer,
                                 EncounterProtocol.IntentStatus status) {
        TacticalOverlay.ensureDocument();
        if (TacticalOverlay.document == null || !TacticalOverlay.document.isActive()) return;
        if (TacticalOverlay.document.getRefreshGeneration() != TacticalOverlay.refreshGeneration) TacticalInput.bind();
        TacticalOverlay.projectionPending = false;
        boolean myTurn = state.interactive() && viewer.equals(state.current()) && state.phase() != EncounterPhase.ENVIRONMENT;
        TacticalOverlay.movementRing.update(state.movementTicks(), state.movementTicksPerTurn());
        TacticalOverlay.playerEffects.update(state.effects());
        text("round", state.round() == 0 ? "准备阶段" : "第 " + state.round() + " 轮");
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player != null && player.getUUID().equals(viewer)) {
            float health = player.getHealth(), maximum = player.getMaxHealth();
            int extra = (int) Math.ceil(player.getAbsorptionAmount());
            text("life", "生命 " + (int) Math.ceil(health) + " / " + (int) Math.ceil(maximum) + (extra == 0 ? "" : " +" + extra));
            attribute("life-fill", "style", "width: " + Math.clamp(100 * health / Math.max(1, maximum), 0, 100) + "%");
            text("defence", "护甲 " + player.getArmorValue() + "   饱食 " + player.getFoodData().getFoodLevel());
        }
        String owner = state.members().stream().filter(member -> member.id().equals(state.current()))
            .map(EncounterProtocol.MemberNotice::name).findFirst().orElse("等待行动");
        text("turn-owner", myTurn ? "你的回合" : state.phase() == EncounterPhase.ENVIRONMENT ? "环境回合" : owner);
        attribute("turn-owner", "class", myTurn ? "own-turn" : "");
        text("environment", "环境余量 " + state.environmentRemaining());
        pip("action-pip", "动作", state.action());
        pip("bonus-pip", "附赠", state.bonus());
        pip("reaction-pip", "反应", state.reaction());
        text("movement", "移动 " + state.movementTicks() + " / " + state.movementTicksPerTurn());
        text("end-label", myTurn ? "结束回合" : "等待回合");
        TacticalOverlay.journal.render(viewer);
        TacticalMembers.updateMembers(state);
        text("investigate", ClientInspection.label("open"));
        text("inspection-title", ClientInspection.label("title"));
        text("inspection-refresh", ClientInspection.label("refresh"));
        text("inspection-close", ClientInspection.label("close"));
        text("inspection-content", ClientInspection.content());
        text("inspection-section", ClientInspection.sectionLabel());
        text("inspection-page", ClientInspection.pageLabel());
        enabled("inspection-section", ClientInspection.ownCharacter());
        enabled("inspection-prev", ClientInspection.hasPage(-1));
        enabled("inspection-next", ClientInspection.hasPage(1));
        enabled("investigate", TacticalOverlay.selectedTarget() != null && state.members().stream().anyMatch(m ->
            m.id().equals(TacticalOverlay.selectedTarget()) && m.kind() == TurnParticipant.Kind.ENTITY));
        enabled("move", myTurn && state.movementTicks() > 0);
        for (String id : List.of("attack", "dash", "dodge", "disengage"))
            enabled(id, myTurn && (id.equals("attack") || id.equals("dash") || state.phase() == EncounterPhase.ACTIVE)
                && state.action() && !state.moving()
                );
        TacticalAbilities.renderBehaviors();
        for (var entry : Map.of("break-block", ActionIntent.Capability.BREAK,
                "use-block", ActionIntent.Capability.USE_BLOCK).entrySet())
            enabled(entry.getKey(), myTurn && !ClientTacticalPlan.running());
        enabled("end", myTurn);
        enabled("exit", myTurn && !ClientTacticalPlan.running());
        var exit = state.exit();
        if (exit != null) values.put("exit:description", switch (exit.code()) {
            case EXIT_NOT_TURN -> "只能在自己的回合逃跑";
            case EXIT_BUSY -> "行动或反应执行中，结束后可重试";
            case EXIT_POSITION_UNKNOWN -> "敌人位置未知，可稍后重试";
            default -> exit.nearestDistance() < 0 ? "本场无存活敌人，可免费退出"
                : String.format(java.util.Locale.ROOT, "最近敌人 %.2f 格 / 逃跑所需 %.2f 格；提交时复验",
                    exit.nearestDistance(), exit.requiredDistance());
        });
        else values.remove("exit:description");
        for (var button : TacticalAbilities.behaviorButtons) {
            TacticalButton.enabled(button, myTurn && !ClientTacticalPlan.running());
        }
        for (int i = 0; i < 9; i++) enabled("hotbar-slot-" + i, myTurn && !ClientTacticalPlan.running());
        text("status", ClientTacticalPlan.description());
        attribute("status", "class", status != null && !status.accepted() ? "rejected" : "muted");
        TacticalLayout.updateLayout();
    }

    private static void pip(String id, String name, boolean available) {
        text(id, (available ? "◆ " : "◇ ") + name);
        attribute(id, "class", available ? "" : "spent");
    }

    private static void enabled(String id, boolean enabled) {
        String value = Boolean.toString(enabled);
        if (value.equals(values.put(id + ":enabled", value))) return;
        Element node = TacticalOverlay.document.getElementById(id);
        if (id.equals("investigate")) {
            if (enabled) node.removeAttribute("disabled"); else node.setAttribute("disabled", "");
            return;
        }
        TacticalButton.enabled(node, enabled);
    }

    static void text(String id, String value) {
        if (!value.equals(values.put(id + ":text", value))) OverlayUi.text(TacticalOverlay.document.getElementById(id), value);
    }

    static void attribute(String id, String key, String value) {
        if (!value.equals(values.put(id + ":" + key, value))) TacticalOverlay.document.getElementById(id).setAttribute(key, value);
    }
}

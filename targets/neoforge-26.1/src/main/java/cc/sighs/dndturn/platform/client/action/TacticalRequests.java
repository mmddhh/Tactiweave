package cc.sighs.dndturn.platform.client.action;

import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.platform.client.state.ClientCombatState;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan.*;

final class TacticalRequests {
    private TacticalRequests() {}

    static UUID queryId;
    static ActionProtocol.SelectSlot pending;
    private static int queryTargetId;

    static int targetId(ActionIntent.Target target) {
        if (target.entity() == null) return -1;
        var level = Minecraft.getInstance().level;
        var entity = level == null ? null : level.getEntity(target.entity());
        return entity == null ? -1 : entity.getId();
    }

    static void query(ActionIntent.Target target) {
        var state = ClientCombatState.encounter();
        var player = Minecraft.getInstance().player;
        queryTargetId = targetId(target);
        var hand = TacticalSelection.hand;
        int slot = hand == ActionIntent.Hand.MAIN_HAND ? TacticalSelection.slot : 40;
        if (TacticalSelection.confirmedItem == null || TacticalSelection.proof == null
                || slot != TacticalSelection.proof.item().slot() || hand != TacticalSelection.proof.hand()) {
            TacticalSelection.proof = null;
            TacticalSelection.confirmedItem = null;
            pending = new ActionProtocol.SelectSlot(state.generation(), state.encounterId(), UUID.randomUUID(),
                    state.version(), ClientTacticalPlan.revision, hand, slot, player.getId());
            ClientPacketDistributor.sendToServer(pending);
            ClientTacticalPlan.reason = "等待服务器确认物品";
        } else sendQuery(target);
    }

    static boolean matches(ActionProtocol.SelectSlot request) {
        return request.equals(pending) && queryId != null && request.revision() == ClientTacticalPlan.revision;
    }

    static void confirm(ActionProtocol.SelectionResult result) {
        var request = result.request();
        if (!matches(request)) return;
        var state = ClientCombatState.encounter();
        var player = Minecraft.getInstance().player;
        if (state == null || player == null || player.getId() != request.actorId()
                || !state.generation().equals(request.generation()) || !state.encounterId().equals(request.encounter())
                || !player.getUUID().equals(state.current()) || state.round() != queryRound) return;
        pending = null;
        if (result.proof() == null || state.version() != request.version()) {
            ClientTacticalPlan.suspendSelection();
            ClientTacticalPlan.reason = result.proof() == null ? result.reason() : "回合状态已变化，请重新选择";
            return;
        }
        TacticalSelection.proof = result.proof();
        TacticalSelection.confirmedItem = result.proof().item();
        sendQuery(TacticalSelection.selectedTarget);
    }

    private static void sendQuery(ActionIntent.Target target) {
        var state = ClientCombatState.encounter();
        ClientPacketDistributor.sendToServer(new ActionProtocol.Query(state.generation(), state.encounterId(),
                queryId, target, state.version(), ClientTacticalPlan.revision, TacticalSelection.proof, queryTargetId));
        ClientTacticalPlan.reason = "查询可用行为";
    }

    private static long queryRound;

    static ActionProtocol.Options options;

    static java.util.List<ActionProtocol.Offer> offers() {
        if (options == null) return java.util.List.of();
        var use = TacticalSelection.selectedTarget == null ? null : ItemUseSelection.resolve(TacticalSelection.abilities, TacticalSelection.selectedTarget.kind());
        return options.offers().stream().filter(o -> ItemUseSelection.includes(o.intent())
            ? use != null && o.intent().behaviorId().equals(use.id())
            : o.intent().capability() != ActionIntent.Capability.ATTACK || o.intent().behaviorId().equals(TacticalSelection.attackBehavior)).toList();
    }

    static void receiveOptions(ActionProtocol.Options value, IPayloadContext context) {
        DebugDiagnostics.log("GUI_OPTIONS_RECEIVE", () -> "query=" + value.query() + " selection=" + value.revision()
            + " generation=" + value.generation() + " encounter=" + value.encounter() + " version=" + value.version()
            + " item=" + value.item() + " abilities=" + value.abilities().size() + " offers=" + value.offers().size()
            + " failure=" + value.failure() + " reason=" + value.reason());
        var connection = context.connection(); var level = Minecraft.getInstance().level; var player = Minecraft.getInstance().player;
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            var mc = Minecraft.getInstance(); var state = ClientCombatState.encounter();
            if (state == null || mc.level != level || mc.player != player || mc.getConnection() == null || mc.getConnection().getConnection() != connection
                || !state.generation().equals(value.generation()) || !state.encounterId().equals(value.encounter()) || !value.query().equals(queryId) || value.revision() != ClientTacticalPlan.revision
                || player == null || !player.getUUID().equals(state.current()) || state.round() != queryRound) {
                DebugDiagnostics.log("GUI_OPTIONS_DROP", () -> "reply=" + value.query() + " replySelection=" + value.revision()
                    + " sameLevel=" + (mc.level == level) + " samePlayer=" + (mc.player == player)
                    + " sameConnection=" + (mc.getConnection() != null && mc.getConnection().getConnection() == connection)
                    + " currentEncounter=" + (state == null ? null : state.encounterId())
                    + " currentGeneration=" + (state == null ? null : state.generation())
                    + " currentOwner=" + (state == null ? null : state.current())
                    + " currentRound=" + (state == null ? -1 : state.round()) + " queryRound=" + queryRound + " " + ClientTacticalPlan.diagnosticState());
                return;
            }
            var stack = TacticalSelection.hand == ActionIntent.Hand.MAIN_HAND ? mc.player.getInventory().getItem(TacticalSelection.slot) : mc.player.getOffhandItem();
            if (pending != null || TacticalSelection.proof == null || !value.selection().equals(TacticalSelection.proof.selection())) return;
            if (value.item() != null && (state.version() != value.version() || !value.item().equals(TacticalSelection.proof.item()))) {
                ClientTacticalPlan.suspendSelection();
                ClientTacticalPlan.reason = "选择已过期，请重新选择";
                return;
            }
            applyOptions(value, stack.isEmpty());
        });
    }

    static void applyOptions(ActionProtocol.Options value, boolean emptyStack) {
        if (!value.query().equals(queryId) || value.revision() != ClientTacticalPlan.revision) return;
        queryId = null;
        options = value;
        if (value.item() == null || value.failure().code() != ActionFailure.Code.NONE) {
            TacticalSelection.confirmedItem = null; TacticalSelection.abilities = java.util.List.of(); TacticalSelection.attackBehavior = null;
            ClientTacticalPlan.arming = false; ClientTacticalPlan.submitAfterQuery = false;
            // A rejected discovery is feedback, not a user gesture closing the menu.
            if (ClientTacticalPlan.phase != Phase.CONTEXT_MENU) ClientTacticalPlan.phase = Phase.IDLE;
            ClientTacticalPlan.reason = value.reason().isEmpty() ? "查询不可用，请重新选择" : value.reason();
            DebugDiagnostics.log("GUI_OPTIONS_REJECTED", () -> "reply=" + value.query() + " failure=" + value.failure()
                + " reason=" + ClientTacticalPlan.reason + " " + ClientTacticalPlan.diagnosticState());
            return;
        }
        TacticalSelection.itemName = TacticalSelection.itemSelected ? value.itemName() : "空手";
        TacticalSelection.attackBehavior = TacticalSelection.attackForSelection(TacticalSelection.itemSelected, emptyStack, value.defaultBehavior(), value.abilities());
        TacticalSelection.abilities = value.abilities().stream().filter(a -> a.kind() != ActionIntent.Capability.ATTACK
            || a.id().equals(TacticalSelection.attackBehavior) || ItemUseSelection.includes(a)).toList();
        ClientTacticalPlan.reason = value.reason().isEmpty() ? "选择目标或服务器提供的行为" : value.reason();
        TacticalSelection.confirmedItem = value.item();
        if (ClientTacticalPlan.arming) {
            if (TacticalSelection.preferredCost == ActionIntent.Capability.ATTACK) TacticalSelection.behavior = TacticalSelection.attackBehavior;
            else if (TacticalSelection.behavior == null) TacticalSelection.behavior = TacticalSelection.preferredCost == null ? value.defaultBehavior()
                : TacticalSelection.abilities.stream().filter(a -> a.kind() == TacticalSelection.preferredCost).map(ActionProtocol.Ability::id).findFirst().orElse(null);
            var selectedAbility = TacticalSelection.abilities.stream().filter(a -> a.id().equals(TacticalSelection.behavior)).findFirst();
            if (selectedAbility.filter(ItemUseSelection::includes).isPresent()) TacticalSelection.useItem = true;
            selectedAbility.ifPresent(a -> TacticalSelection.preferredCost = a.kind());
            ClientTacticalPlan.phase = selectedAbility.isEmpty() ? Phase.IDLE : Phase.TARGETING; ClientTacticalPlan.arming = false;
            ClientTacticalPlan.reason = selectedAbility.isEmpty() ? "能力不可用" : "请选择目标";
        }
        else if (ClientTacticalPlan.submitAfterQuery) {
            ClientTacticalPlan.submitAfterQuery = false;
            var selected = value.offers().stream().filter(o -> o.intent().behaviorId().equals(TacticalSelection.behavior)).findFirst();
            if (selected.isPresent() && selected.get().failure().code() == ActionFailure.Code.NONE) choose(selected.get());
            else { ClientTacticalPlan.phase = Phase.TARGETING; ClientTacticalPlan.reason = selected.map(ActionProtocol.Offer::reason).orElse("目标不支持所选行为"); }
        }
        DebugDiagnostics.log("GUI_OPTIONS_APPLIED", () -> "reply=" + value.query() + " default=" + value.defaultBehavior()
            + " emptyStack=" + emptyStack + " attack=" + TacticalSelection.attackBehavior + " abilities="
            + TacticalSelection.abilities.stream().limit(32).map(ActionProtocol.Ability::id).toList()
            + " offers=" + offers().size() + " reason=" + ClientTacticalPlan.reason + " " + ClientTacticalPlan.diagnosticState());
    }

    static void choose(ActionProtocol.Offer offer) {
        var state = ClientCombatState.encounter();
        if (state == null || options == null || TacticalExecution.running() || offer.failure().code() != ActionFailure.Code.NONE || !offers().contains(offer)) return;
        TacticalExecution.terminalFailure = "";
        TacticalSelection.useItem = ItemUseSelection.includes(offer.intent());
        TacticalSelection.behavior = offer.intent().behaviorId(); TacticalSelection.preferredCost = offer.intent().capability();
        if (offer.intent().source().kind() == GrantEvidence.Kind.EQUIPMENT) TacticalSelection.itemSelected = true;
        queryId = null; TacticalExecution.requested = UUID.randomUUID(); ClientTacticalPlan.phase = Phase.AWAITING_SERVER;
        DebugDiagnostics.log("PLAYER_SEND", () -> "op=" + TacticalExecution.requested + " encounter=" + state.encounterId()
            + " version=" + options.version() + " " + DebugDiagnostics.intent(offer.intent()));
        ClientPacketDistributor.sendToServer(new ActionProtocol.Request(state.generation(), state.encounterId(), TacticalExecution.requested, options.version(), offer.intent(), TacticalSelection.proof, Minecraft.getInstance().player.getId(), queryTargetId));
        options = null; ClientTacticalPlan.reason = "等待服务器验证";
    }

    static void beginQuery(UUID current, long round, boolean autoSubmit) {
        ClientTacticalPlan.invalidate(); queryId = UUID.randomUUID(); queryRound = round; ClientTacticalPlan.submitAfterQuery = autoSubmit;
        // This query already belongs to the observed turn. The next tick must not suspend it
        // merely because input/packet handling ran before that tick's turn reconciliation.
        TacticalTurn.observeTurn(current, round);
    }

    static void reset() {
        pending = null;
        queryId = null;
        options = null;
        queryTargetId = -1;
        queryRound = -1;
    }
}

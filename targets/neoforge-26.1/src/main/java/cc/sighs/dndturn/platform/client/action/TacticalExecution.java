package cc.sighs.dndturn.platform.client.action;

import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.ExecutionConclusion;
import cc.sighs.dndturn.platform.client.input.CombatControls;
import cc.sighs.dndturn.platform.client.state.ClientCombatState;
import cc.sighs.dndturn.platform.client.state.ClientJournal;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan.*;

final class TacticalExecution {
    private TacticalExecution() {}

    static ActionProtocol.Projection projection;

    static long sequence = -1;

    static UUID requested;

    // Terminal authority feedback survives background selection refresh and local path recomputation.
    static String terminalFailure = "";

    static long terminalVersion;

    static boolean endAfterCancel;

    static void receive(ActionProtocol.Projection state, IPayloadContext context) {
        var connection = context.connection();
        var level = Minecraft.getInstance().level;
        var player = Minecraft.getInstance().player;
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            var mc = Minecraft.getInstance();
            var encounter = ClientCombatState.encounter();
            if (mc.level != level || mc.player != player || mc.getConnection() == null
                || mc.getConnection().getConnection() != connection || encounter == null
                || !encounter.generation().equals(state.generation()) || !encounter.encounterId().equals(state.encounter())
                || state.sequence() <= sequence || requested == null || !requested.equals(state.operation())) return;
            sequence = state.sequence(); projection = state; ClientTacticalPlan.reason = state.reason();
            DebugDiagnostics.log("GUI_PLAN_PROJECTION", () -> "op=" + state.operation() + " running=" + state.running()
                + " version=" + state.version() + " failure=" + state.failure() + " reason=" + state.reason());
            if (state.conclusion() != null && state.conclusion().release() == ExecutionConclusion.Release.FAILED)
                ClientTacticalPlan.reason += "；控制释放失败，服务端正在核对";
            requested = state.running() ? state.operation() : null;
            if (!state.running()) {
                if (state.outcome() == OperationRecord.Outcome.REJECTED)
                    ClientJournal.rejected(state.operation(), player.getUUID(), "行动", state.failure().code(),
                        state.failure().retry(), state.reason());
                if (state.failure().code() != ActionFailure.Code.NONE) terminalFailure = ClientTacticalPlan.reason;
                ClientTacticalPlan.suspendSelection(); projection = null;
                if (!endAfterCancel) TacticalSelection.refreshSelection();
            }
            else if (ClientTacticalPlan.phase != Phase.CANCEL_PENDING) ClientTacticalPlan.phase = Phase.EXECUTING;
            if (!state.running()) terminalVersion = state.version();
            ClientTacticalPlan.tick();
        });
    }

    static boolean running() { return requested != null; }

    static void endTurn() {
        if (!running()) { CombatControls.requestFromUi(EncounterProtocol.IntentKind.END_TURN); return; }
        endAfterCancel = true; cancel();
    }

    static void cancel() {
        DebugDiagnostics.log("GUI_CANCEL", ClientTacticalPlan::diagnosticState);
        terminalFailure = "";
        ClientTacticalPlan.invalidate(); ClientTacticalPlan.arming = false;
        if (!endAfterCancel) { TacticalSelection.behavior = null; TacticalSelection.preferredCost = null; TacticalSelection.useItem = false; }
        if (!running()) { TacticalSelection.selectedTarget = null; ClientTacticalPlan.phase = Phase.IDLE; ClientTacticalPlan.reason = "已取消选择"; return; }
        ClientTacticalPlan.phase = Phase.CANCEL_PENDING;
        var state = ClientCombatState.encounter();
        if (requested != null && state != null)
            ClientPacketDistributor.sendToServer(new ActionProtocol.Cancel(state.generation(), state.encounterId(), requested,
                state.version(), Minecraft.getInstance().player.getId()));
    }

    static ActionProtocol.Projection projection() { return projection; }

    static UUID requested() { return requested; }

    static void reset() {
        projection = null;
        sequence = -1;
        requested = null;
        terminalFailure = "";
        terminalVersion = 0;
        endAfterCancel = false;
    }
}

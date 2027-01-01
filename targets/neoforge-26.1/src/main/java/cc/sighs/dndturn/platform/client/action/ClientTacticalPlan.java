package cc.sighs.dndturn.platform.client.action;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.client.input.ClientControl;
import cc.sighs.dndturn.platform.client.input.CombatControls;
import cc.sighs.dndturn.platform.client.state.ClientCombatState;
import cc.sighs.dndturn.platform.client.ui.TacticalOverlay;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Executes only the current server waypoint through the ordinary local player input/tick chain. */
public final class ClientTacticalPlan {

    public static ActionPreviewSnapshot preview() {
        return TacticalPreview.preview();
    }

    public static Vec3 previewOrigin() {
        return TacticalPreview.previewOrigin();
    }

    public static java.util.List<ActionProtocol.PreviewStep> displayRoute() {
        return TacticalPreview.displayRoute();
    }

    public static boolean trajectoryReady() {
        return TacticalPreview.trajectoryReady();
    }

    static boolean attackSelected() { return TacticalSelection.abilities.stream().anyMatch(a -> a.id().equals(TacticalSelection.behavior) && a.kind() == ActionIntent.Capability.ATTACK); }
    public record ApproachRing(Vec3 center, float radius) {}

    public static ApproachRing approachRing() {
        return TacticalPreview.approachRing();
    }

    public static boolean previewClick(ClientControl.WorldPick pick) {
        return TacticalPreview.previewClick(pick);
    }
    public enum Phase { IDLE, TARGETING, QUERYING, CONTEXT_MENU, AWAITING_SERVER, EXECUTING, CANCEL_PENDING }
    static Phase phase = Phase.IDLE;
    static long revision;
    static boolean arming, submitAfterQuery;

    public static boolean itemUseTargeting() { return TacticalSelection.useItem && phase == Phase.TARGETING && !arming; }

    /** Lever/button targeting uses the block outline so non-colliding interactive blocks remain selectable. */
    public static boolean blockUseTargeting() {
        return !TacticalSelection.useItem && phase == Phase.TARGETING && !arming && "dndturn:block".equals(TacticalSelection.behavior);
    }

    public static net.minecraft.world.level.ClipContext.Fluid cursorFluids() {
        var player = Minecraft.getInstance().player;
        if (!itemUseTargeting() || player == null) return net.minecraft.world.level.ClipContext.Fluid.NONE;
        var stack = TacticalSelection.hand == ActionIntent.Hand.OFF_HAND ? player.getOffhandItem() : player.getInventory().getItem(TacticalSelection.slot);
        if (stack.getItem() instanceof net.minecraft.world.item.BoatItem
            || stack.getItem() instanceof net.minecraft.world.item.FishingRodItem)
            return net.minecraft.world.level.ClipContext.Fluid.ANY;
        if (stack.is(net.minecraft.world.item.Items.BUCKET) || stack.is(net.minecraft.world.item.Items.GLASS_BOTTLE)
            || stack.getItem() instanceof net.minecraft.world.item.SpawnEggItem)
            return net.minecraft.world.level.ClipContext.Fluid.SOURCE_ONLY;
        return net.minecraft.world.level.ClipContext.Fluid.NONE;
    }

    public static Phase phase() { return phase; }

    public static java.util.List<ActionProtocol.Ability> abilities() {
        return TacticalSelection.abilities();
    }

    static ActionProtocol.Ability itemUseAt(ClientControl.WorldPick pick) {
        return ItemUseSelection.resolve(TacticalSelection.abilities(), pick.entity() != null ? ActionIntent.TargetKind.ENTITY
            : pick.block().getType() == net.minecraft.world.phys.HitResult.Type.BLOCK ? ActionIntent.TargetKind.BLOCK : ActionIntent.TargetKind.SELF);
    }

    public static void selectItemUse() {
        TacticalSelection.selectItemUse();
    }

    public static void selectBehavior(ActionProtocol.Ability value) {
        TacticalSelection.selectBehavior(value);
    }

    public static UUID inspected() { return TacticalSelection.selectedTarget == null ? null : TacticalSelection.selectedTarget.entity(); }

    public static void inspect(UUID value) {
        if (TacticalExecution.running()) return;
        TacticalSelection.useItem = false;
        TacticalExecution.terminalFailure = "";
        invalidate(); arming = false; TacticalSelection.behavior = null; TacticalSelection.preferredCost = null; phase = Phase.IDLE;
        var world = Minecraft.getInstance().level;
        TacticalSelection.selectedTarget = value == null || world == null ? null : new ActionIntent.Target(ActionIntent.TargetKind.ENTITY,world.dimension().identifier().toString(),value,null,-1,0,0,0);
        reason = "检查对象";
    }

    /** Evaluated only by DebugDiagnostics' lazy supplier, never from the render hot path. */
    static String diagnosticState() {
        return "query=" + TacticalRequests.queryId + " selection=" + revision + " phase=" + phase + " op=" + TacticalExecution.requested
            + " slot=" + TacticalSelection.slot + " hand=" + TacticalSelection.hand + " itemSelected=" + TacticalSelection.itemSelected
            + " confirmed=" + TacticalSelection.confirmedItem + " arming=" + arming + " autoSubmit=" + submitAfterQuery
            + " behavior=" + TacticalSelection.behavior + " turnOwner=" + TacticalTurn.turnOwner + " round=" + TacticalTurn.turnRound;
    }

    static void invalidate() {
        DebugDiagnostics.log("GUI_QUERY_INVALIDATE", ClientTacticalPlan::diagnosticState);
        TacticalPreview.clearPreview();
        TacticalRequests.reset();
        revision++;
        submitAfterQuery = false;
    }

    public static void selectSlot(int value) {
        TacticalSelection.selectSlot(value);
    }

    public static void worldClick(boolean right, UUID entity, net.minecraft.world.phys.BlockHitResult hit) {
        DebugDiagnostics.log("GUI_WORLD_CLICK", () -> "right=" + right + " entity=" + entity + " " + diagnosticState());
        if (right && phase != Phase.IDLE && phase != Phase.CONTEXT_MENU) { TacticalExecution.cancel(); return; }
        if (TacticalExecution.running()) return;
        if (arming) { reason = "等待服务器确认物品"; return; }
        if (right) {
            TacticalOverlay.anchorContextMenu();
            if (!TacticalSelection.itemSelected) TacticalSelection.slot = Minecraft.getInstance().player.getInventory().getSelectedSlot();
            arming = false;
            phase = Phase.CONTEXT_MENU; target(entity, hit); return;
        }
        if (phase == Phase.CONTEXT_MENU) { TacticalExecution.cancel(); return; }
        if (phase == Phase.TARGETING || phase == Phase.QUERYING) {
            if (TacticalSelection.useItem) {
                var selected = ItemUseSelection.resolve(TacticalSelection.abilities(), entity != null ? ActionIntent.TargetKind.ENTITY
                    : hit != null && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK ? ActionIntent.TargetKind.BLOCK : ActionIntent.TargetKind.SELF);
                if (selected == null) { reason = "此光标目标不支持使用该物品"; return; }
                TacticalSelection.behavior = selected.id();
            }
            arming = false; target(entity, hit, true); return;
        }
        // Idle block clicks use previewClick's precise movement path; entities and MISS do nothing.
    }

    public static java.util.List<ActionProtocol.Offer> offers() {
        return TacticalRequests.offers();
    }

    public static void toggleHand() {
        TacticalSelection.toggleHand();
    }

    public static void receiveOptions(ActionProtocol.Options value, IPayloadContext context) {
        TacticalRequests.receiveOptions(value, context);
    }

    public static String abilityStatus() {
        if (arming) return "正在确认物品…";
        if (TacticalSelection.confirmedItem == null && TacticalRequests.options != null) return reason;
        return TacticalSelection.itemSelected ? "此物品没有可用行为" : "选择物品查看行为";
    }

    public static String contextStatus() {
        if (TacticalRequests.queryId != null) return "正在查询…";
        return TacticalRequests.options != null && !TacticalRequests.options.reason().isEmpty() ? TacticalRequests.options.reason() : "此目标没有可用行为";
    }

    public static void choose(ActionProtocol.Offer offer) {
        TacticalRequests.choose(offer);
    }

    static String reason = "选择物品或能力；右键对象查看行为";

    private ClientTacticalPlan() {}

    public static void reset() {
        invalidate();
        TacticalSelection.reset();
        TacticalExecution.reset();
        TacticalTurn.reset();
        phase = Phase.IDLE;
        arming = false;
        reason = "选择物品或能力；右键对象查看行为";
    }

    public static boolean selectedSlot(int value) {
        return TacticalSelection.selectedSlot(value);
    }

    /** Retain choice only, never a target, preview, query or execution authorization. */
    public static void suspendSelection() {
        DebugDiagnostics.log("GUI_SELECTION_SUSPEND", ClientTacticalPlan::diagnosticState);
        invalidate(); TacticalSelection.selectedTarget = null; TacticalSelection.proof = null; TacticalSelection.confirmedItem = null; arming = false;
        if (!TacticalExecution.running()) phase = Phase.IDLE;
    }

    public static void select(ActionIntent.Capability value) {
        TacticalSelection.select(value);
    }

    public static String description() {
        String stage = switch (phase) {
            case IDLE -> "空闲"; case TARGETING -> "选择目标"; case QUERYING -> "查询目标"; case CONTEXT_MENU -> "目标菜单";
            case AWAITING_SERVER -> "等待确认"; case EXECUTING -> "执行中"; case CANCEL_PENDING -> "等待取消";
        };
        String target = "";
        if (TacticalSelection.selectedTarget != null) {
            if (TacticalSelection.selectedTarget.kind() == ActionIntent.TargetKind.SELF) target = "自身";
            else if (TacticalSelection.selectedTarget.cell() != null) target = TacticalSelection.selectedTarget.cell().x()+", "+TacticalSelection.selectedTarget.cell().y()+", "+TacticalSelection.selectedTarget.cell().z();
            else {
                target = "所选实体";
                var level = Minecraft.getInstance().level;
                if (level != null) for (var entity : level.entitiesForRendering()) if (entity.getUUID().equals(TacticalSelection.selectedTarget.entity())) { target=entity.getName().getString(); break; }
            }
        }
        String item = TacticalSelection.itemName.isBlank() ? "" : " · " + TacticalSelection.itemName;
        String hand = TacticalSelection.hand == ActionIntent.Hand.MAIN_HAND ? "主手" : "副手";
        String message = TacticalExecution.terminalFailure.isEmpty() ? reason : TacticalExecution.terminalFailure;
        return stage + " · " + hand + item + " · " + message + (target.isEmpty() ? "" : " · " + target);
    }

    public static void receive(ActionProtocol.Projection state, IPayloadContext context) {
        TacticalExecution.receive(state, context);
    }

    public static void tick() {
        var mc = Minecraft.getInstance(); var state = ClientCombatState.encounter();
        if (state != null && TacticalTurn.observeTurn(state.current(), state.round())) {
            if (!TacticalExecution.running()) { suspendSelection(); TacticalSelection.refreshSelection(); }
        }
        TacticalPreview.updatePreview();
        if (TacticalExecution.endAfterCancel && !TacticalExecution.running() && state != null && state.version() >= TacticalExecution.terminalVersion
            && mc.screen == null && mc.isWindowActive() && !ClientControl.modal()) {
            TacticalExecution.endAfterCancel = false;
            CombatControls.requestFromUi(EncounterProtocol.IntentKind.END_TURN);
        }
    }

    public static boolean running() {
        return TacticalExecution.running();
    }

    public static void endTurn() {
        TacticalExecution.endTurn();
    }

    public static void cancel() {
        TacticalExecution.cancel();
    }

    public static void target(UUID entity, net.minecraft.world.phys.BlockHitResult hit) {
        target(entity, hit, false);
    }

    static void target(UUID entity, net.minecraft.world.phys.BlockHitResult hit, boolean autoSubmit) {
        var mc = Minecraft.getInstance();
        var state = ClientCombatState.encounter();
        if (state == null || mc.player == null || TacticalExecution.running()) return;
        String dimension = mc.level.dimension().identifier().toString();
        ActionIntent.Target target;
        if (entity != null) target = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY, dimension, entity, null, -1, 0, 0, 0);
        else if (hit == null || hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS)
            target = new ActionIntent.Target(ActionIntent.TargetKind.SELF, dimension, null, null, -1, 0, 0, 0);
        else {
            BlockPos pos = hit.getBlockPos(); Vec3 local = hit.getLocation().subtract(Vec3.atLowerCornerOf(pos));
            target = new ActionIntent.Target(ActionIntent.TargetKind.BLOCK, dimension, null, new GridCell(pos.getX(), pos.getY(), pos.getZ()),
                hit.getDirection().ordinal(), Math.clamp(local.x, 0, 1), Math.clamp(local.y, 0, 1), Math.clamp(local.z, 0, 1));
        }
        TacticalSelection.selectedTarget = target;
        // Submission belongs to this query only; discovery must never inherit it.
        TacticalRequests.beginQuery(state.current(), state.round(), autoSubmit);
        if (autoSubmit) phase = Phase.QUERYING;
        else if (phase == Phase.IDLE || phase == Phase.QUERYING) phase = Phase.TARGETING;
        DebugDiagnostics.log("GUI_QUERY_SEND", () -> "generation=" + state.generation() + " encounter=" + state.encounterId()
            + " version=" + state.version() + " action=" + state.action() + " movement=" + state.movementTicks()
            + " target=" + TacticalSelection.selectedTarget + " " + diagnosticState());
        TacticalRequests.query(target);
    }

    public static void receiveSelection(ActionProtocol.SelectionResult result, IPayloadContext context) {
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> TacticalRequests.confirm(result));
    }

    public static ActionProtocol.Projection projection() {
        return TacticalExecution.projection();
    }

    /** Start steering only after the server confirms this specific plan. */
    public static UUID submitPreview(ActionIntent intent, int targetId) {
        var state = ClientCombatState.encounter();
        var player = Minecraft.getInstance().player;
        if (state == null || player == null || !player.getUUID().equals(state.current()) || running())
            throw new IllegalStateException("no idle local turn");
        UUID operation = UUID.randomUUID();
        var request = new ActionProtocol.Request(state.generation(), state.encounterId(), operation, state.version(),
                intent, intent.capability() == ActionIntent.Capability.MOVE ? null : TacticalSelection.proof,
                player.getId(), targetId);
        TacticalTurn.observeTurn(state.current(), state.round());
        TacticalExecution.terminalFailure = "";
        TacticalExecution.requested = operation;
        phase = Phase.AWAITING_SERVER;
        TacticalRequests.queryId = null;
        DebugDiagnostics.log("PLAYER_SEND", () -> "op=" + operation + " encounter=" + state.encounterId()
                + " version=" + state.version() + " " + DebugDiagnostics.intent(intent));
        net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(request);
        reason = "等待服务器校验鼠标落点";
        return operation;
    }

    public static UUID requested() {
        return TacticalExecution.requested();
    }
}

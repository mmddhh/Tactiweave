package cc.sighs.dndturn.platform.client.action;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.client.input.ClientControl;
import cc.sighs.dndturn.platform.client.state.ClientCombatState;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.spatial.PreviewPathfinder;
import cc.sighs.dndturn.platform.spatial.ProjectileProfiles;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan.*;

final class TacticalPreview {
    private TacticalPreview() {}

    static ActionPreviewSnapshot preview;

    private static LocalActionPreview localPreview;

    private static int previewTicks;

    static Vec3 previewOrigin;

    private static Vec3 jobOrigin;

    private static UUID localGeneration, localEncounter, pendingClick;

    private static long localRevision;

    private static net.minecraft.world.entity.Entity hoverEntityInstance;

    static ActionPreviewSnapshot preview() { return preview; }

    static Vec3 previewOrigin() { return previewOrigin; }

    static java.util.List<ActionProtocol.PreviewStep> displayRoute() {
        if (TacticalExecution.running()) return TacticalExecution.projection == null ? java.util.List.of()
            : TacticalExecution.projection.route().subList(TacticalExecution.projection.cursor(), TacticalExecution.projection.route().size());
        return preview == null ? java.util.List.of() : preview.route();
    }

    static boolean trajectoryReady() { return preview != null; }

    static void clearPreview() {
        preview=null; localPreview=null; pendingClick=null; jobOrigin=null; hoverEntityInstance=null;
        localGeneration=null; localEncounter=null;
    }

    private static ActionIntent.Point value(Vec3 p) { return new ActionIntent.Point(p.x(), p.y(), p.z()); }

    private static Vec3 vector(ActionIntent.Point p) { return new Vec3(p.x(), p.y(), p.z()); }

    static ApproachRing approachRing() {
        if (hoverEntityInstance==null || hoverEntityInstance.isRemoved() || !hoverEntityInstance.isAlive()) return null;
        String id=localPreview==null?TacticalSelection.behavior:localPreview.behavior;
        float radius=ProjectileProfiles.contains(id)?6:1.75F;
        return new ApproachRing(hoverEntityInstance.position().add(0,.035,0),radius);
    }

    private static Vec3 ringHit(ClientControl.WorldPick pick) {
        var ring=approachRing();
        if (ring==null || pick.block().getType()==net.minecraft.world.phys.HitResult.Type.MISS) return null;
        var hit=pick.block().getLocation();
        return Math.hypot(hit.x-ring.center().x,hit.z-ring.center().z)<=ring.radius()
            && Math.abs(hit.y-ring.center().y)<1.1 ? hit : null;
    }

    static boolean previewClick(ClientControl.WorldPick pick) {
        if (pick == null) return false;
        if (TacticalSelection.useItem && ClientTacticalPlan.phase == Phase.TARGETING && !TacticalExecution.running() && !ClientTacticalPlan.arming) {
            var ability = ClientTacticalPlan.itemUseAt(pick);
            if (ability == null) { clearPreview(); ClientTacticalPlan.reason = "此光标目标不支持使用该物品"; return true; }
            TacticalSelection.behavior = ability.id();
            if (ability.targets().equals(java.util.Set.of(ActionIntent.TargetKind.SELF))) {
                ClientTacticalPlan.target(null, null, true); return true;
            }
        }
        if (ClientTacticalPlan.phase == Phase.IDLE && !TacticalExecution.running() && !ClientTacticalPlan.arming && pick.entity() == null
            && pick.block().getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            var state = ClientCombatState.encounter();
            var player = Minecraft.getInstance().player;
            if (state == null || player == null || !player.getUUID().equals(state.current())) return true;
            ClientTacticalPlan.invalidate(); TacticalSelection.selectedTarget = null;
            TacticalSelection.behavior = "dndturn:move"; TacticalSelection.preferredCost = ActionIntent.Capability.MOVE;
            ClientTacticalPlan.phase = Phase.TARGETING;
        }
        if (TacticalExecution.running() || ClientTacticalPlan.phase!=Phase.TARGETING || ClientTacticalPlan.arming || TacticalSelection.behavior==null) return false;
        boolean ground=pick.entity()==null && "dndturn:move".equals(TacticalSelection.behavior);
        boolean selected=ClientTacticalPlan.attackSelected() || TacticalSelection.abilities.stream().anyMatch(a -> a.id().equals(TacticalSelection.behavior) && a.targets().contains(ActionIntent.TargetKind.BLOCK));
        if (!ground && !selected) return false;
        TacticalExecution.terminalFailure="";
        if (ground && !ClientTacticalPlan.attackSelected()) hoverEntityInstance=null;
        updatePreview(pick);
        if (localPreview==null) { ClientTacticalPlan.reason="此位置没有可用的本地预览"; return true; }
        pendingClick=localPreview.id;
        submitLocal();
        return true;
    }

    private static void submitLocal() {
        if (pendingClick==null || localPreview==null || !pendingClick.equals(localPreview.id) || !localPreview.done()) return;
        pendingClick=null;
        var result=localPreview.snapshot(); var state=ClientCombatState.encounter();
        if (result==null || result.intent()==null || state==null) { ClientTacticalPlan.reason=result==null?"本地路径不可用":result.reason(); return; }
        TacticalExecution.terminalFailure="";
        TacticalExecution.requested=UUID.randomUUID(); ClientTacticalPlan.phase=Phase.AWAITING_SERVER; TacticalRequests.queryId=null;
        DebugDiagnostics.log("PLAYER_SEND", () -> "op=" + TacticalExecution.requested + " encounter=" + state.encounterId()
            + " version=" + state.version() + " " + DebugDiagnostics.intent(result.intent()));
        ClientPacketDistributor.sendToServer(new ActionProtocol.Request(state.generation(),state.encounterId(),TacticalExecution.requested,state.version(),result.intent(),
                result.intent().capability() == ActionIntent.Capability.MOVE ? null : TacticalSelection.proof,
                Minecraft.getInstance().player.getId(), hoverEntityInstance == null ? -1 : hoverEntityInstance.getId()));
        ClientTacticalPlan.reason="等待服务器校验鼠标落点";
    }

    static void updatePreview() {
        previewTicks++;
        updatePreview(ClientControl.previewPick());
    }

    static void updatePreview(ClientControl.WorldPick pick) {
        var mc=Minecraft.getInstance(); var state=ClientCombatState.encounter();
        if (mc.player!=null) previewOrigin=mc.player.position();
        if (state==null || mc.player==null || mc.screen!=null || !mc.isWindowActive() || ClientControl.modal()) { clearPreview(); return; }
        if (TacticalExecution.running()) {
            if (localPreview!=null && ProjectileProfiles.contains(localPreview.behavior) && mc.player.isUsingItem() && previewTicks%4==0) {
                localPreview.refreshFlight(); preview=localPreview.snapshot();
            }
            return;
        }
        if (!state.generation().equals(localGeneration) || !state.encounterId().equals(localEncounter)
            || jobOrigin!=null && jobOrigin.distanceToSqr(mc.player.position())>.0001 || localRevision!=ClientTacticalPlan.revision) clearPreview();
        if (ClientTacticalPlan.arming || ClientTacticalPlan.phase!=Phase.TARGETING || pick==null || !mc.player.getUUID().equals(state.current())) { clearPreview(); return; }
        if (TacticalSelection.useItem) {
            var selected = ClientTacticalPlan.itemUseAt(pick);
            if (selected == null || selected.targets().equals(java.util.Set.of(ActionIntent.TargetKind.SELF))) { clearPreview(); return; }
            TacticalSelection.behavior = selected.id();
        }
        if (TacticalSelection.behavior == null) { clearPreview(); return; }
        if (hoverEntityInstance!=null && (hoverEntityInstance.isRemoved() || !hoverEntityInstance.isAlive() || hoverEntityInstance.level()!=mc.level)) clearPreview();
        java.util.UUID entityId=pick.entity();
        Vec3 inRing=TacticalSelection.useItem ? null : ringHit(pick);
        if (entityId==null && inRing!=null && !(ClientTacticalPlan.phase==Phase.IDLE && TacticalSelection.behavior==null && hoverEntityInstance==null)) entityId=hoverEntityInstance.getUUID();
        if (entityId!=null) {
            final var wanted=entityId;
            hoverEntityInstance=null;
            for (var found:mc.level.entitiesForRendering()) if (found.getUUID().equals(wanted)) { hoverEntityInstance=found; break; }
        } else hoverEntityInstance=null;
        boolean explicitEntity=TacticalSelection.behavior!=null && TacticalSelection.abilities.stream().anyMatch(a -> a.id().equals(TacticalSelection.behavior) && a.targets().contains(ActionIntent.TargetKind.ENTITY));
        String id=entityId!=null ? explicitEntity?TacticalSelection.behavior:null : TacticalSelection.behavior;
        if (id==null) { clearPreview(); return; }
        var ability=TacticalSelection.abilities.stream().filter(a -> a.id().equals(id)).findFirst().orElse(null);
        boolean blockAction=entityId==null && ability!=null && ability.targets().contains(ActionIntent.TargetKind.BLOCK);
        if (entityId==null && !id.equals("dndturn:move") && !blockAction) { clearPreview(); return; }
        var hit=pick.block();
        if (entityId==null && hit.getType()==net.minecraft.world.phys.HitResult.Type.MISS) { clearPreview(); return; }
        Vec3 desired=entityId==null?hit.getLocation():pick.entity()==null?inRing:null;
        String dimension=mc.level.dimension().identifier().toString();
        ActionIntent.Target target;
        if (entityId!=null) target=new ActionIntent.Target(ActionIntent.TargetKind.ENTITY,dimension,entityId,null,-1,0,0,0);
        else if (blockAction) {
            var bp=hit.getBlockPos(); var h=hit.getLocation().subtract(Vec3.atLowerCornerOf(bp));
            target=new ActionIntent.Target(ActionIntent.TargetKind.BLOCK,dimension,null,new GridCell(bp.getX(),bp.getY(),bp.getZ()),hit.getDirection().ordinal(),Math.clamp(h.x,0,1),Math.clamp(h.y,0,1),Math.clamp(h.z,0,1));
            desired=null;
        } else target=new ActionIntent.Target(ActionIntent.TargetKind.GROUND,dimension,null,PreviewPathfinder.key(desired),-1,0,0,0);
        boolean invalid=localPreview!=null && !localPreview.stillValid();
        boolean changed=localPreview==null || invalid || !localPreview.behavior.equals(id) || !target.equals(localPreview.target)
            || !java.util.Objects.equals(desired,localPreview.requested) || hoverEntityInstance!=localPreview.entity
            || hoverEntityInstance!=null && !hoverEntityInstance.position().equals(localPreview.entityPosition);
        if (changed) {
            pendingClick=null;
            localPreview=new LocalActionPreview(id,target,desired,hoverEntityInstance,ability,invalid?null:localPreview);
            jobOrigin=mc.player.position(); localGeneration=state.generation(); localEncounter=state.encounterId(); localRevision=ClientTacticalPlan.revision;
            // Never hide a same-target path while its replacement is being computed.
            if (preview!=null && (preview.intent()==null || !preview.intent().target().equals(target))) preview=null;
        }
        var ready=localPreview.advance();
        if (ready!=null) { preview=ready; ClientTacticalPlan.reason=ready.reason(); }
        else ClientTacticalPlan.reason="本地计算路径";
        submitLocal();
    }
}

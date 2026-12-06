package cc.sighs.tactiweave.platform.client.input;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.client.state.ClientCombatState;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.spatial.WaypointGeometry;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
public final class PlanSteering {
 private PlanSteering() {}
 private static int steeringCursor;
 private static int serverCursor;
 private static UUID steeringOperation;
 private static java.util.List<ActionProtocol.PreviewStep> steeringRoute = java.util.List.of();
 public static void reset() { steeringCursor = 0; serverCursor = 0; steeringOperation = null; steeringRoute = java.util.List.of(); }
 public record Steering(Input keys, Vec2 vector) {}
 private static Vec3 vector(ActionIntent.Point p) { return new Vec3(p.x(),p.y(),p.z()); }
    public static Steering steering(UUID requested, ActionProtocol.Projection projection, boolean cancelling) {
        var mc = Minecraft.getInstance();
        var state = ClientCombatState.encounter();
        if (cancelling) return new Steering(Input.EMPTY, Vec2.ZERO);
        if (requested == null || projection == null || !requested.equals(projection.operation()) || !projection.running() || projection.waypoint() == null || mc.player == null
            || state == null || !state.generation().equals(projection.generation()) || !state.encounterId().equals(projection.encounter()) || !ClientCombatState.movementAllowed()) return null;
        if (mc.screen != null || !mc.isWindowActive() || ClientControl.modal()) return new Steering(Input.EMPTY, Vec2.ZERO);
        GridCell cell = projection.waypoint();
        var path = projection.route();
        if (!projection.operation().equals(steeringOperation) || !path.equals(steeringRoute)
            || projection.cursor() < serverCursor) {
            steeringOperation = projection.operation();
            steeringRoute = path;
            steeringCursor = projection.cursor();
        }
        serverCursor = projection.cursor();
        steeringCursor = Math.max(steeringCursor, projection.cursor());
        if (!path.isEmpty()) {
            if (projection.cursor() == path.size()) return new Steering(Input.EMPTY, Vec2.ZERO);
            int limit = Math.min(path.size() - 1, projection.cursor() + 2);
            steeringCursor = Math.min(steeringCursor, limit);
            while (steeringCursor < limit
                && WaypointGeometry.reached(mc.player.position(), vector(path.get(steeringCursor).feet()), true, false)) steeringCursor++;
        }
        Vec3 waypoint = projection.route().isEmpty() ? new Vec3(cell.x() + .5, cell.y(), cell.z() + .5)
            : vector(path.get(steeringCursor).feet());
        Vec3 delta = waypoint.subtract(mc.player.position());
        boolean finalPoint=path.isEmpty() || steeringCursor==path.size()-1;
        if (WaypointGeometry.reached(mc.player.position(), waypoint, !path.isEmpty(), finalPoint))
            return new Steering(Input.EMPTY, Vec2.ZERO);
        double yaw = Math.toRadians(mc.player.getYRot());
        double forward = -Math.sin(yaw) * delta.x + Math.cos(yaw) * delta.z;
        double left = Math.cos(yaw) * delta.x + Math.sin(yaw) * delta.z;
        double length = Math.max(.001, Math.hypot(forward, left));
        float scale = finalPoint ? (float)Math.min(1, delta.horizontalDistance() * 3) : 1;
        boolean jump = delta.y > mc.player.maxUpStep() + .001 && mc.player.onGround();
        return new Steering(new Input(forward > .01, forward < -.01, left > .01, left < -.01, jump, false, false),
            new Vec2((float)(left / length) * scale, (float)(forward / length) * scale));
    }
}

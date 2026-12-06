package cc.sighs.tactiweave.platform.client.input;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.client.input.ClientControl;
import cc.sighs.tactiweave.platform.client.state.ClientCombatState;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
public final class PlanSteering {
 private PlanSteering() {}
 private static int steeringCursor;
 private static UUID steeringOperation;
 public static void reset() { steeringCursor = 0; steeringOperation = null; }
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
        if (!projection.operation().equals(steeringOperation)) { steeringOperation=projection.operation(); steeringCursor=projection.cursor(); }
        steeringCursor=Math.max(steeringCursor,projection.cursor());
        var path=projection.route();
        if (!path.isEmpty()) {
            while (steeringCursor<path.size()-1
                && near(mc.player.position(), vector(path.get(steeringCursor).feet()), .3, 1.0)) steeringCursor++;
        }
        Vec3 waypoint = projection.route().isEmpty() ? new Vec3(cell.x() + .5, cell.y(), cell.z() + .5)
            : vector(path.get(steeringCursor).feet());
        Vec3 delta = waypoint.subtract(mc.player.position());
        boolean finalPoint=path.isEmpty() || steeringCursor==path.size()-1;
        if (near(mc.player.position(), waypoint, path.isEmpty() ? .4 : finalPoint ? .08 : .3, finalPoint ? .75 : 1.0))
            return new Steering(Input.EMPTY, Vec2.ZERO);
        double yaw = Math.toRadians(mc.player.getYRot());
        double forward = -Math.sin(yaw) * delta.x + Math.cos(yaw) * delta.z;
        double left = Math.cos(yaw) * delta.x + Math.sin(yaw) * delta.z;
        double length = Math.max(.001, Math.hypot(forward, left));
        float scale = finalPoint ? (float)Math.min(1, delta.horizontalDistance() * 3) : 1;
        boolean jump = (delta.y > .25 || mc.player.horizontalCollision) && mc.player.onGround();
        return new Steering(new Input(forward > .01, forward < -.01, left > .01, left < -.01, jump, false, false),
            new Vec2((float)(left / length) * scale, (float)(forward / length) * scale));
    }
    /** A waypoint is reached when the feet are horizontally on it, regardless of step height. */
    private static boolean near(Vec3 position, Vec3 point, double horizontal, double vertical) {
        double dx = position.x - point.x, dz = position.z - point.z;
        return dx * dx + dz * dz < horizontal * horizontal && Math.abs(position.y - point.y) <= vertical;
    }
}

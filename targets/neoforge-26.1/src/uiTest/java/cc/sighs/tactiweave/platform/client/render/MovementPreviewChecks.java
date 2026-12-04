package cc.sighs.tactiweave.platform.client.render;

import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.spatial.MovementPreviewBudget;
import cc.sighs.tactiweave.platform.spatial.PreviewPathfinder;
import java.util.List;
import net.minecraft.world.phys.Vec3;

public final class MovementPreviewChecks {
    private static ActionProtocol.PreviewStep step(double x, double y, double z, String kind) {
        return new ActionProtocol.PreviewStep(PreviewPathfinder.value(new Vec3(x,y,z)),kind);
    }
    public static void run() {
        var route=List.of(step(2,0,0,"WALK"),step(2,0,8,"WALK"));
        var limited=MovementPreviewBudget.limit(Vec3.ZERO,route,30,.1);
        require(limited.exceeded() && limited.stop().x==2 && limited.stop().z>0 && limited.stop().z<8,"budget ignored route length or corner");
        require(close(limited.distance(),2+limited.stop().z),"charged distance and submitted endpoint disagree");
        require(PreviewPathfinder.vector(limited.route().getLast().feet()).equals(limited.stop()),"truncated route lost stop");
        require(route.size()==2 && route.getLast().feet().z()==8,"budget mutated original preview");
        var zero=MovementPreviewBudget.limit(Vec3.ZERO,route,0,.1);
        require(zero.exceeded() && zero.route().isEmpty() && zero.stop().equals(Vec3.ZERO),"zero budget offered movement");
        require(!MovementPreviewBudget.limit(Vec3.ZERO,route,100,.1).exceeded(),"affordable route truncated");
        require(MovementPreviewBudget.limit(Vec3.ZERO,route,30,.2).distance()>limited.distance(),"speed not reflected");
        require(MovementPreviewBudget.limit(Vec3.ZERO,List.of(step(10,0,0,"SWIM")),30,.1).distance()<limited.distance(),"swim cost ignored");
        require(MovementPreviewBudget.limit(Vec3.ZERO,List.of(step(1,1,0,"JUMP")),2,.1).route().isEmpty(),"stop inside jump");
        require(MovementPreviewBudget.limit(Vec3.ZERO,route,30,Double.NaN).route().isEmpty(),"invalid speed offered movement");

        Object world = new Object();
        var empty = new cc.sighs.tactiweave.platform.client.camera.CutawayMask(world, java.util.Map.of());
        Vec3 eye = new Vec3(.5, 8.5, .5), focus = new Vec3(.5, .5, .5);
        var mask = empty.move(eye, focus, p -> true);
        var center = new net.minecraft.core.BlockPos(0, 4, 0);
        require(mask.hides(center) && empty.sections().isEmpty(), "published cutaway snapshot was mutated");
        require(!mask.matches(new cc.sighs.tactiweave.platform.client.camera.CutawayMask(new Object(), mask.sections()), 0), "old-world mesh accepted");
        var updates = new cc.sighs.tactiweave.platform.client.camera.CutawayMask.Updates();
        var first = updates.update(empty, eye, focus, p -> true, p -> true);
        var unloaded = updates.update(first, eye, focus, p -> false, p -> false);
        require(unloaded.sections().isEmpty(), "stationary unload retained hidden cells");
        var reloaded = updates.update(unloaded, eye, focus, p -> true, p -> true);
        require(reloaded.hides(center), "stationary reload failed to rebuild mask");
        var newWorld = new cc.sighs.tactiweave.platform.client.camera.CutawayMask(new Object(), java.util.Map.of());
        require(updates.update(newWorld, eye, focus, p -> true, p -> true).worldIdentity() == newWorld.worldIdentity(), "cache crossed world identity");
        System.out.println("Movement preview snapshot and budget checks passed");
    }
    private static boolean close(double a,double b) { return Math.abs(a-b)<1e-8; }
    private static void require(boolean ok,String message) { if (!ok) throw new AssertionError(message); }
}

package cc.sighs.dndturn.platform.client.render;

import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.spatial.MovementPreviewBudget;
import cc.sighs.dndturn.platform.spatial.PreviewPathfinder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

final class MovementPreviewTest {
    private record Line(Vec3 from, Vec3 to, int color) {}
    private static ActionProtocol.PreviewStep step(double x, double y, double z, String kind) {
        return new ActionProtocol.PreviewStep(PreviewPathfinder.value(new Vec3(x,y,z)),kind);
    }
    @Test
    void previewStopsAtTheAffordableEndpoint() {
        var lines = new ArrayList<Line>();
        var straight = List.of(step(.3,0,0,"WALK"), step(2,0,0,"WALK"));
        MovementPathLines.emit(Vec3.ZERO, straight, 1.25, (a,b,c) -> lines.add(new Line(a,b,c)));
        assertTrue(lines.stream().anyMatch(l -> l.color() == MovementPathLines.GRAY && close(l.to().x, 1.25)));
        assertTrue(lines.stream().anyMatch(l -> l.color() == MovementPathLines.RED && close(l.from().x, 1.25)));
        assertTrue(lines.stream().allMatch(l -> l.color() == MovementPathLines.GRAY ? l.to().x <= 1.25 : l.from().x >= 1.25));

        var route=List.of(step(2,0,0,"WALK"),step(2,0,8,"WALK"));
        var limited=MovementPreviewBudget.limit(Vec3.ZERO,route,30,.1);
        assertTrue(limited.exceeded() && limited.stop().x==2 && limited.stop().z>0 && limited.stop().z<8,"budget ignored route length or corner");
        assertTrue(close(limited.distance(),2+limited.stop().z),"color boundary and submitted endpoint disagree");
        assertTrue(PreviewPathfinder.vector(limited.route().getLast().feet()).equals(limited.stop()),"truncated route lost stop");
        assertTrue(route.size()==2 && route.getLast().feet().z()==8,"budget mutated original preview");
        var zero=MovementPreviewBudget.limit(Vec3.ZERO,route,0,.1);
        assertTrue(zero.exceeded() && zero.route().isEmpty() && zero.stop().equals(Vec3.ZERO),"zero budget offered movement");
        assertTrue(!MovementPreviewBudget.limit(Vec3.ZERO,route,100,.1).exceeded(),"affordable route truncated");
        assertTrue(MovementPreviewBudget.limit(Vec3.ZERO,route,30,.2).distance()>limited.distance(),"speed not reflected");
        assertTrue(MovementPreviewBudget.limit(Vec3.ZERO,List.of(step(10,0,0,"SWIM")),30,.1).distance()<limited.distance(),"swim cost ignored");
        assertTrue(MovementPreviewBudget.limit(Vec3.ZERO,List.of(step(1,1,0,"JUMP")),2,.1).route().isEmpty(),"stop inside jump");
        assertTrue(MovementPreviewBudget.limit(Vec3.ZERO,route,30,Double.NaN).route().isEmpty(),"invalid speed offered movement");
    }

    @Test
    void cutawayRespectsWorldAndChunkLifetime() {
        Object world = new Object();
        var empty = new cc.sighs.dndturn.platform.client.camera.CutawayMask(world, java.util.Map.of());
        Vec3 eye = new Vec3(.5, 8.5, .5), focus = new Vec3(.5, .5, .5);
        var mask = empty.move(eye, focus, p -> true);
        var edge = new net.minecraft.core.BlockPos(2, 4, 0);
        assertTrue(mask.hides(edge), "cutaway omitted cell center at entry radius");
        var shiftedEye = eye.add(-.1, 0, 0);
        var shiftedFocus = focus.add(-.1, 0, 0);
        assertTrue(mask.move(shiftedEye, shiftedFocus, p -> true).hides(edge), "cutaway flickered within hysteresis band");
        assertTrue(!empty.move(shiftedEye, shiftedFocus, p -> true).hides(edge), "new cell entered through exit threshold");
        assertTrue(!mask.move(eye.add(-1, 0, 0), focus.add(-1, 0, 0), p -> true).hides(edge), "cutaway did not restore outside exit radius");
        assertTrue(!mask.hides(new net.minecraft.core.BlockPos(0, -1, 0)), "cutaway removed floor behind focus");
        assertTrue(mask.move(eye, focus, p -> false).sections().isEmpty(), "cutaway retained unloaded cells");
        assertTrue(empty.sections().isEmpty() && mask.hides(edge), "published cutaway snapshot was mutated");
        assertTrue(!mask.matches(new cc.sighs.dndturn.platform.client.camera.CutawayMask(new Object(), mask.sections()), 0), "old-world mesh accepted");
        var boundary = new cc.sighs.dndturn.platform.client.camera.CutawayMask(world, java.util.Map.of(0L, singleCell(15, 15, 15)));
        assertTrue(empty.changedSections(boundary).contains(net.minecraft.core.SectionPos.asLong(1, 1, 1)), "cutaway failed to invalidate diagonal AO neighbor");
        assertTrue(!empty.matches(boundary, net.minecraft.core.SectionPos.asLong(1, 0, 0)), "stale neighboring mesh accepted");
        assertTrue(empty.matches(boundary, net.minecraft.core.SectionPos.asLong(4, 0, 0)), "unrelated mask update invalidated remote mesh");
        var updates = new cc.sighs.dndturn.platform.client.camera.CutawayMask.Updates();
        var first = updates.update(empty, eye, focus, p -> true, p -> true);
        var unloaded = updates.update(first, eye, focus, p -> false, p -> false);
        assertTrue(unloaded.sections().isEmpty(), "stationary unload retained hidden cells");
        var reloaded = updates.update(unloaded, eye, focus, p -> true, p -> true);
        assertTrue(reloaded.hides(edge), "stationary reload failed to rebuild mask");
        var newWorld = new cc.sighs.dndturn.platform.client.camera.CutawayMask(new Object(), java.util.Map.of());
        assertTrue(updates.update(newWorld, eye, focus, p -> true, p -> true).worldIdentity() == newWorld.worldIdentity(), "cache crossed world identity");
    }
    private static cc.sighs.dndturn.platform.client.camera.CutawayMask.Cells singleCell(int x, int y, int z) {
        long[] words = new long[64];
        int bit = (y << 8) | (z << 4) | x;
        words[bit >>> 6] = 1L << (bit & 63);
        return new cc.sighs.dndturn.platform.client.camera.CutawayMask.Cells(words);
    }
    private static boolean close(double a,double b) { return Math.abs(a-b)<1e-8; }
}

package cc.sighs.tactiweave.platform.spatial;

import net.minecraft.world.phys.Vec3;

/** Position tolerances shared by player steering and server movement validation. */
public final class WaypointGeometry {
    private WaypointGeometry() {}

    public static boolean reached(Vec3 position, Vec3 point, boolean precise, boolean last) {
        double horizontal = precise ? (last ? .08 : .3) : (last ? .375 : .4);
        return horizontalDistanceSquared(position, point) < horizontal * horizontal
            && Math.abs(position.y - point.y) <= .125;
    }

    public static boolean inCorridor(Vec3 position, Vec3 start, Vec3 end, double stepHeight) {
        Vec3 edge = end.subtract(start);
        if (edge.y > stepHeight + .001) {
            double dx = position.x - start.x, dz = position.z - start.z;
            double t = Math.clamp((dx * edge.x + dz * edge.z) /
                Math.max(edge.horizontalDistanceSqr(), .0001), 0, 1);
            return horizontalDistanceSquared(position, start.add(edge.scale(t))) <= .81
                && position.y >= start.y - .125 && position.y <= start.y + 1.3;
        }
        double t = Math.clamp(position.subtract(start).dot(edge) / Math.max(edge.lengthSqr(), .0001), 0, 1);
        return position.distanceToSqr(start.add(edge.scale(t))) <= .81;
    }

    private static double horizontalDistanceSquared(Vec3 a, Vec3 b) {
        double dx = a.x - b.x, dz = a.z - b.z;
        return dx * dx + dz * dz;
    }
}

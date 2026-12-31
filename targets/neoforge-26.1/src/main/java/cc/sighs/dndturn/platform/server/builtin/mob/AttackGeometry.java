package cc.sighs.dndturn.platform.server.builtin.mob;

import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.platform.server.entity.BodyDistance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import java.util.function.Predicate;

/** A line is a finite cylinder with flat ends. Test the same body volumes before debit and on impact. */
record AttackGeometry(MobAction action, Vec3 origin, Vec3 point, AABB source) {
    static AttackGeometry aim(LivingEntity actor, Vec3 feet, LivingEntity target, MobAction action) {
        var offset = feet.subtract(actor.position());
        var source = actor.getBoundingBox().move(offset);
        if (actor instanceof EnderDragon dragon) {
            var parts = dragon.getSubEntities();
            int part = switch (action.id()) {
                case "tail" -> {
                    int nearest = 3;
                    for (int i = 4; i <= 5; i++) {
                        var box = target.getBoundingBox();
                        if (BodyDistance.squared(parts[i].getBoundingBox().move(offset), box)
                                < BodyDistance.squared(parts[nearest].getBoundingBox().move(offset), box)) nearest = i;
                    }
                    yield nearest;
                }
                case "claw" -> 2;
                default -> 0;
            };
            source = parts[part].getBoundingBox().move(offset);
        }
        return new AttackGeometry(action, source.getCenter(), target.getBoundingBox().getCenter(), source);
    }

    private static boolean intersects(LivingEntity target, Predicate<AABB> test) {
        if (target instanceof EnderDragon dragon) {
            for (var part : dragon.getSubEntities()) if (test.test(part.getBoundingBox())) return true;
            return false;
        }
        return test.test(target.getBoundingBox());
    }

    boolean reaches(LivingEntity target) {
        if (action.kind() == MobAction.Kind.SUMMON) return true;
        if (action.shape() == MobAction.Shape.LINE) return intersects(target, this::line);
        double range = action.maximumRange();
        return intersects(target, box -> BodyDistance.squared(source, box) <= range * range);
    }

    boolean hits(LivingEntity target, LivingEntity selected) {
        return switch (action.shape()) {
            case SINGLE -> target == selected;
            case SPHERE -> intersects(target, box -> box.distanceToSqr(point) <= action.radius() * action.radius());
            case LINE -> intersects(target, this::line);
        };
    }

    private boolean line(AABB box) {
        var direction = point.subtract(origin).normalize();
        if (direction.lengthSqr() == 0) return box.contains(origin);
        var end = origin.add(direction.scale(action.range()));
        if (box.contains(origin) || box.contains(end) || box.clip(origin, end).isPresent()) return true;
        if (!new AABB(origin, end).inflate(action.radius() + 1e-8).intersects(box)) return false;

        // Clip the box to the two end planes. Its projection is convex. If the axis
        // misses, the closest projected point lies on an edge between two vertices.
        Vec3[] corners = new Vec3[8];
        Vec3[] projected = new Vec3[32];
        int count = 0;
        for (int i = 0; i < 8; i++) {
            var v = new Vec3((i & 1) == 0 ? box.minX : box.maxX, (i & 2) == 0 ? box.minY : box.maxY,
                    (i & 4) == 0 ? box.minZ : box.maxZ).subtract(origin);
            corners[i] = v;
            double z = v.dot(direction);
            if (z >= 0 && z <= action.range()) projected[count++] = v.subtract(direction.scale(z));
            for (int bit = 1; bit <= 4; bit *= 2) {
                if ((i & bit) == 0) continue;
                var w = corners[i ^ bit];
                double other = w.dot(direction);
                for (int cap = 0; cap < 2; cap++) {
                    double plane = cap * action.range();
                    if ((z - plane) * (other - plane) < 0)
                        projected[count++] = v.lerp(w, (plane - z) / (other - z)).subtract(direction.scale(plane));
                }
            }
        }
        double r2 = action.radius() * action.radius();
        for (int i = 0; i < count; i++) {
            Vec3 v = projected[i];
            if (v.lengthSqr() <= r2) return true;
            for (int j = 0; j < i; j++) {
                var edge = projected[j].subtract(v);
                double along = -v.dot(edge);
                if (along > 0 && along < edge.lengthSqr()
                        && v.lengthSqr() - along * along / edge.lengthSqr() <= r2) return true;
            }
        }
        return false;
    }
}

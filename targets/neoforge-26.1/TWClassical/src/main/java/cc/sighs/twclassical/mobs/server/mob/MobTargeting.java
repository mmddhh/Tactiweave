package cc.sighs.twclassical.mobs.server.mob;

import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;

public final class MobTargeting {
    private MobTargeting() {}

    public static boolean visibleFrom(LiveActorContext actor, Vec3 feet, LivingEntity target) {
        var eye = feet.add(0, actor.body().getEyeHeight(), 0);
        return actor.level().clip(new ClipContext(eye, target.getEyePosition(), ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE, actor.body())).getType() == HitResult.Type.MISS;
    }

    public static boolean areaTarget(LiveActorContext actor, StateView state, LivingEntity center, LivingEntity victim) {
        return victim != actor.body() && victim.isAlive() && state.members().containsKey(victim.getUUID())
            && !actor.body().isAlliedTo(victim) && (center == victim || center.hasLineOfSight(victim));
    }

    static boolean hasPackAlly(LiveActorContext actor, StateView state, LivingEntity victim) {
        var allies = new ArrayList<Mob>(1);
        actor.level().getEntities(EntityTypeTest.forClass(Mob.class), victim.getBoundingBox().inflate(5),
            mob -> mob != actor.body() && mob != victim && mob.getType() == actor.body().getType()
                && mob.isAlive() && !mob.isNoAi() && state.members().containsKey(mob.getUUID())
                && mob.distanceToSqr(victim) <= 25 && mob.canAttack(victim), allies, 1);
        return !allies.isEmpty();
    }
}

package cc.sighs.twclassical.mobs.client;

import cc.sighs.twclassical.mobs.AttackVisual;
import cc.sighs.twclassical.mobs.AttackVisual.Kind;
import com.google.common.reflect.TypeToken;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.*;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.illager.AbstractIllager.IllagerArmPose;
import net.minecraft.world.entity.monster.piglin.PiglinArmPose;
import net.minecraft.world.entity.projectile.EvokerFangs;
import net.minecraft.world.entity.projectile.hurtingprojectile.*;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;
import net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent;

/** Render time keeps advancing when the encounter freezes the actor's entity tick. */
final class AttackAnimations {
    private record Pose(Kind kind, Vec3 end, long start) {}
    private static final Map<Entity, Pose> poses = new IdentityHashMap<>();
    private static long clock;

    static void registerPayload(RegisterClientPayloadHandlersEvent event) {
        event.register(AttackVisual.TYPE, (visual, context) -> {
            var mc = Minecraft.getInstance();
            var level = mc.level;
            if (level == null || mc.getConnection() == null || mc.getConnection().getConnection() != context.connection()) return;
            if (!(level.getEntity(visual.entityId()) instanceof LivingEntity actor)
                    || !actor.getUUID().equals(visual.actor()) || !visual.end().isFinite()) return;
            poses.put(actor, new Pose(visual.kind(), visual.end(), clock));
            switch (visual.kind()) {
                case FANGS -> fangs(level, actor, visual.end());
                case FIREBALL, VOLLEY, SKULL -> projectile(level, actor, visual);
                default -> {}
            }
        });
    }

    static void registerRenderer(RegisterRenderStateModifiersEvent event) {
        event.registerEntityModifier(new TypeToken<EntityRenderer<Entity, EntityRenderState>>() {}, AttackAnimations::render);
    }

    static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (!mc.isPaused()) clock++;
        poses.entrySet().removeIf(entry -> entry.getKey().isRemoved() || entry.getKey().level() != mc.level
            || clock - entry.getValue().start() >= 20);
    }

    private static void render(Entity entity, EntityRenderState state) {
        Pose pose = poses.get(entity);
        if (pose == null) return;
        float age = clock - pose.start() + state.partialTick;
        float pulse = (float) Math.sin(Math.PI * Math.min(1, age / 10));
        Kind kind = pose.kind();
        if (kind != Kind.SUMMON && state instanceof LivingEntityRenderState living) {
            Vec3 direction = pose.end().subtract(entity.getEyePosition());
            living.bodyRot = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
            living.yRot = 0;
            living.xRot = (float) -Math.toDegrees(Math.atan2(direction.y, direction.horizontalDistance()));
        }
        if (state instanceof GhastRenderState ghast) ghast.isCharging = age < 12;
        else if (state instanceof GuardianRenderState guardian) {
            guardian.attackTargetPosition = pose.end();
            guardian.lookAtPosition = pose.end();
            guardian.lookDirection = entity.getViewVector(1);
            guardian.attackTime = age;
            guardian.attackScale = Math.min(1, age / 12);
        } else if (state instanceof RavagerRenderState ravager) ravager.attackTicksRemaining = Math.max(0, 10 - age);
        else if (state instanceof HoglinRenderState hoglin) hoglin.attackAnimationRemainingTicks = Math.max(0, 10 - (int) age);
        else if (state instanceof SlimeRenderState slime) slime.squish = pulse * (slime.size * .5F + 1) * .45F;
        else if (state instanceof CreakingRenderState tree) {
            tree.ageInTicks = age;
            tree.attackAnimationState.start(0);
        } else if (state instanceof WardenRenderState warden) {
            warden.ageInTicks = age;
            (kind == Kind.SONIC ? warden.sonicBoomAnimationState : warden.attackAnimationState).start(0);
        } else if (state instanceof IllagerRenderState illager && (kind == Kind.FANGS || kind == Kind.SUMMON)) {
            illager.armPose = IllagerArmPose.SPELLCASTING;
            illager.ageInTicks = age;
        } else if (state instanceof EnderDragonRenderState dragon) dragon.flapTime += .45F * pulse;
        else if (state instanceof WitherRenderState wither) {
            wither.xHeadRots[0] -= 25 * pulse;
            wither.xHeadRots[1] -= 25 * pulse;
        } else if (kind == Kind.VOLLEY) state.ageInTicks += age * 2;
        else if (age < 10) arms(state, kind, age);
    }

    private static void arms(EntityRenderState state, Kind kind, float age) {
        if (kind == Kind.BOW && state instanceof SkeletonRenderState skeleton) {
            skeleton.isAggressive = true;
            if (skeleton.mainArm == HumanoidArm.RIGHT) skeleton.rightArmPose = HumanoidModel.ArmPose.BOW_AND_ARROW;
            else skeleton.leftArmPose = HumanoidModel.ArmPose.BOW_AND_ARROW;
        } else if (kind == Kind.CROSSBOW && state instanceof IllagerRenderState illager) {
            illager.armPose = age < 5 ? IllagerArmPose.CROSSBOW_CHARGE : IllagerArmPose.CROSSBOW_HOLD;
            illager.maxCrossbowChargeDuration = 5;
            illager.ticksUsingItem = age;
        } else if (kind == Kind.CROSSBOW && state instanceof PiglinRenderState piglin) {
            piglin.armPose = age < 5 ? PiglinArmPose.CROSSBOW_CHARGE : PiglinArmPose.CROSSBOW_HOLD;
            piglin.maxCrossbowChageDuration = 5;
            piglin.ticksUsingItem = age;
        } else if (kind == Kind.MELEE && state instanceof ArmedEntityRenderState armed) {
            armed.attackTime = age / 10;
        }
    }

    private static void fangs(ClientLevel level, LivingEntity actor, Vec3 end) {
        Vec3 start = actor.position();
        Vec3 delta = end.subtract(start);
        int count = Math.clamp((int) Math.ceil(delta.horizontalDistance() / 1.25), 1, 16);
        float yaw = (float) Math.atan2(delta.z, delta.x);
        for (int i = 1; i <= count; i++) {
            Vec3 point = start.lerp(end, (double) i / count);
            var fang = new EvokerFangs(level, point.x, point.y, point.z, yaw, 0, actor) {
                @Override public void tick() {
                    super.tick();
                    if (tickCount >= 22) discard();
                }
            };
            show(level, fang);
            fang.handleEntityEvent((byte) 4);
        }
    }

    // Local models only. Never run projectile collision, ignition or explosion logic.
    private static void projectile(ClientLevel level, LivingEntity actor, AttackVisual visual) {
        Vec3 start = actor.getEyePosition();
        Vec3 end = visual.end();
        Entity model = switch (visual.kind()) {
            case SKULL -> new WitherSkull(EntityType.WITHER_SKULL, level) {
                @Override public boolean isPickable() { return false; }
                @Override public void tick() { fly(this, start, end); }
            };
            case VOLLEY -> new SmallFireball(EntityType.SMALL_FIREBALL, level) {
                @Override public boolean isPickable() { return false; }
                @Override public void tick() { fly(this, start, end); }
            };
            default -> new LargeFireball(EntityType.FIREBALL, level) {
                @Override public boolean isPickable() { return false; }
                @Override public void tick() { fly(this, start, end); }
            };
        };
        model.snapTo(start);
        show(level, model);
    }

    private static void fly(Entity model, Vec3 start, Vec3 end) {
        Vec3 pos = start.lerp(end, Math.min(1, model.tickCount / 7.0));
        model.setPos(pos);
        model.level().addParticle(ParticleTypes.SMOKE, pos.x, pos.y, pos.z, 0, .01, 0);
        if (model.tickCount >= 7) {
            model.level().addParticle(ParticleTypes.EXPLOSION, pos.x, pos.y, pos.z, 0, 0, 0);
            model.discard();
        }
    }

    private static void show(ClientLevel level, Entity model) {
        int localId = -model.getId();
        while (level.getEntity(localId) != null) localId--;
        model.setId(localId);
        model.setOldPosAndRot();
        level.addEntity(model);
    }
}

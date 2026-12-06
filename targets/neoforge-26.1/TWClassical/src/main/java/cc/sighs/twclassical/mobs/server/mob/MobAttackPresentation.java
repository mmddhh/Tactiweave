package cc.sighs.twclassical.mobs.server.mob;

import cc.sighs.tactiweave.domain.mob.MobAction;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.MagmaCube;
import net.minecraft.world.entity.monster.Ravager;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.monster.illager.Evoker;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.phys.Vec3;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import cc.sighs.twclassical.mobs.mixin.RavagerAttackAccess;
import cc.sighs.twclassical.mobs.mixin.SpellcasterCastingAccess;

/**
 * Reuses the native attack animation and sound entry points for data-driven content attacks.
 * Nothing here deals damage or changes state; the numerical action remains the only authority.
 */
public final class MobAttackPresentation {
    private MobAttackPresentation() {}
    /** Ghast mouth opening is a charging texture swap, not a jaw animation. */
    private static final Map<UUID, Integer> CHARGING = new HashMap<>();

    public static void tick(net.minecraft.server.MinecraftServer server) {
        if (CHARGING.isEmpty()) return;
        var iterator = CHARGING.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (server.getTickCount() < entry.getValue()) continue;
            iterator.remove();
            for (var level : server.getAllLevels()) {
                if (level.getEntity(entry.getKey()) instanceof Ghast ghast) { ghast.setCharging(false); break; }
            }
        }
    }

    /** First turn of a windup action: show the native charge/aim pose without firing. */
    public static void windup(LiveActorContext actor, MobAction action, LivingEntity target) {
        var body = actor.body();
        var level = (ServerLevel) body.level();
        if (body instanceof Warden warden) {
            if (sonic(action)) {
                level.broadcastEntityEvent(warden, (byte) 62);
                play(warden, SoundEvents.WARDEN_SONIC_CHARGE);
            } else {
                level.broadcastEntityEvent(warden, (byte) 4);
            }
        } else {
            play(body, SoundEvents.PLAYER_ATTACK_SWEEP);
        }
    }

    /** The action commits its hit: play the native swing/special animation, sound and impact particles. */
    public static void attack(LiveActorContext actor, MobAction action, LivingEntity target) {
        var body = actor.body();
        var level = (ServerLevel) body.level();
        body.swing(InteractionHand.MAIN_HAND, true);
        if (body instanceof Warden warden) {
            if (sonic(action)) {
                level.broadcastEntityEvent(warden, (byte) 62);
                beam(level, warden, target);
                play(warden, SoundEvents.WARDEN_SONIC_BOOM);
            } else {
                level.broadcastEntityEvent(warden, (byte) 4);
                play(warden, SoundEvents.WARDEN_ATTACK_IMPACT);
            }
        } else if (body instanceof Ravager ravager) {
            ((RavagerAttackAccess) ravager).tactiweave$attackTick(Ravager.ATTACK_DURATION);
            play(ravager, SoundEvents.RAVAGER_ATTACK);
        } else if (body instanceof Evoker evoker) {
            boolean summon = action.id().contains("summon");
            ((SpellcasterCastingAccess) evoker).tactiweave$spellCastingTick(20);
            cast(evoker, summon);
            play(evoker, summon ? SoundEvents.EVOKER_PREPARE_SUMMON : SoundEvents.EVOKER_PREPARE_ATTACK);
        } else if (body instanceof Ghast ghast) {
            ghast.setCharging(true);
            CHARGING.put(ghast.getUUID(), level.getServer().getTickCount() + 10);
            play(ghast, SoundEvents.GHAST_SHOOT);
            flame(level, target, 12);
        } else if (body instanceof Slime slime) {
            // Vanilla slime has no limbs: a squash pulse is its closest attack animation.
            slime.targetSquish = 1.0F;
            play(slime, slime instanceof MagmaCube ? SoundEvents.MAGMA_CUBE_SQUISH : SoundEvents.SLIME_ATTACK);
        } else if (body instanceof Blaze blaze) {
            play(blaze, SoundEvents.BLAZE_SHOOT);
            flame(level, target, 6);
        } else if (body instanceof Guardian guardian) {
            play(guardian, SoundEvents.GUARDIAN_ATTACK);
        } else if (body instanceof EnderDragon dragon) {
            play(dragon, SoundEvents.ENDER_DRAGON_SHOOT);
            dragonBreath(level, dragon, target);
        } else if (body instanceof WitherBoss wither) {
            play(wither, SoundEvents.WITHER_SHOOT);
            smoke(level, target);
        } else {
            play(body, SoundEvents.PLAYER_ATTACK_STRONG);
        }
        if (target != null) crit(level, target);
    }

    private static boolean sonic(MobAction action) {
        return action.id().contains("sonic");
    }

    private static void play(LivingEntity body, SoundEvent sound) {
        body.playSound(sound, 1.0F, 1.0F);
    }

    /** The spell enum type is protected; invoke the public setter reflectively. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void cast(Evoker evoker, boolean summon) {
        try {
            Class<?> type = Class.forName("net.minecraft.world.entity.monster.illager.SpellcasterIllager$IllagerSpell");
            Object value = Enum.valueOf((Class) type, summon ? "SUMMON_VEX" : "FANGS");
            evoker.getClass().getMethod("setIsCastingSpell", type).invoke(evoker, value);
        } catch (ReflectiveOperationException ignored) {
            // Presentation only: a missing method must never fail the action.
        }
    }

    private static void beam(ServerLevel level, Warden warden, LivingEntity target) {
        if (target == null) return;
        Vec3 from = warden.getEyePosition(), to = target.getEyePosition();
        for (int i = 0; i <= 12; i++) {
            Vec3 point = from.lerp(to, i / 12.0);
            level.sendParticles(ParticleTypes.SONIC_BOOM, point.x, point.y, point.z, 1, 0, 0, 0, 0);
        }
    }

    private static void dragonBreath(ServerLevel level, EnderDragon dragon, LivingEntity target) {
        if (target == null) return;
        Vec3 from = dragon.getEyePosition(), to = target.getEyePosition();
        for (int i = 0; i <= 10; i++) {
            Vec3 point = from.lerp(to, i / 10.0);
            level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, point.x, point.y, point.z, 2, 0.1, 0.1, 0.1, 0.01);
        }
    }

    private static void crit(ServerLevel level, LivingEntity target) {
        level.sendParticles(ParticleTypes.CRIT, target.getX(), target.getY() + target.getBbHeight() * 0.5,
            target.getZ(), 8, 0.25, 0.25, 0.25, 0.1);
    }

    private static void flame(ServerLevel level, LivingEntity target, int count) {
        if (target == null) return;
        level.sendParticles(ParticleTypes.FLAME, target.getX(), target.getY() + target.getBbHeight() * 0.5,
            target.getZ(), count, 0.3, 0.3, 0.3, 0.02);
    }

    private static void smoke(ServerLevel level, LivingEntity target) {
        if (target == null) return;
        level.sendParticles(ParticleTypes.LARGE_SMOKE, target.getX(), target.getY() + target.getBbHeight() * 0.5,
            target.getZ(), 8, 0.3, 0.3, 0.3, 0.02);
    }
}

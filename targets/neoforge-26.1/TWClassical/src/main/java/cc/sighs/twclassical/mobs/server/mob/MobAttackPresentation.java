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
import cc.sighs.twclassical.mobs.AttackVisual;
import cc.sighs.twclassical.mobs.AttackVisual.Kind;
import net.minecraft.core.particles.PowerParticleOption;

public final class MobAttackPresentation {
    private MobAttackPresentation() {}

    public static void aim(LivingEntity body, LivingEntity target, boolean crossbow) {
        AttackVisual.send(body, target, crossbow ? Kind.CROSSBOW : Kind.BOW);
        var muzzle = body.getEyePosition().add(target.getEyePosition().subtract(body.getEyePosition()).normalize());
        ((ServerLevel) body.level()).sendParticles(ParticleTypes.POOF, muzzle.x, muzzle.y, muzzle.z, 3, .08, .08, .08, .01);
    }

    public static void fireball(Ghast ghast, LivingEntity target) {
        AttackVisual.send(ghast, target, Kind.FIREBALL);
        play(ghast, SoundEvents.GHAST_SHOOT);
        flame((ServerLevel) ghast.level(), target, 12);
    }

    public static void spell(Evoker caster, LivingEntity target, boolean summon) {
        AttackVisual.send(caster, target, summon ? Kind.SUMMON : Kind.FANGS);
        play(caster, summon ? SoundEvents.EVOKER_PREPARE_SUMMON : SoundEvents.EVOKER_PREPARE_ATTACK);
        ((ServerLevel) caster.level()).sendParticles(ParticleTypes.ENCHANT, caster.getX(), caster.getEyeY(),
            caster.getZ(), 24, .6, .3, .6, .2);
    }

    public static void windup(LiveActorContext actor, MobAction action, LivingEntity target) {
        var body = actor.body();
        if (body instanceof Warden && sonic(action)) {
            AttackVisual.send(body, target, Kind.SONIC);
            play(body, SoundEvents.WARDEN_SONIC_CHARGE);
        } else if (body instanceof Guardian) {
            AttackVisual.send(body, target, Kind.BEAM);
            play(body, SoundEvents.GUARDIAN_ATTACK);
        } else {
            play(body, SoundEvents.PLAYER_ATTACK_SWEEP);
        }
    }

    public static void attack(LiveActorContext actor, MobAction action, LivingEntity target) {
        var body = actor.body();
        var level = (ServerLevel) body.level();
        if (body instanceof Ghast ghast) {
            fireball(ghast, target);
            return;
        }
        if (body instanceof Evoker evoker) {
            spell(evoker, target, action.id().contains("summon"));
            return;
        }
        Kind kind = switch (action.id()) {
            case "sonic_boom" -> Kind.SONIC;
            case "beam" -> Kind.BEAM;
            case "fireball_volley" -> Kind.VOLLEY;
            case "dragon_breath" -> Kind.BREATH;
            case "wing_buffet" -> Kind.WINGS;
            case "skull" -> Kind.SKULL;
            case "wither_burst" -> Kind.BURST;
            default -> Kind.MELEE;
        };
        AttackVisual.send(body, target, kind);
        if (kind == Kind.MELEE) body.swing(InteractionHand.MAIN_HAND, true);
        if (body instanceof Warden warden) {
            if (kind == Kind.SONIC) {
                beam(level, warden, target);
                play(warden, SoundEvents.WARDEN_SONIC_BOOM);
            } else play(warden, SoundEvents.WARDEN_ATTACK_IMPACT);
        } else if (body instanceof Ravager) {
            play(body, SoundEvents.RAVAGER_ATTACK);
        } else if (body instanceof Slime slime) {
            play(slime, slime instanceof MagmaCube ? SoundEvents.MAGMA_CUBE_SQUISH : SoundEvents.SLIME_ATTACK);
        } else if (body instanceof Blaze && kind == Kind.VOLLEY) {
            play(body, SoundEvents.BLAZE_SHOOT);
            flame(level, target, 6);
        } else if (body instanceof Guardian) {
            play(body, SoundEvents.GUARDIAN_ATTACK);
        } else if (body instanceof EnderDragon dragon && kind == Kind.BREATH) {
            play(body, SoundEvents.ENDER_DRAGON_SHOOT);
            dragonBreath(level, dragon, target);
        } else if (kind == Kind.WINGS || kind == Kind.BURST) {
            play(body, kind == Kind.WINGS ? SoundEvents.ENDER_DRAGON_FLAP : SoundEvents.WITHER_SHOOT);
            level.sendParticles(kind == Kind.WINGS ? ParticleTypes.CLOUD : ParticleTypes.LARGE_SMOKE,
                body.getX(), body.getY(), body.getZ(), 32, 2, .5, 2, .12);
        } else if (body instanceof WitherBoss) {
            play(body, SoundEvents.WITHER_SHOOT);
            smoke(level, target);
        } else play(body, SoundEvents.PLAYER_ATTACK_STRONG);
        crit(level, target);
    }

    private static boolean sonic(MobAction action) {
        return action.id().contains("sonic");
    }

    private static void play(LivingEntity body, SoundEvent sound) {
        body.playSound(sound, 1.0F, 1.0F);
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
            level.sendParticles(PowerParticleOption.create(ParticleTypes.DRAGON_BREATH, 1.0F), point.x, point.y, point.z, 2, 0.1, 0.1, 0.1, 0.01);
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

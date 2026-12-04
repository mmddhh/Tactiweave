package cc.sighs.tactiweave.platform.server.runtime;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.effect.MobEffectInstance;

/** Resolves the server instance only at the Minecraft effect tick seam. */
public final class VanillaEffectHooks {
    private VanillaEffectHooks() {}
    public static void instant(net.minecraft.world.effect.MobEffect effect, ServerLevel level, Entity source, Entity owner, LivingEntity target,
            int amplifier, double scale, Runnable nativeCall) {
        if (cc.sighs.tactiweave.platform.server.effect.vanilla.VanillaEffectRoundController.instant(effect,level,source,owner,target,amplifier,scale,nativeCall)) return;
        var runtime=ServerRuntime.existingEncounter(level.getServer());
        if (runtime!=null && source instanceof net.minecraft.world.entity.AreaEffectCloud cloud
            && cc.sighs.tactiweave.platform.server.world.CloudOrigins.tagged(cloud)) {
            if (!cc.sighs.tactiweave.platform.server.world.CloudOrigins.confirmed(cloud,runtime.cloudEvidence())
                || !runtime.controlFacts().cloudTargetAllowed(cloud,target)) return;
            var domain=runtime.canonicalOutcomeEncounter(cc.sighs.tactiweave.platform.server.world.CloudOrigins.domain(cloud));
            if (runtime.world().regions().containsKey(domain)) {
                runtime.vanillaEffects().cloud(cloud,owner,target,effect,amplifier,scale,domain,
                    runtime.world().environmentStepFor(cloud),nativeCall); return;
            }
        }
        if (runtime!=null && runtime.isMember(target.getUUID())) throw new IllegalStateException("instant effect requires a bound application");
        nativeCall.run();
    }
    public static boolean holdEffect(LivingEntity actor, MobEffectInstance effect) {
        if (!(actor.level() instanceof ServerLevel level)) return false;
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        return runtime != null && runtime.holdVanillaEffect(actor, effect);
    }
    public static boolean suppressSpecial(LivingEntity actor, MobEffectInstance effect) {
        if (!(actor.level() instanceof ServerLevel level)) return false;
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        return runtime != null && runtime.isMember(actor.getUUID())
            && !cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.supported(effect);
    }
    public static boolean holdFire(Entity actor) {
        if (!(actor.level() instanceof ServerLevel level)) return false;
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        return runtime != null && runtime.holdVanillaFire(actor);
    }
    public static void heal(LivingEntity target, float amount) {
        cc.sighs.tactiweave.platform.server.effect.vanilla.VanillaEffectRoundController.heal(target, amount);
    }
    public static boolean hurt(ServerLevel level, LivingEntity target, net.minecraft.world.damagesource.DamageSource source, float amount) {
        return cc.sighs.tactiweave.platform.server.effect.vanilla.VanillaEffectRoundController.hurt(level, target, source, amount);
    }
}

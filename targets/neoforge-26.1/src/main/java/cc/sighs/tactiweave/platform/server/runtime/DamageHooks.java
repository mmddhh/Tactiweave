package cc.sighs.tactiweave.platform.server.runtime;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import cc.sighs.tactiweave.platform.server.damage.DamageAttempt;
import cc.sighs.tactiweave.platform.server.damage.TacticalDamageContext;
import cc.sighs.tactiweave.platform.server.control.WorldOutcomePolicy;
import cc.sighs.tactiweave.platform.server.effect.vanilla.VanillaEffectRoundController;
import cc.sighs.tactiweave.platform.server.runtime.AuthorityProjection;
import cc.sighs.tactiweave.platform.server.world.WorldOutcomeHooks;
/** Loader event seam and isolated platform probes; execution owners supply DamageAttempt directly. */
public final class DamageHooks {
    private DamageHooks() {}
    private static final DamageAttempt UNSCOPED = new DamageAttempt() {
        public boolean cancelDamageAttempt(LivingEntity target, DamageSource source, float amount, UUID operation) { return false; }
        public Entity damageBody(LivingEntity target, UUID operation) { return target; }
    };
    public static TacticalDamageContext.HurtObservation hurtObserved(ServerLevel level, LivingEntity target, DamageSource source,
            float amount, boolean knockback, UUID operation) {
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        return TacticalDamageContext.hurtObserved(level, target, source, amount, knockback, operation,
            runtime == null ? UNSCOPED : runtime.combat());
    }
    public static boolean hurt(ServerLevel level, LivingEntity target, DamageSource source, float amount) {
        return hurtObserved(level, target, source, amount, false, null).accepted();
    }
    public static boolean replaceNativeDamage(LivingEntity target, DamageSource source, float amount) {
        if (!(target.level() instanceof ServerLevel level) || source.is(TacticalDamageContext.DAMAGE_TYPE)
                || WorldOutcomePolicy.unscopedDamage(AuthorityProjection.incomingDamage(target, source)).allowed()) return false;
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        return runtime != null && runtime.combat().interceptMeleeIntrusion(target, source, amount);
    }
    public static void onIncoming(LivingIncomingDamageEvent event) {
        if (cc.sighs.tactiweave.platform.server.damage.CombatNexusAdapter.incoming(event)) return;
        if (WorldOutcomeHooks.authorizesDamage(event.getEntity(), event.getSource())) return;
        if (VanillaEffectRoundController.authorizeIncoming(event)) return;
        if (TacticalDamageContext.configureIncoming(event)) return;
        if (event.getEntity().level() instanceof ServerLevel
                && !WorldOutcomePolicy.unscopedDamage(AuthorityProjection.incomingDamage(event.getEntity(), event.getSource())).allowed()) {
            event.setCanceled(true);
            if (event.getEntity() instanceof ServerPlayer player)
                player.sendOverlayMessage(Component.literal("Tactiweave: unsupported external damage rejected"));
        }
    }
}

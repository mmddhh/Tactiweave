package cc.sighs.dndturn.platform.server.damage;

import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.platform.bootstrap.DNDTurnNeoForge;

import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlocksAttacks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.damagesource.DamageContainer;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingKnockBackEvent;

/** One server-thread vanilla damage call, scoped to its exact source and target. */
public final class TacticalDamageContext {
    public static final ResourceKey<DamageType> DAMAGE_TYPE = ResourceKey.create(Registries.DAMAGE_TYPE,
        Identifier.fromNamespaceAndPath(DNDTurnNeoForge.MOD_ID, "tactical"));
    private static final class Frame {
        final LivingEntity target;
        final DamageSource source;
        final boolean knockback;
        final UUID operationId;
        SurvivalRules survival;
        DamageTrace.Survival prevention;
        boolean sawKnockback;
        ItemStack blockingItem;
        InteractionHand blockingHand;
        BlocksAttacks blocking;
        float blockedContribution;
        int shieldDamage;
        boolean shieldWearCalled;
        boolean knockbackMoved;
        DamageTrace.Displacement displacement;

        Frame(LivingEntity target, DamageSource source, boolean knockback, UUID operationId) {
            this.target = target;
            this.source = source;
            this.knockback = knockback;
            this.operationId = operationId;
        }
    }
    private static final ThreadLocal<Frame> CURRENT = new ThreadLocal<>();

    public record HurtObservation(boolean accepted, float shieldBlockedContribution,
                                  boolean shieldWearCalled, boolean knockbackEventObserved,
                                  boolean knockbackMoved, boolean knockbackEnabled, DamageTrace.Displacement displacement, DamageTrace.Survival survival) {}

    private TacticalDamageContext() {}

    public static boolean restoresArmorDurability(LivingEntity target, DamageSource source) {
        Frame frame = CURRENT.get();
        return frame != null && frame.target == target && frame.source == source
            && source.is(DamageTypeTags.BYPASSES_ARMOR);
    }

    public static boolean applies(LivingEntity target, DamageSource source) {
        Frame frame = CURRENT.get();
        return frame != null && frame.target == target && frame.source == source;
    }

    public interface Shell {
        int dndturn$peek();
    }

    public static net.minecraft.world.entity.Entity currentAttacker(LivingEntity victim) {
        Frame frame = CURRENT.get();
        return frame != null && frame.target == victim && frame.operationId != null ? frame.source.getEntity() : null;
    }

    public static UUID currentOperationId(LivingEntity target) {
        Frame frame = CURRENT.get();
        return frame != null && frame.target == target ? frame.operationId : null;
    }

    /** Called only at LivingEntity.applyItemBlocking, after Incoming and before world damage. */
    public static boolean captureShieldAttempt(LivingEntity target, DamageSource source,
                                               float amount, DamageContainer container) {
        Frame frame = CURRENT.get();
        if (frame == null || frame.target != target || frame.source != source) return false;
        // Tactical damage has already used AC to resolve the attack. The vanilla method must
        // neither reduce it again nor apply its immediate block side effects.
        if (amount <= 0 || source.getDirectEntity() instanceof AbstractArrow arrow
            && arrow.getPierceLevel() > 0) return true;
        ItemStack item = target.getItemBlockingWith();
        if (item == null || !item.is(Items.SHIELD)) return true;
        BlocksAttacks blocking = item.get(DataComponents.BLOCKS_ATTACKS);
        if (blocking == null) return true;
        Vec3 sourcePosition = source.getSourcePosition();
        double angle = Math.PI;
        if (sourcePosition != null) {
            Vec3 facing = target.calculateViewVector(0.0F, target.getYHeadRot());
            Vec3 towardSource = sourcePosition.subtract(target.position());
            towardSource = new Vec3(towardSource.x, 0.0, towardSource.z).normalize();
            angle = Math.acos(Math.max(-1.0, Math.min(1.0, towardSource.dot(facing))));
        }
        float eligibleDamage = blocking.resolveBlockedDamage(source, amount, angle);
        // The tactical bypass tag deliberately skips vanilla shield reduction. For equipment
        // wear, expose the directional block to the same NeoForge cancellation/override hook.
        var event = CommonHooks.onDamageBlock(target, container, eligibleDamage, eligibleDamage > 0);
        if (eligibleDamage > 0 && event.getBlocked() && event.getBlockedDamage() > 0) {
            frame.blockingItem = item;
            frame.blockingHand = target.getUsedItemHand();
            frame.blocking = blocking;
            frame.blockedContribution = event.getBlockedDamage();
            frame.shieldDamage = event.shieldDamage();
        }
        return true;
    }

    public static boolean hurt(ServerLevel level, LivingEntity target, DamageSource source, float amount) {
        return hurt(level, target, source, amount, false);
    }

    public static boolean hurt(ServerLevel level, LivingEntity target, DamageSource source, float amount,
                               boolean knockback) {
        return hurt(level, target, source, amount, knockback, null);
    }

    public static boolean hurt(ServerLevel level, LivingEntity target, DamageSource source, float amount,
                               boolean knockback, UUID operationId) {
        return cc.sighs.dndturn.platform.server.runtime.DamageHooks.hurtObserved(level, target, source, amount, knockback, operationId).accepted();
    }

    public static HurtObservation hurtObserved(ServerLevel level, LivingEntity target, DamageSource source,
                                               float amount, boolean knockback, UUID operationId, DamageAttempt runtime, SurvivalRules survival) {
        if (!level.getServer().isSameThread() || target.level() != level
            || !source.is(DAMAGE_TYPE) || !Float.isFinite(amount) || amount < 0)
            throw new IllegalArgumentException("invalid tactical damage call");
        if (CURRENT.get() != null) throw new IllegalStateException("nested tactical damage needs a child operation");
        if (runtime != null && runtime.cancelDamageAttempt(target, source, amount, operationId))
            return new HurtObservation(false, 0, false, false, false, knockback, null, null);
        Frame frame = new Frame(target, source, knockback, operationId);
        frame.survival = survival;
        CURRENT.set(frame);
        try {
            Vec3 velocityBefore = target.getDeltaMovement();
            var body = runtime == null ? target : runtime.damageBody(target, operationId);
            boolean accepted = body.hurtServer(level, source, amount);
            if (accepted && amount > 0 && frame.blockingItem != null
                && target.getItemInHand(frame.blockingHand) == frame.blockingItem) {
                frame.blocking.hurtBlockingItem(level, frame.blockingItem, target,
                    frame.blockingHand, frame.blockedContribution, frame.shieldDamage);
                frame.shieldWearCalled = true;
            }
            if (accepted && frame.sawKnockback && !target.getDeltaMovement().equals(velocityBefore)) {
                // Settle this call's impulse once. Existing momentum belongs to the ordinary
                // body driver and must not be included in this immediate collision response.
                Vec3 positionBefore = target.position();
                Vec3 velocityAfter = target.getDeltaMovement();
                Vec3 requested = velocityAfter.subtract(velocityBefore);
                try {
                    target.move(MoverType.SELF, requested);
                    Vec3 actual = target.position().subtract(positionBefore);
                    frame.knockbackMoved = actual.lengthSqr() > 0;
                    if (operationId != null) frame.displacement = new DamageTrace.Displacement(operationId,
                        requested.x, requested.y, requested.z, actual.x, actual.y, actual.z, level.getServer().getTickCount());
                } finally {
                    // Retire only unchanged components of our impulse. Collision/contact hooks
                    // may have replaced a component; never overwrite that later world result.
                    Vec3 current = target.getDeltaMovement();
                    target.setDeltaMovement(new Vec3(
                        current.x == velocityAfter.x ? current.x - requested.x : current.x,
                        current.y == velocityAfter.y ? current.y - requested.y : current.y,
                        current.z == velocityAfter.z ? current.z - requested.z : current.z));
                }
            }
            if (accepted) target.invulnerableTime = 0;
            return new HurtObservation(accepted, frame.blockedContribution, frame.shieldWearCalled,
                frame.sawKnockback, frame.knockbackMoved, frame.knockback, frame.displacement, frame.prevention);
        } finally {
            CURRENT.remove();
        }
    }



    public static boolean appliedType(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post event,
                                      cc.sighs.dndturn.domain.mob.DamageType type) {
        var frame = CURRENT.get();
        return frame != null && frame.target == event.getEntity() && frame.source == event.getSource()
                && frame.survival != null && frame.survival.parts().stream()
                .anyMatch(segment -> segment.component().type() == type && segment.applied() > 0);
    }

    public static void beforeDamage(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Pre event) {
        var frame = CURRENT.get();
        if (frame == null || frame.survival == null || frame.target != event.getEntity()
                || frame.source != event.getSource() || frame.prevention != null) return;
        frame.prevention = frame.survival.apply(event);
    }

    public static void onKnockback(LivingKnockBackEvent event) {
        Frame frame = CURRENT.get();
        if (frame != null && event.getEntity() == frame.target) {
            if (frame.knockback) frame.sawKnockback = true;
            else event.setCanceled(true);
        }
    }
    public static boolean configureIncoming(LivingIncomingDamageEvent event) {
        Frame frame = CURRENT.get();
        if (frame == null || frame.target != event.getEntity() || frame.source != event.getSource()) return false;
        event.setInvulnerabilityTicks(1);
        return true;
    }

}

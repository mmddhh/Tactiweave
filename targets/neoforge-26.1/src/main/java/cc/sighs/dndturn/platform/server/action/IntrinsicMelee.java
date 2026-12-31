package cc.sighs.dndturn.platform.server.action;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.spatial.MinecraftCoordinates;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;

import cc.sighs.dndturn.domain.ability.BuiltinAbilities;
import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.platform.server.damage.DamageReceivers;
import cc.sighs.dndturn.platform.server.damage.MeleeAdapters;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** The audited natural melee driver. Native Mob reach is read from the active weapon without invoking item hooks. */
final class IntrinsicMelee extends AbilityAdapter {
    IntrinsicMelee() { super(BuiltinAbilities.require("dndturn:intrinsic_melee")); }
    public MeleeEffects meleeEffects(LiveActorContext actor, boolean configuredKnockback) {
        var provider = MeleeAdapters.server().attacker(actor.body());
        if (provider == null) throw new IllegalStateException("intrinsic melee provider unavailable");
        boolean punch = actor.body() instanceof ServerPlayer;
        return new MeleeEffects(provider.intrinsicDamage().applyAsDouble(actor.body()),
            punch || configuredKnockback, punch, false);
    }
    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
        var provider = MeleeAdapters.server().attacker(actor.body());
        return provider == null ? null : GrantEvidence.intrinsic(provider.id(), provider.version(), actor.id(), actor.instance());
    }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
        var found = actor.level().getEntity(intent.target().entity());
        if (actor.body() instanceof net.minecraft.world.entity.Mob mob) {
            var runtime = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.existingEncounter(actor.level().getServer());
            var content = runtime == null ? null : runtime.actorStates().content().configuredMob(state.id(), mob);
            if (content != null) {
                var traits = content.passives();
                if (traits.contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.MOUNT_ONLY)) return "no independent attack";
                if (traits.contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.AQUATIC_ATTACK)
                        && (!mob.isInWater() || mob.isVehicle() || !(found instanceof LivingEntity victim)
                        || !victim.isInWater() || mob.getTarget() != victim || !mob.canAttack(victim)
                        || mob instanceof net.minecraft.world.entity.TamableAnimal pet && pet.isTame()
                        || mob.getBrain().hasMemoryValue(net.minecraft.world.entity.ai.memory.MemoryModuleType.CHARGE_COOLDOWN_TICKS)
                        || mob.distanceToSqr(victim) >= 121 || !mob.hasLineOfSight(victim)
                        || !actor.level().getWorldBorder().isWithinBounds(victim.getBoundingBox())))
                    return "aquatic attack unavailable";
                if (traits.contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.NATIVE_MELEE)
                        && !actor.requireFacts().hostile(state.id(), actor.id(), intent.target().entity()))
                    return "no hostility";
            }
        }
        if (!(found instanceof LivingEntity target)) return null; // Common target contract rejects non-living targets.
        return DamageReceivers.server().find(target) == null ? "target receiver unavailable" : null;
    }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) {
        var target = actor.level().getEntity(intent.target().entity());
        if (target == null) return false;
        if (actor.body() instanceof net.minecraft.world.entity.Mob) {
            if (!AttackExecution.mobReach(actor.body(), target, feet)) return false;
            var runtime = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.existingEncounter(actor.level().getServer());
            var id = runtime == null ? null : runtime.encounterOf(actor.id());
            var definition = id == null ? null : runtime.actorStates().content().configuredMob(id, actor.body());
            if (definition != null && definition.passives().contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.AQUATIC_ATTACK)
                    && !actor.body().getBoundingBox().move(feet.subtract(actor.body().position())).intersects(target.getBoundingBox()))
                return false;
        } else if (MinecraftCoordinates.cell(BlockPos.containing(feet)).chebyshev(MinecraftCoordinates.cell(target.blockPosition())) > 1) return false;
        var eye = feet.add(0, actor.body().getEyeHeight(), 0);
        return actor.level().clip(new ClipContext(eye, target.getEyePosition(), ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE, actor.body())).getType() == HitResult.Type.MISS;
    }
    public void start(LiveActorContext actor, AbilityExecutionContext execution) {
        execution.melee();
    }
    public void tick(LiveActorContext actor, AbilityExecutionContext execution) {
        throw new IllegalStateException("synchronous melee already terminal");
    }
}

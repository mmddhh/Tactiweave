package cc.sighs.twclassical.action;

import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.platform.server.damage.DamageReceivers;
import cc.sighs.tactiweave.platform.server.damage.MeleeAdapters;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** The audited natural melee driver. No inventory access or held-item callbacks. */
public final class IntrinsicMelee extends AbilityAdapter {
    public IntrinsicMelee(AbilityDefinition definition) { super(definition); }
    public MeleeEffects meleeEffects(LiveActorContext actor, boolean configuredKnockback) {
        var provider = MeleeAdapters.server().attacker(actor.body());
        if (provider == null) throw new IllegalStateException("intrinsic melee provider unavailable");
        boolean punch = actor.body() instanceof ServerPlayer;
        return new MeleeEffects(provider.intrinsicDamage().applyAsDouble(actor.body()),
            punch || configuredKnockback, punch, false);
    }
    public static final class Facts implements cc.sighs.tactiweave.platform.server.ability.MinecraftAbilityFacts {
        public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
            var provider = MeleeAdapters.server().attacker(actor.body());
            return provider == null ? null : GrantEvidence.intrinsic(provider.id(), actor.id(), actor.instance());
        }
        public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
            var found = actor.level().getEntity(intent.target().entity());
            if (!(found instanceof LivingEntity target)) return null; // Common target contract rejects non-living targets.
            return DamageReceivers.server().find(target) == null ? "target receiver unavailable" : null;
        }
        public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) {
            var target = actor.level().getEntity(intent.target().entity());
            if (target == null) return false;
            if (actor.body() instanceof ServerPlayer player) {
                if (feet.distanceToSqr(target.position()) > Math.pow(cc.sighs.tactiweave.platform.server.character.PlayerWeaponRules.meleeReach(player), 2)) return false;
            } else if (MinecraftCoordinates.cell(BlockPos.containing(feet)).chebyshev(MinecraftCoordinates.cell(target.blockPosition())) > 1) return false;
            var eye = feet.add(0, actor.body().getEyeHeight(), 0);
            return actor.level().clip(new ClipContext(eye, target.getEyePosition(), ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, actor.body())).getType() == HitResult.Type.MISS;
        }
        public cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry entityGeometry(LiveActorContext actor) {
            if (actor.body() instanceof ServerPlayer player)
                return new cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry(
                    cc.sighs.tactiweave.platform.server.character.PlayerWeaponRules.meleeReach(player), 0, true);
            // Points in adjacent unit cells can be just under two blocks apart along each axis.
            return new cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry(Math.sqrt(12), 1, true);
        }
    }
    public void start(LiveActorContext actor, AbilityExecutionContext execution) {
        execution.melee();
    }
    public void tick(LiveActorContext actor, AbilityExecutionContext execution) {
        throw new IllegalStateException("synchronous melee already terminal");
    }
}

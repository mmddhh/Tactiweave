package cc.sighs.tactiweave.platform.server.action;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.server.ability.MinecraftAbilityFacts;
import cc.sighs.tactiweave.platform.server.actor.ActorEquipment;
import cc.sighs.tactiweave.platform.server.damage.DamageReceivers;
import cc.sighs.tactiweave.platform.spatial.AimGeometry.Aim;
import cc.sighs.tactiweave.platform.spatial.AimGeometry;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;

/** Read-only item, source and reach queries shared by player behaviors. */
public abstract class PlayerAbilityFacts implements MinecraftAbilityFacts {
    private final AbilityDefinition definition;
    protected PlayerAbilityFacts(AbilityDefinition definition) { this.definition = Objects.requireNonNull(definition); }
    public final AbilityDefinition definition() { return definition; }

    @Override public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
        if (!(actor.body() instanceof ServerPlayer player) || hand == null) return null;
        if (definition.kind() == ActionIntent.Capability.USE_BLOCK) return GrantEvidence.basic(hand);
        var stack = player.getItemInHand(InteractionHand.valueOf(hand.name()));
        return supportsItem(stack) ? ActorEquipment.bind(actor, GrantEvidence.equipment(hand, ActorEquipment.reference(actor, hand))) : null;
    }
    @Override public final String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
        var rejection = unavailable(actor.requirePlayer(), intent, state);
        return rejection == null ? unavailableFacts(actor, intent, state) : rejection;
    }
    @Override public final boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) { return canExecute(actor.requirePlayer(), intent, feet); }
    public boolean supportsItem(ItemStack stack) { return true; }
    public int approachRadius() { return 4; }
    protected String unavailableFacts(LiveActorContext actor, ActionIntent intent, StateView state) { return null; }
    public abstract String unavailable(ServerPlayer player, ActionIntent intent, StateView state);
    protected double entityRange(ServerPlayer player) { return player.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ENTITY_INTERACTION_RANGE); }
    @Override public cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry entityGeometry(LiveActorContext actor) {
        return definition().targets().contains(ActionIntent.TargetKind.ENTITY)
                ? new cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry(entityRange(actor.requirePlayer()), 0, true) : null;
    }
    protected ClipContext.Fluid fluids(ServerPlayer player, ActionIntent intent) { return ClipContext.Fluid.NONE; }
    public boolean canExecute(ServerPlayer player, ActionIntent intent, Vec3 feet) {
        if (intent.target().kind() == ActionIntent.TargetKind.SELF) return true;
        GridCell target = ActionExecutionCoordinator.targetCell(player, intent);
        Vec3 eye = feet.add(0, player.getEyeHeight(), 0), destination;
        if (intent.target().kind() == ActionIntent.TargetKind.ENTITY) {
            var entity = player.level().getEntity(intent.target().entity());
            if (entity == null || feet.distanceToSqr(entity.position()) > Math.pow(entityRange(player), 2)) return false;
            destination = entity.getEyePosition();
        } else {
            var t = intent.target();
            destination = new Vec3(target.x() + t.x(), target.y() + t.y(), target.z() + t.z());
            if (eye.distanceToSqr(destination) > Math.pow(player.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.BLOCK_INTERACTION_RANGE), 2)) return false;
        }
        if (intent.target().kind() == ActionIntent.TargetKind.BLOCK) {
            BlockPos wanted = MinecraftCoordinates.pos(target);
            var solid = player.level().clip(new ClipContext(eye, destination, ClipContext.Block.COLLIDER, fluids(player, intent), player));
            if (solid.getType() == HitResult.Type.MISS || solid.getBlockPos().equals(wanted)) return true;
            var outline = player.level().clip(new ClipContext(eye, destination, ClipContext.Block.OUTLINE, fluids(player, intent), player));
            return outline.getType() == HitResult.Type.BLOCK && outline.getBlockPos().equals(wanted);
        }
        var hit = player.level().clip(new ClipContext(eye, destination, ClipContext.Block.COLLIDER, fluids(player, intent), player));
        return hit.getType() == HitResult.Type.MISS;
    }
    public static InteractionHand hand(ActionIntent intent) { return InteractionHand.valueOf(intent.hand().name()); }
    public static ItemStack stack(ServerPlayer player, ActionIntent intent) { return player.getItemInHand(hand(intent)); }
    protected static BlockHitResult hit(ActionIntent intent) {
        var t = intent.target(); var pos = MinecraftCoordinates.pos(t.cell());
        return new BlockHitResult(new Vec3(pos.getX() + t.x(), pos.getY() + t.y(), pos.getZ() + t.z()), Direction.values()[t.face()], pos, false);
    }
    /** Pure orientation proposal; applying it is a separate, audited pose-only step. */

    @Override public Aim proposedAim(LiveActorContext actor, ActionIntent intent) {
        return plannedAim(actor.requirePlayer(), intent);
    }

    public static Aim plannedAim(ServerPlayer player, ActionIntent intent) {
        Vec3 destination;
        if (intent.target().kind() == ActionIntent.TargetKind.ENTITY) destination = player.level().getEntity(intent.target().entity()).getBoundingBox().getCenter();
        else if (intent.target().kind() == ActionIntent.TargetKind.BLOCK) destination = hit(intent).getLocation();
        else return new Aim(player.getYRot(), player.getXRot());
        return AimGeometry.plannedAim(player.getEyePosition(), destination);
    }
    protected static String attackTarget(ServerPlayer player, ActionIntent intent, StateView state) {
        var target = player.level().getEntity(intent.target().entity());
        if (!(target instanceof net.minecraft.world.entity.LivingEntity living)) return null;
        return DamageReceivers.server().find(living) != null ? null : "target combat adapter unavailable";
    }
}

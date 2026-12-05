package cc.sighs.tactiweave.platform.server.action;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.platform.projection.PresentationUseIdentity;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.spatial.AimGeometry.Aim;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

/** Player inventory and game-mode execution hooks, with source and geometry supplied by PlayerAbilityFacts. */
public abstract class PlayerBehavior extends PlayerAbilityFacts implements AbilityExecutor {
    protected PlayerBehavior(AbilityDefinition definition) { super(definition); }
    @Override public final void prepare(ActionExecutionCoordinator a, LiveActorContext actor, ActionExecutionCoordinator.Execution e) { prepare(a, actor.requirePlayer(), e); }
    @Override public final void start(ActionExecutionCoordinator a, LiveActorContext actor, ActionExecutionCoordinator.Execution e) { start(a, actor.requirePlayer(), e); }
    @Override public final void tick(ActionExecutionCoordinator a, LiveActorContext actor, ActionExecutionCoordinator.Execution e) { tick(a, actor.requirePlayer(), e); }
    @Override public final void requestCancel(ActionExecutionCoordinator a, LiveActorContext actor, ActionExecutionCoordinator.Execution e) { requestCancel(a, actor.requirePlayer(), e); }
    @Override public final void release(ActionExecutionCoordinator a, LiveActorContext actor, ActionExecutionCoordinator.Execution e) { release(a, actor.requirePlayer(), e); }
    public void prepare(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution) {
        var intent = execution.root.intent();
        if (intent.target().cell() != null) {
            BlockPos pos = MinecraftCoordinates.pos(intent.target().cell());
            if (player.level().getServer().isUnderSpawnProtection(player.level(), pos, player) || !player.level().mayInteract(player, pos))
                throw new IllegalStateException("protected block");
        }
    }
    public abstract void start(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution);
    public abstract void tick(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution);
    public void requestCancel(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution) {}
    public void release(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution) {
        if (execution.useIdentity != null && player.isUsingItem()
            && execution.useIdentity.equals(((PresentationUseIdentity)player).tactiweave$useIdentity())) player.stopUsingItem();
    }
    /** No replay: persisted evidence cannot prove that Minecraft side effects did not happen. */
    public String recoveryReason() { return "behavior execution evidence uncertain; not replayed"; }
    public static void applyAim(Aim aim, net.minecraft.world.entity.LivingEntity player) {
        player.setYRot(aim.yaw()); player.setXRot(aim.pitch()); player.setYHeadRot(aim.yaw());
    }
}

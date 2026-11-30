package cc.sighs.tactiweave.platform.server.action;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.platform.projection.PresentationUseIdentity;
import cc.sighs.tactiweave.platform.server.control.ActiveBodyControl;
import cc.sighs.tactiweave.platform.spatial.AimGeometry;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.*;

/** Ordinary ammunition only; launch ownership outlives this adapter's execution. */
public abstract class RangedItemUse extends PlayerBehavior {
    protected RangedItemUse(AbilityDefinition definition) { super(definition); }
    public void start(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution) {
        var engine = actions.engine; UUID child = UUID.randomUUID();
        var root = execution.root;
        var snapshot = new OperationRecord.Snapshot(child, root.operationId(), root.encounterId(), player.getUUID(), player.getUUID(),
            root.target(), actions.evidence.planClock(), engine.stateView(root.encounterId()).version(), MinecraftCoordinates.cell(player.blockPosition()), execution.targetCell,
            OperationRecord.Kind.ATTACK, actions.generation);
        boolean opening = !engine.hasAttemptedAttack(root.encounterId(), player.getUUID())
            && player.level().getEntity(root.target()) instanceof net.minecraft.world.entity.Mob mob && mob.getTarget() != player;
        if (!engine.beginPlanStep(snapshot)) throw new IllegalStateException("ranged attack rejected");
        execution.launchTrace = actions.combat.rangedTrace(player, root.target(), child, opening);
        execution.action = child;
        aim(player, root.target());
        try (var launch = new TacticalLaunchContext(player.getUUID(), root.encounterId(), child, root.target(), execution.launchTrace, root.operationId(), root.intent())) {
            InteractionResult result = player.gameMode.useItem(player, player.level(), stack(player, execution.root.intent()), hand(execution.root.intent()));
            execution.spawned.addAll(launch.spawned());
            actions.confirmSourceChange(player, execution);
            if (player.isUsingItem()) {
                execution.useIdentity = ((PresentationUseIdentity)player).tactiweave$useIdentity();
                execution.awaitingRangedRelease = execution.spawned.isEmpty();
                engine.publish(root.encounterId(), child, execution.actionStep++, OperationRecord.Outcome.ACCEPTED, "ranged attack charging", 0, 0, false);
                actions.send(player, root, null, true, "charging ranged attack");
            } else finishLaunch(actions, player, execution, result.consumesAction());
        } catch (RuntimeException failure) {
            actions.finishAction(player, execution, OperationRecord.Outcome.UNKNOWN, "projectile launch outcome unknown");
        }
    }
    public void tick(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution) {
        if (!canExecute(player, execution.root.intent(), player.position())) throw new IllegalStateException("ranged target out of reach");
        if (!player.isUsingItem()) throw new IllegalStateException("ranged charge interrupted");
        aim(player, execution.root.target());
        try (var launch = new TacticalLaunchContext(player.getUUID(), execution.root.encounterId(), execution.action, execution.root.target(), execution.launchTrace, execution.root.operationId(), execution.root.intent())) {
            execution.awaitingRangedRelease = false;
            ActiveBodyControl.tickUse(player);
            ItemStack weapon = stack(player, execution.root.intent());
            actions.confirmSourceChange(player, execution);
            if (weapon.getItem() instanceof BowItem && player.getTicksUsingItem() >= 20) {
                player.releaseUsingItem();
                execution.spawned.addAll(launch.spawned());
                actions.confirmSourceChange(player, execution);
                finishLaunch(actions, player, execution, true);
            } else if (weapon.getItem() instanceof CrossbowItem && net.minecraft.world.item.CrossbowItem.isCharged(weapon)) {
                player.releaseUsingItem();
                InteractionResult result = player.gameMode.useItem(player, player.level(), weapon, hand(execution.root.intent()));
                execution.spawned.addAll(launch.spawned());
                actions.confirmSourceChange(player, execution);
                finishLaunch(actions, player, execution, result.consumesAction());
            } else {
                execution.spawned.addAll(launch.spawned());
                execution.awaitingRangedRelease = execution.spawned.isEmpty();
            }
        } catch (RuntimeException failure) {
            actions.finishAction(player, execution, OperationRecord.Outcome.UNKNOWN, "ranged execution outcome unknown");
        }
    }
    private static void finishLaunch(ActionExecutionCoordinator actions, ServerPlayer player,
                                     ActionExecutionCoordinator.Execution execution, boolean consumed) {
        if (!execution.spawned.isEmpty())
            actions.finishAction(player, execution, OperationRecord.Outcome.COMPLETED, "projectile launch observed");
        else if (consumed)
            actions.finishAction(player, execution, OperationRecord.Outcome.UNKNOWN, "native use consumed without observed launch");
        else actions.finishAction(player, execution, OperationRecord.Outcome.REJECTED, "projectile launch rejected");
    }

    private static void aim(ServerPlayer player, UUID target) {
        var entity = player.level().getEntity(target);
        if (entity == null) throw new IllegalStateException("target unavailable");
        PlayerBehavior.applyAim(AimGeometry.plannedAim(player.getEyePosition(), entity.getBoundingBox().getCenter()), player);
    }
}

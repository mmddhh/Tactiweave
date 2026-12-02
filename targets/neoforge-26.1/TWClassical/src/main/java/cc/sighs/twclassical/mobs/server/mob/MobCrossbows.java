package cc.sighs.twclassical.mobs.server.mob;

import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.tactiweave.platform.server.action.TacticalLaunchContext;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.enchantment.ItemEnchantments;

final class MobCrossbows {
    private MobCrossbows() {}
    static boolean ordinary(LivingEntity mob, ItemStack weapon) {
        if (!weapon.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY).isEmpty()) return false;
        var loaded = weapon.getOrDefault(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.EMPTY).itemCopies();
        var ammunition = loaded.isEmpty() ? mob.getProjectile(weapon) : loaded.getFirst();
        return loaded.size() <= 1 && ammunition.is(Items.ARROW) && ammunition.getComponentsPatch().isEmpty();
    }

    static void shoot(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution,
                      CrossbowItem bow, LivingEntity target) {
        var weapon = actor.body().getMainHandItem();
        if (!ordinary(actor.body(), weapon)) throw new IllegalStateException("ordinary crossbow ammunition required");
        actions.beginStep(actor.body(), execution);
        if (!CrossbowItem.isCharged(weapon)) {
            int elapsed = CrossbowItem.getChargeDuration(weapon, actor.body());
            bow.onUseTick(actor.level(), actor.body(), weapon, bow.getUseDuration(weapon, actor.body()) - elapsed);
        }
        if (!CrossbowItem.isCharged(weapon)) {
            actions.finishAction(actor.body(), execution, OperationRecord.Outcome.REJECTED, "crossbow failed to load");
            return;
        }
        actions.accept(actor.body(), execution, "crossbow loaded");
        var root = execution.snapshot();
        try (var launch = new TacticalLaunchContext(actor.id(), root.encounterId(), execution.actionOperation(),
                target.getUUID(), null, root.operationId(), root.intent())) {
            bow.performShooting(actor.level(), actor.body(), InteractionHand.MAIN_HAND, weapon, CrossbowItem.MOB_ARROW_POWER, 1, target);
            var outcome = launch.spawned().size() == 1 ? OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.UNKNOWN;
            actions.finishAction(actor.body(), execution, outcome, "crossbow launch");
        }
    }
}

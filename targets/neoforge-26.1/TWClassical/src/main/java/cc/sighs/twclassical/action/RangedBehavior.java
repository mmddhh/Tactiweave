package cc.sighs.twclassical.action;
import cc.sighs.tactiweave.platform.server.action.RangedItemUse;
import cc.sighs.tactiweave.platform.server.action.ActionExecutionCoordinator;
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
public final class RangedBehavior extends RangedItemUse {
    private final Item weapon;
    public RangedBehavior(AbilityDefinition definition, Item weapon) {
        super(definition);
        this.weapon = weapon;
    }
    @Override public boolean supportsItem(ItemStack stack) { return weapon instanceof BowItem ? stack.getItem() instanceof BowItem
            : weapon instanceof CrossbowItem ? stack.getItem() instanceof CrossbowItem
            : weapon instanceof SnowballItem ? stack.getItem() instanceof SnowballItem : stack.is(weapon); }
    @Override public cc.sighs.tactiweave.domain.ability.GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
        var source = super.source(actor, hand);
        if (source == null || weapon instanceof SnowballItem) return source;
        var player = actor.requirePlayer();
        var dependencies = new HashMap<>(source.dependencies());
        dependencies.put("ammunition", ammunition(player, player.getItemInHand(
            net.minecraft.world.InteractionHand.valueOf(hand.name()))));
        return source.withDependencies(dependencies);
    }
    private static String ammunition(ServerPlayer player, ItemStack weapon) {
        var charged = weapon.get(net.minecraft.core.component.DataComponents.CHARGED_PROJECTILES);
        // Loaded projectiles already participate in the crossbow stack fingerprint.
        if (charged != null && !charged.isEmpty()) return "charged";
        ItemStack selected = player.getProjectile(weapon);
        if (selected.isEmpty()) return "empty";
        String address = "supplied";
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            if (selected == player.getInventory().getItem(slot)) { address = Integer.toString(slot); break; }
        }
        return address + "/" + cc.sighs.tactiweave.platform.observation.ItemStackFingerprint.revision(player, selected);
    }
    @Override public String unavailable(ServerPlayer player, ActionIntent intent, StateView state) {
        if (!supportsItem(stack(player, intent))) return "selected ranged weapon required";
        try { validateAmmo(player, intent); } catch (IllegalStateException e) { return e.getMessage(); }
        return attackTarget(player, intent, state);
    }
    private void validateAmmo(ServerPlayer player, ActionIntent intent) {
            ItemStack weapon = stack(player, intent);
            if (!weapon.getOrDefault(net.minecraft.core.component.DataComponents.ENCHANTMENTS,
                net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY).isEmpty()) throw new IllegalStateException("ranged enchantments unsupported");
            if (!(weapon.getItem() instanceof SnowballItem)) {
                if (!ammunition(player, weapon).equals(intent.source().dependencies().get("ammunition")))
                    throw new IllegalStateException("selected ammunition changed");
                var charged = weapon.get(net.minecraft.core.component.DataComponents.CHARGED_PROJECTILES);
                var ammo = charged != null && !charged.isEmpty() ? charged.itemCopies() : List.of(player.getProjectile(weapon));
                if (ammo.size() != 1 || !cc.sighs.twclassical.characters.DndEquipmentItems.supportsAmmunition(weapon.getItem(), ammo.getFirst())
                    || ammo.getFirst().has(net.minecraft.core.component.DataComponents.POTION_CONTENTS))
                    throw new IllegalStateException("compatible ordinary ammunition required");
            }
    }
    @Override public void tick(ActionExecutionCoordinator actions, ServerPlayer player, ActionExecutionCoordinator.Execution execution) {
        validateAmmo(player, execution.snapshot().intent());
        super.tick(actions, player, execution);
    }
    @Override protected double entityRange(net.minecraft.server.level.ServerPlayer player) { return 6; }
    @Override public Set<Integer> observationSlots(LiveActorContext actor, ActionIntent intent) {
        actor.requirePlayer();
        if (intent.behaviorId().equals("dndturn:snowball")) return super.observationSlots(actor, intent);
        // Bow/crossbow ammunition may be selected from any player inventory slot.
        var slots = new HashSet<Integer>();
        for (int slot = 0; slot <= 40; slot++) slots.add(slot);
        return Set.copyOf(slots);
    }
}

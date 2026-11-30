package cc.sighs.twclassical.action;
import cc.sighs.tactiweave.platform.server.action.RangedItemUse;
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
                var charged = weapon.get(net.minecraft.core.component.DataComponents.CHARGED_PROJECTILES);
                var ammo = charged != null && !charged.isEmpty() ? charged.itemCopies() : List.of(player.getProjectile(weapon));
                if (ammo.size() != 1 || !cc.sighs.twclassical.characters.DndEquipmentItems.supportsAmmunition(weapon.getItem(), ammo.getFirst())
                    || ammo.getFirst().has(net.minecraft.core.component.DataComponents.POTION_CONTENTS))
                    throw new IllegalStateException("compatible ordinary ammunition required");
            }
    }
    @Override protected double entityRange() { return 6; }
    @Override public Set<Integer> observationSlots(LiveActorContext actor, ActionIntent intent) {
        actor.requirePlayer();
        if (intent.behaviorId().equals("dndturn:snowball")) return super.observationSlots(actor, intent);
        // Bow/crossbow ammunition may be selected from any player inventory slot.
        var slots = new HashSet<Integer>();
        for (int slot = 0; slot <= 40; slot++) slots.add(slot);
        return Set.copyOf(slots);
    }
}

package cc.sighs.tactiweave.platform.mixin.server.lifecycle;

import cc.sighs.tactiweave.platform.server.actor.EquipmentRevisions;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** Local write evidence only; no inventory contents or rule authority are mirrored. */
@Mixin(Inventory.class)
public abstract class InventoryRevisionMixin implements EquipmentRevisions {
    @Shadow private int selected;
    @Unique private final long[] tactiweave$writes = new long[36];
    @Unique private long tactiweave$selection;
    public long tactiweave$equipmentRevision(EquipmentSlot slot) {
        if (slot != EquipmentSlot.MAINHAND) throw new IllegalArgumentException("inventory main hand only");
        return Math.addExact(tactiweave$selection, tactiweave$writes[selected]);
    }
    @Unique private void tactiweave$write(int slot) {
        if (slot >= 0 && slot < tactiweave$writes.length) tactiweave$writes[slot] = Math.incrementExact(tactiweave$writes[slot]);
    }
    @Inject(method="setItem", at=@At("RETURN"), require=1)
    private void tactiweave$set(int slot, ItemStack stack, CallbackInfo ci) { tactiweave$write(slot); }
    @Inject(method="setSelectedItem", at=@At("RETURN"), require=1)
    private void tactiweave$selected(ItemStack stack, CallbackInfoReturnable<ItemStack> ci) { tactiweave$write(selected); }
    @Inject(method="setSelectedSlot", at=@At("HEAD"), require=1)
    private void tactiweave$select(int slot, CallbackInfo ci) {
        if (slot != selected && Inventory.isHotbarSlot(slot)) tactiweave$selection = Math.incrementExact(tactiweave$selection);
    }
    @Inject(method="removeItem(II)Lnet/minecraft/world/item/ItemStack;", at=@At("RETURN"), require=1)
    private void tactiweave$remove(int slot, int count, CallbackInfoReturnable<ItemStack> ci) {
        if (!ci.getReturnValue().isEmpty()) tactiweave$write(slot);
    }
    @Inject(method="removeItemNoUpdate", at=@At("RETURN"), require=1)
    private void tactiweave$removeQuiet(int slot, CallbackInfoReturnable<ItemStack> ci) { tactiweave$write(slot); }
    @Inject(method={"clearContent", "load"}, at=@At("RETURN"), require=1)
    private void tactiweave$reset(CallbackInfo ci) { tactiweave$selection = Math.incrementExact(tactiweave$selection); }
}

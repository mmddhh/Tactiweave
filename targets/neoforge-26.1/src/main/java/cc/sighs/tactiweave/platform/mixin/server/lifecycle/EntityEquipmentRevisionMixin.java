package cc.sighs.tactiweave.platform.mixin.server.lifecycle;

import cc.sighs.tactiweave.platform.server.actor.EquipmentRevisions;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(EntityEquipment.class)
public abstract class EntityEquipmentRevisionMixin implements EquipmentRevisions {
    @Unique private final long[] tactiweave$revisions = new long[EquipmentSlot.values().length];
    public long tactiweave$equipmentRevision(EquipmentSlot slot) { return tactiweave$revisions[slot.ordinal()]; }
    @Inject(method="set", at=@At("RETURN"), require=1)
    private void tactiweave$set(EquipmentSlot slot, ItemStack stack, CallbackInfoReturnable<ItemStack> ci) {
        tactiweave$revisions[slot.ordinal()] = Math.incrementExact(tactiweave$revisions[slot.ordinal()]);
    }
    @Inject(method="setAll", at=@At("RETURN"), require=1)
    private void tactiweave$setAll(EntityEquipment source, CallbackInfo ci) { tactiweave$advanceAll(); }
    @Inject(method="clear", at=@At("RETURN"), require=1)
    private void tactiweave$clear(CallbackInfo ci) { tactiweave$advanceAll(); }
    @Unique private void tactiweave$advanceAll() {
        for (int i=0;i<tactiweave$revisions.length;i++) tactiweave$revisions[i]=Math.incrementExact(tactiweave$revisions[i]);
    }
}

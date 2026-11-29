package cc.sighs.tactiweave.platform.mixin.client.simulation;

import cc.sighs.tactiweave.platform.client.state.ClientCombatState;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Local movement prediction keeps running while body effects and active item use remain paused. */
@Mixin(LivingEntity.class)
public abstract class ClientMovementBodyMixin {
    private boolean tactiweave$holdBody() {
        return (Object) this == Minecraft.getInstance().player
            && ClientCombatState.holdBodySubsystemsDuringMovement();
    }

    @Inject(method = "tickEffects", at = @At("HEAD"), cancellable = true)
    private void tactiweave$holdEffects(CallbackInfo callback) {
        if (tactiweave$holdBody()) callback.cancel();
    }

    @Inject(method = "updateUsingItem(Lnet/minecraft/world/item/ItemStack;)V",
        at = @At("HEAD"), cancellable = true)
    private void tactiweave$holdItemUse(ItemStack stack, CallbackInfo callback) {
        if ((Object)this == Minecraft.getInstance().player && ClientCombatState.gameplayPaused()) callback.cancel();
    }
}

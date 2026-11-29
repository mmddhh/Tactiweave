package cc.sighs.tactiweave.platform.mixin.client.presentation;

import cc.sighs.tactiweave.platform.client.presentation.PresentationUse;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(net.minecraft.client.renderer.entity.player.AvatarRenderer.class)
public abstract class PresentationAvatarMixin {
    @Redirect(method = "getArmPose(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/client/model/HumanoidModel$ArmPose;", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Avatar;getUsedItemHand()Lnet/minecraft/world/InteractionHand;"))
    private static InteractionHand tactiweave$getUsedItemHandAvatar(net.minecraft.world.entity.Avatar entity) { return PresentationUse.hand(entity); }
    @Redirect(method = "getArmPose(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/client/model/HumanoidModel$ArmPose;", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Avatar;getUseItemRemainingTicks()I"))
    private static int tactiweave$getUseItemRemainingTicksAvatar(net.minecraft.world.entity.Avatar entity) { return PresentationUse.remaining(entity); }
}

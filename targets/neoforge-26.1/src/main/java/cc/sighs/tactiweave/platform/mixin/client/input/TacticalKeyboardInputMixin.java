package cc.sighs.tactiweave.platform.mixin.client.input;

import cc.sighs.tactiweave.platform.client.action.ClientTacticalPlan;
import cc.sighs.tactiweave.platform.client.input.ClientControl;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardInput.class)
public abstract class TacticalKeyboardInputMixin extends ClientInput {
    @Inject(method = "tick", at = @At("TAIL"))
    private void tactiweave$input(CallbackInfo ci) {
        var steering = cc.sighs.tactiweave.platform.client.input.PlanSteering.steering(ClientTacticalPlan.requested(), ClientTacticalPlan.projection(), ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.CANCEL_PENDING);
        if (steering != null) { keyPresses = steering.keys(); moveVector = steering.vector(); return; }
        if (ClientControl.blockMovement()) { keyPresses = Input.EMPTY; moveVector = Vec2.ZERO; }
    }
}

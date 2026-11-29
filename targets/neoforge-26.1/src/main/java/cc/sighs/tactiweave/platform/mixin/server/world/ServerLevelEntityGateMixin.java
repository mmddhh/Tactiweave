package cc.sighs.tactiweave.platform.mixin.server.world;

import cc.sighs.tactiweave.platform.server.runtime.ActorLifecycleHooks;
import cc.sighs.tactiweave.platform.server.runtime.MinecraftCombatRuntime;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep the vanilla entity container maintenance while skipping paused simulation before despawn and tickCount. */
@Mixin(ServerLevel.class)
public abstract class ServerLevelEntityGateMixin {
    @Inject(method = "tickPassenger(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;rideTick()V", shift = At.Shift.AFTER))
    private void tactiweave$observePassengerStep(Entity vehicle, Entity passenger, CallbackInfo callback) {
        if (passenger instanceof net.minecraft.world.entity.LivingEntity living
                && !(passenger instanceof net.minecraft.server.level.ServerPlayer)) {
            var level = (ServerLevel) (Object) this;
            ActorLifecycleHooks.simulated(living);
        }
    }
    @Redirect(method = "lambda$tick$0(Lnet/minecraft/world/TickRateManager;Lnet/minecraft/util/profiling/ProfilerFiller;Lnet/minecraft/world/entity/Entity;)V",
        at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/TickRateManager;isEntityFrozen(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean tactiweave$regionalEntityFreeze(TickRateManager manager, Entity entity) {
        return manager.isEntityFrozen(entity) || MinecraftCombatRuntime.prepareFormalEntitySimulation(entity);
    }

    @Inject(method = "tickPassenger(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V",
        at = @At("HEAD"), cancellable = true)
    private void tactiweave$regionalPassengerFreeze(Entity vehicle, Entity passenger, CallbackInfo callback) {
        // Let vanilla repair an invalid riding relation before considering a simulation pause.
        if (!passenger.isRemoved() && passenger.getVehicle() == vehicle
            && MinecraftCombatRuntime.prepareFormalEntitySimulation(passenger)) callback.cancel();
    }
}

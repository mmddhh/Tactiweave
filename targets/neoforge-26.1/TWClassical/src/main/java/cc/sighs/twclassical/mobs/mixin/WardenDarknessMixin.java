package cc.sighs.twclassical.mobs.mixin;

import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(Warden.class)
public abstract class WardenDarknessMixin {
    @Redirect(method = "customServerAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/monster/warden/Warden;applyDarknessAround(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/entity/Entity;I)V"))
    private void twclassical$darkness(ServerLevel level, Vec3 position, Entity source, int radius) {
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        if (runtime == null || !runtime.isMember(source.getUUID())) Warden.applyDarknessAround(level, position, source, radius);
    }
}

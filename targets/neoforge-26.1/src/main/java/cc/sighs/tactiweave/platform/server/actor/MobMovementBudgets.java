package cc.sighs.tactiweave.platform.server.actor;

import cc.sighs.tactiweave.domain.mob.ModeMovement;
import cc.sighs.tactiweave.domain.mob.MovementMode;
import cc.sighs.tactiweave.platform.server.character.EncounterContent;
import java.util.Map;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.control.FlyingMoveControl;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.entity.ai.navigation.WallClimberNavigation;
import net.minecraft.world.entity.animal.FlyingAnimal;

public final class MobMovementBudgets {
    private MobMovementBudgets() {}

    public static MovementMode mode(Mob mob) {
        return mode(mob, mob.isInWater());
    }

    public static MovementMode mode(Mob mob, boolean water) {
        if (water) return MovementMode.SWIMMING;
        var port = cc.sighs.tactiweave.platform.server.ai.MovementPorts.find(mob);
        if (port != null && port.port().climbs(mob)) return MovementMode.CLIMBING;
        if (port != null && port.port().flies(mob)) return MovementMode.FLYING;
        if (mob.onClimbable() && mob.getNavigation() instanceof WallClimberNavigation) return MovementMode.CLIMBING;
        if (mob.getNavigation() instanceof FlyingPathNavigation || mob.getMoveControl() instanceof FlyingMoveControl
                || mob instanceof FlyingAnimal flying && flying.isFlying())
            return MovementMode.FLYING;
        return MovementMode.GROUND;
    }

    public static ModeMovement bind(EncounterContent content, Entity entity) {
        if (!(entity instanceof Mob mob)) return null;
        var actor = entity.getUUID();
        var catalog = content.contentFor(actor);
        var definition = catalog.mobs().getOrDefault(content.require(actor).entityType(), catalog.defaults().mob());
        return definition == null ? null : new ModeMovement(definition.speedTicks(), Map.of(), mode(mob), 1);
    }
}

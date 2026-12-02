package cc.sighs.twclassical.mobs.server.ai;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.server.ai.GroundMovementPort;
import cc.sighs.tactiweave.platform.server.ai.MovementPorts;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import java.util.List;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.warden.Warden;

/** Investigate a vibration remembered by Minecraft, with ordinary ground path validation. */
public final class WardenMovement implements MovementPorts.Port {
    private final GroundMovementPort ground = new GroundMovementPort();
    public boolean matches(Mob actor) { return actor instanceof Warden && ground.matches(actor); }
    public ActionIntent opportunity(LiveActorContext actor, StateView state, OperationRecord.Result previous) {
        var warden = (Warden) actor.body();
        var heard = warden.getBrain().getMemory(MemoryModuleType.DISTURBANCE_LOCATION);
        if (previous == null && !warden.isNoAi() && !warden.isPassenger() && heard.isPresent()
                && state.members().get(actor.id()).movementTicks() > 0) {
            var pos = heard.get();
            if (LoadedChunks.contains(actor.level(), pos) && state.region().containsBlock(pos.getX(), pos.getY(), pos.getZ())
                    && !pos.closerThan(warden.blockPosition(), 2))
                return new ActionIntent("dndturn:move", 1, ActionIntent.Capability.MOVE,
                    new ActionIntent.Target(ActionIntent.TargetKind.GROUND, state.region().dimension(), null,
                        MinecraftCoordinates.cell(pos), -1, 0, 0, 0), GrantEvidence.basic());
        }
        return ground.opportunity(actor, state, previous);
    }
    public List<GridCell> plan(LiveActorContext actor, StateView state, ActionIntent intent, GridCell target, Runnable budget) {
        return ground.plan(actor, state, intent, target, budget);
    }
    public MovementPorts.Driver start(Mob actor, GridCell target) { return ground.start(actor, target); }
}

package cc.sighs.tactiweave.platform.server.effect.vanilla;

import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.bus.api.Event;

/** Content callback within an admitted owner turn settlement. */
public final class ParticipantTurnSettled extends Event {
    public final LivingEntity actor;
    public final OperationRecord.Snapshot operation;
    public final StateView encounter;
    public final int ticks;
    ParticipantTurnSettled(LivingEntity actor, OperationRecord.Snapshot operation, StateView encounter, int ticks) {
        this.actor = actor;
        this.operation = operation;
        this.encounter = encounter;
        this.ticks = ticks;
    }
}

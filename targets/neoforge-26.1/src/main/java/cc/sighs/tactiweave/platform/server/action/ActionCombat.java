package cc.sighs.tactiweave.platform.server.action;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.encounter.operation.DamageTrace;

/** Injected combat capability for accepted action execution. */
public interface ActionCombat {
    OperationRecord.Result attackPlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
        java.util.function.Consumer<OperationRecord.Result> complete);
    DamageTrace rangedTrace(LivingEntity actor, UUID target, UUID operation, boolean opening);
}

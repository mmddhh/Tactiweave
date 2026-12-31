package cc.sighs.dndturn.platform.server.action;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.mob.MobAction;

/** Injected combat capability for accepted action execution. */
public interface ActionCombat {
    OperationRecord.Result attackPlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
        java.util.function.Consumer<OperationRecord.Result> complete);
    /** A bounded damage child for a data-driven monster action; no attack roll or native damage bypass. */
    OperationRecord.Result damagePlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
        MobAction action, boolean advantage);
    DamageTrace rangedTrace(LivingEntity actor, UUID target, UUID operation, boolean opening);
}

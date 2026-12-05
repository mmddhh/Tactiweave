package cc.sighs.tactiweave.platform.server.ai;
import cc.sighs.tactiweave.domain.encounter.StateView;

import cc.sighs.tactiweave.domain.ai.AiDecisionContext;
import cc.sighs.tactiweave.domain.encounter.EncounterAuthority;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

public final class AiTestAccess {
    private AiTestAccess() {}
    public static AiDecisionContext capture(LiveActorContext actor, StateView state, OperationRecord.Result previous, EncounterAuthority authority, MobTurnStrategies.Facts facts) {
        return MobTurnStrategies.capture(actor, state, previous, authority, facts);
    }
    public static java.util.function.Supplier<AiDecisionContext> scan(LiveActorContext actor, StateView state,
            EncounterAuthority authority, MobTurnStrategies.Facts facts) {
        return MobTurnStrategies.scan(actor, state, null, authority, facts);
    }
}

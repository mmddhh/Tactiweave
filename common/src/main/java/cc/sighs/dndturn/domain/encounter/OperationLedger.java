package cc.sighs.dndturn.domain.encounter;
import java.util.*;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
/** Owned by one Encounter; writes only occur along authority commits or validated restore. */
final class OperationLedger {
    final Map<UUID, OperationRecord.Result> finalResults = new HashMap<>();
    final Map<UUID, Map<Integer, OperationRecord.Result>> stepResults = new HashMap<>();
    final Map<UUID, OperationRecord.Snapshot> pending = new HashMap<>();
    final Map<UUID, OperationRecord.Snapshot> causes = new HashMap<>();
    final Map<UUID, Integer> childrenByRoot = new HashMap<>();
    final List<OperationRecord.Result> history = new ArrayList<>();

    EncounterAuthority.ChildOutcome summarize(UUID parent, int cursor, OperationRecord.Outcome reported) {
        if (cursor < 0 || cursor > history.size()) throw new IllegalArgumentException("invalid execution cursor");
        float damage = 0;
        var outcome = reported;
        for (int i = cursor; i < history.size(); i++) {
            var result = history.get(i);
            if (!result.terminal() || !parent.equals(result.snapshot().parentId())) continue;
            // Only direct children carry their own subtree's total. Descendants must not be counted twice.
            damage += result.actualDamage();
            if (result.outcome() == OperationRecord.Outcome.UNKNOWN) outcome = OperationRecord.Outcome.UNKNOWN;
            else if (outcome != OperationRecord.Outcome.UNKNOWN
                    && (result.outcome() != OperationRecord.Outcome.COMPLETED || reported != OperationRecord.Outcome.COMPLETED))
                outcome = OperationRecord.Outcome.PARTIAL;
        }
        return new EncounterAuthority.ChildOutcome(outcome, damage);
    }
}

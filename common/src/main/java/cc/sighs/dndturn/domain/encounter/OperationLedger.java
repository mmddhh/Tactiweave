package cc.sighs.dndturn.domain.encounter;

import java.util.*;
import cc.sighs.dndturn.domain.encounter.operation.*;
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

    void register(OperationRecord.Snapshot snapshot) {
        var id = snapshot.operationId();
        if (causes.putIfAbsent(id, snapshot) != null) throw new IllegalStateException("operation already registered");
        pending.put(id, snapshot);
    }

    void recordTerminal(OperationRecord.Result result) {
        register(result.snapshot());
        append(result);
    }

    void append(OperationRecord.Result result) {
        var id = result.snapshot().operationId();
        history.add(result);
        stepResults.computeIfAbsent(id, ignored -> new HashMap<>()).put(result.step(), result);
        if (result.terminal()) {
            pending.remove(id);
            finalResults.put(id, result);
        }
    }

    void restore(EncounterStateSnapshot.EncounterState state) {
        history.addAll(state.history());
        for (OperationRecord.Result result : state.history()) {
            UUID operationId = result.snapshot().operationId();
            if (stepResults.computeIfAbsent(operationId, ignored -> new HashMap<>())
                .putIfAbsent(result.step(), result) != null)
                throw new IllegalArgumentException("duplicate result step snapshot");
            if (result.terminal() && finalResults.putIfAbsent(operationId, result) != null)
                throw new IllegalArgumentException("duplicate terminal result snapshot");
        }
        pending.putAll(state.pending());
        causes.putAll(state.causes());
        for (var entry : pending.entrySet())
            if (!entry.getKey().equals(entry.getValue().operationId())
                || !entry.getValue().equals(causes.get(entry.getKey()))
                || finalResults.containsKey(entry.getKey()))
                throw new IllegalArgumentException("invalid pending operation snapshot");
        for (var entry : causes.entrySet()) {
            var snapshot = entry.getValue();
            if (!entry.getKey().equals(snapshot.operationId()) || rootOf(snapshot) == null)
                throw new IllegalArgumentException("invalid cause tree");
        }
        for (var result : history)
            if (!result.snapshot().equals(causes.get(result.snapshot().operationId())))
                throw new IllegalArgumentException("result snapshot differs from cause");
    }

    static OperationRecord.Result matchingResult(OperationRecord.Result previous,
                                                          OperationRecord.Outcome outcome, String reason,
                                                          int movementTicks, float damage, boolean terminal,
                                                          DamageTrace trace, ExecutionConclusion conclusion, ActionFailure.Details failure) {
        if (previous.outcome() != outcome || !previous.reason().equals(reason)
            || previous.actualMovementTicks() != movementTicks
            || Float.compare(previous.actualDamage(), damage) != 0 || previous.terminal() != terminal
            || !Objects.equals(previous.damageTrace(), trace) || !Objects.equals(previous.conclusion(), conclusion)
            || !previous.failure().equals(failure))
            throw new IllegalStateException("operation step payload conflict");
        return previous;
    }

    List<OperationRecord.Snapshot> pendingChildrenFirst() {
        return pending.values().stream()
            .sorted(Comparator.comparingInt((OperationRecord.Snapshot value) -> childDepth(value)).reversed())
            .toList();
    }

    int childDepth(OperationRecord.Snapshot parent) {
        int depth = 1;
        while (parent.parentId() != null) {
            parent = causes.get(parent.parentId());
            if (parent == null) return Integer.MAX_VALUE;
            if (++depth > 64) throw new IllegalArgumentException("causal cycle or depth");
        }
        return depth;
    }

    UUID rootOf(OperationRecord.Snapshot parent) {
        int depth = 0;
        while (parent.parentId() != null) {
            if (++depth > 64) throw new IllegalArgumentException("causal cycle or depth");
            parent = causes.get(parent.parentId());
            if (parent == null) return null;
        }
        return parent.operationId();
    }
}

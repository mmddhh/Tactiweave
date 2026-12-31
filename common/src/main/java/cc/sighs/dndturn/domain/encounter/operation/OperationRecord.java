package cc.sighs.dndturn.domain.encounter.operation;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.spatial.GridCell;
import java.util.Objects;
import java.util.UUID;

/** Value-only capture and immutable result. No Minecraft object crosses this boundary. */
public final class OperationRecord {
    private OperationRecord() {}

    public enum Kind { START, JOIN, MERGE, MOVE, ATTACK, DASH, DODGE, DISENGAGE, HELP, TURN_START, END_TURN, DAMAGE, ENVIRONMENT, INTERRUPT,
        PLAN, PLACE, BREAK, USE_ITEM, USE_BLOCK, TRIGGERED, NATIVE_EFFECT }
    public enum Outcome {
        ACCEPTED(0), COMPLETED(1), PARTIAL(2), REJECTED(3), INTERRUPTED(4), UNKNOWN(5);
        private final int code;
        Outcome(int code) { this.code = code; }
        public int code() { return code; }
        public static Outcome fromCode(int code) {
            for (Outcome value : values()) if (value.code == code) return value;
            throw new IllegalArgumentException("unknown outcome code: " + code);
        }
    }

    /** Input identity for player plans. A receipt can identify a retry, never authorize execution. */
    public record PlanEvidence(int actorId, int targetId, UUID selection, UUID instance,
                               ActionIntent.Hand hand, ActionIntent.ItemReference item) {
        public PlanEvidence {
            if ((selection == null) != (instance == null) || (selection == null) != (hand == null)
                    || (selection == null) != (item == null))
                throw new IllegalArgumentException("incomplete plan selection");
        }
    }

    public record Snapshot(UUID operationId, UUID parentId, UUID encounterId, UUID owner,
                           UUID source, UUID target, long serverTick, long encounterVersion,
                           GridCell sourceCell, GridCell targetCell, Kind kind, UUID observationEpoch,
                           ActionIntent intent, PlanEvidence evidence) {
        public Snapshot(UUID operationId, UUID parentId, UUID encounterId, UUID owner,
                        UUID source, UUID target, long serverTick, long encounterVersion,
                        GridCell sourceCell, GridCell targetCell, Kind kind, UUID observationEpoch) {
            this(operationId, parentId, encounterId, owner, source, target, serverTick, encounterVersion,
                sourceCell, targetCell, kind, observationEpoch, null, null);
        }
        /** Input without an observation epoch has an explicitly unknown clock; do not compare it with server observations. */
        public Snapshot(UUID operationId, UUID parentId, UUID encounterId, UUID owner,
                        UUID source, UUID target, long serverTick, long encounterVersion,
                        GridCell sourceCell, GridCell targetCell, Kind kind) {
            this(operationId, parentId, encounterId, owner, source, target, serverTick,
                encounterVersion, sourceCell, targetCell, kind, null);
        }
        public Snapshot {
            Objects.requireNonNull(operationId);
            Objects.requireNonNull(encounterId);
            Objects.requireNonNull(owner);
            Objects.requireNonNull(kind);
            if (evidence != null && kind != Kind.PLAN) throw new IllegalArgumentException("unexpected selection evidence");
            if ((kind == Kind.PLAN || kind == Kind.TRIGGERED) != (intent != null) || kind == Kind.PLAN && parentId != null
                    || kind == Kind.TRIGGERED && parentId == null)
                throw new IllegalArgumentException("plan intent boundary");
            if ((kind == Kind.PLAN || kind == Kind.TRIGGERED) && (!owner.equals(source) || !Objects.equals(target, intent.target().entity())
                || intent.target().cell() != null && !intent.target().cell().equals(targetCell)))
                throw new IllegalArgumentException("plan identity does not match intent");
            if (observationEpoch != null && serverTick < 0) throw new IllegalArgumentException("negative observation time");
        }
    }

    public record Result(Snapshot snapshot, int step, Outcome outcome, String reason,
                         int actualMovementTicks, float actualDamage, long publishedVersion, boolean terminal,
                         DamageTrace damageTrace, ExecutionConclusion conclusion, ActionFailure.Details failure) {
        public Result(Snapshot snapshot, int step, Outcome outcome, String reason,
                      int actualMovementTicks, float actualDamage, long publishedVersion, boolean terminal,
                      DamageTrace damageTrace, ExecutionConclusion conclusion) {
            this(snapshot, step, outcome, reason, actualMovementTicks, actualDamage, publishedVersion, terminal,
                damageTrace, conclusion, outcome == Outcome.UNKNOWN ? ActionFailure.Details.UNKNOWN
                    : outcome == Outcome.REJECTED ? ActionFailure.Details.REJECTED : ActionFailure.Details.NONE);
        }
        public Result(Snapshot snapshot, int step, Outcome outcome, String reason,
                      int actualMovementTicks, float actualDamage, long publishedVersion, boolean terminal,
                      DamageTrace damageTrace) {
            this(snapshot, step, outcome, reason, actualMovementTicks, actualDamage, publishedVersion,
                terminal, damageTrace, null);
        }
        public Result(Snapshot snapshot, int step, Outcome outcome, String reason,
                      int actualMovementTicks, float actualDamage, long publishedVersion, boolean terminal) {
            this(snapshot, step, outcome, reason, actualMovementTicks, actualDamage, publishedVersion, terminal, null);
        }

        public Result {
            Objects.requireNonNull(snapshot);
            Objects.requireNonNull(outcome);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(failure);
            if (conclusion != null && (!terminal || snapshot.kind() != Kind.PLAN || conclusion.outcome() != outcome))
                throw new IllegalArgumentException("conclusion requires matching terminal plan");
            if (step < 0 || actualMovementTicks < 0 || !Float.isFinite(actualDamage) || actualDamage < 0) {
                throw new IllegalArgumentException("negative result field");
            }
            if (damageTrace != null && (!snapshot.operationId().equals(damageTrace.operationId())
                || (snapshot.kind() != Kind.ATTACK && snapshot.kind() != Kind.DAMAGE)
                || !Objects.equals(snapshot.target(), damageTrace.targetId())
                || Float.compare(actualDamage, damageTrace.healthLoss()) != 0
                || damageTrace.evidence() != null
                    && !Objects.equals(snapshot.source(), damageTrace.evidence().sourceId())))
                throw new IllegalArgumentException("damage trace does not match attack result");
        }
    }
}

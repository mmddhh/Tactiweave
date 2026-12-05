package cc.sighs.tactiweave.platform.server.action;
import cc.sighs.tactiweave.platform.server.ability.NativeObservations;

import cc.sighs.tactiweave.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.tactiweave.domain.ability.ProcessDefinition;
import cc.sighs.tactiweave.domain.encounter.operation.Intervention;
import cc.sighs.tactiweave.domain.encounter.operation.NativeObservation;
import cc.sighs.tactiweave.domain.encounter.operation.ObservationRegistry;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.encounter.operation.TriggeredExecutionRecord;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.action.TriggeredAbilities;
import java.util.*;

/** Native executor contract. Definitions and discovery belong to separate registries.
 * Hooks run on the server thread. Discovery/validation/reach must have no world side effects.
 * prepare runs after approach/revalidation; start/tick observe vanilla effects before publishing.
 * release must be idempotent, releasing only control acquired by this execution, without firing it.
 */
public interface AbilityExecutor {
    AbilityDefinition definition();
    default String id() { return definition().id(); }
    public record TurnBenefit(boolean grantAction, boolean dodge, boolean disengage, boolean oncePerTurn) {}
    default TurnBenefit turnBenefit() { return null; }
    default String label() { return definition().label(); }
    default ActionIntent.Capability kind() { return definition().kind(); }
    default Set<ActionIntent.TargetKind> targets() { return definition().targets(); }
    public enum Recovery { RECONCILE_WITHOUT_REPLAY }
    default AbilityCheckpoint.ExecutionClock executionClock() { return AbilityCheckpoint.ExecutionClock.AUTHORIZED_EXECUTION_STEP; }
    default Recovery recovery() { return Recovery.RECONCILE_WITHOUT_REPLAY; }
    default Set<ObservationRegistry.Key> requiredObservations() {
        return Set.of(NativeObservations.BODY);
    }
    /** Post-call evidence. Additional direct/indirect outcomes require an adapter's explicit capture. */
    default List<NativeObservation> observeNative(
            LiveActorContext actor, UUID operation, ActionIntent invocation) {
        return List.of(NativeObservations.body(operation, actor.body()));
    }
    default ProcessDefinition processDefinition() {
        return new ProcessDefinition(id(), ProcessDefinition.Clock.AUTHORIZED_EXECUTION_STEP,
                ProcessDefinition.Recovery.RECONCILE_NATIVE, 1000000,
                Set.of(), "native execution; reconcile observations without callback replay");
    }
    /** Inventory evidence is an adapter concern, independent of actor species or ability ID. */
    default Set<Integer> observationSlots(LiveActorContext actor, ActionIntent intent) {
        return intent.source().kind() == GrantEvidence.Kind.EQUIPMENT
            ? Set.of(intent.source().item().slot()) : Set.of();
    }
    /** Exact direct observation scope. Additional effects need their own audited evidence. */
    default List<GridCell> observationFootprint(LiveActorContext actor, ActionIntent intent) {
        return intent.target().kind() == ActionIntent.TargetKind.BLOCK ? List.of(intent.target().cell()) : List.of();
    }
    /** Pure preparation of observation dependencies; never invokes a world action. */
    default List<GridCell> prepareObservation(LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        return observationFootprint(actor, execution.snapshot().intent());
    }
    /** An audited melee driver declares these effects; source kind grants no effect policy. */
    public record MeleeEffects(double baseDamage, boolean knockback, boolean observeZeroDamage, boolean heldItemHooks) {
        public MeleeEffects {
            if (!Double.isFinite(baseDamage) || baseDamage < 0 || baseDamage > Integer.MAX_VALUE)
                throw new IllegalArgumentException("invalid melee damage");
        }
    }
    default MeleeEffects meleeEffects(LiveActorContext actor, boolean configuredKnockback) {
        throw new IllegalStateException("ability has no audited melee driver");
    }
    default void prepare(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {}
    void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution);
    void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution);
    /** Synchronous triggered channel; implementations must explicitly opt in and remain bounded. */
    default void prepareTriggered(LiveActorContext actor, TriggeredExecutionRecord invocation) {
        throw new IllegalStateException("triggered executor unavailable");
    }
    default OperationRecord.Outcome executeTriggered(TriggeredAbilities.Context context) {
        throw new IllegalStateException("triggered executor unavailable");
    }
    default void releaseTriggered(TriggeredAbilities.Context context) {}
    /** Pure decision after a confirmed reaction. The caller still owns the original mutation. */
    default Intervention intervention(TriggeredAbilities.Context context) {
        return Intervention.pass(context.emission().event().causal());
    }
    default void requestCancel(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {}
    default void release(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {}
    default String recoveryReason() { return "behavior execution evidence uncertain; not replayed"; }
}

package cc.sighs.dndturn.platform.server.runtime;

import cc.sighs.dndturn.platform.server.action.ExecutionProcesses;

import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.server.action.ActionAdmission;
import cc.sighs.dndturn.platform.server.action.ActionCombat;
import cc.sighs.dndturn.platform.server.action.ActionEffects;
import cc.sighs.dndturn.platform.server.action.ActionEvidence;
import cc.sighs.dndturn.platform.server.action.TacticalImpact;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.action.TriggeredAbilities;
import cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import cc.sighs.dndturn.platform.server.world.WorldOutcomeHost;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime.*;

final class RuntimeActions {
    private final EncounterRuntime coordinator;

    RuntimeActions(EncounterRuntime owner) { this.coordinator = owner; }

    final TriggeredAbilities.Host triggerHost = new TriggeredAbilities.Host() {
        public ActorStateAuthority actorStates() { return coordinator.actorStates; }
        public ExecutionProcesses processes() { return coordinator.processes; }
        public WorldOutcomeHost worldOutcomes() { return coordinator.runtimeWorld.worldOutcomes; }
        public UUID generation() { return coordinator.generation; }
        public long clock() { return coordinator.cumulativeServerTicks; }
    };

    final ActionAdmission actionAdmission = new ActionAdmission() {
        public void authorizeImpact(ServerPlayer actor, BlockPos pos) { TacticalImpact.authorize(actor, pos, coordinator.engine, coordinator.world::encounterAtBlock); }
        public boolean maySubmitPlan(LiveActorContext actor) { return coordinator.maySubmitPlan(actor); }
        public boolean mayOrganizeInventory(ServerPlayer actor) { return coordinator.mayOrganizeInventory(actor); }
        public void requireAbilityWork(UUID actor, UUID encounter, AbilityWorkBudget.Work work) { coordinator.requireAbilityWork(actor, encounter, work); }
        public void resyncMember(ServerPlayer actor, UUID encounter) { coordinator.resyncMember(actor, encounter); }
    };

    final ActionCombat actionCombat = new ActionCombat() {
        public OperationRecord.Result attackPlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
        java.util.function.Consumer<OperationRecord.Result> complete) { return coordinator.attackPlan(context, target, operation, parent, complete); }
        public OperationRecord.Result damagePlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
        MobAction action, boolean advantage) {
            return coordinator.combat.damagePlan(context, target, operation, parent, action, advantage);
        }
        public DamageTrace rangedTrace(LivingEntity actor, UUID target, UUID operation, boolean opening) { return coordinator.rangedTrace(actor, target, operation, opening); }
    };

    final ActionEffects actionEffects = new ActionEffects() {
        public cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController.ApplicationScope applications(java.util.function.Supplier<cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Snapshot> root, java.util.List<LivingEntity> targets) { return coordinator.vanillaEffects.applications(root,targets); }
        public void drainImmediateTriggers(LiveActorContext actor, UUID encounter, UUID parent) { coordinator.drainImmediateTriggers(actor, encounter, parent); }
        public void joinGeneratedMob(ServerPlayer owner, Mob mob, UUID encounter, UUID summonStep) { coordinator.joinGeneratedMob(owner, mob, encounter, summonStep); }
        public void swing(LivingEntity actor, UUID encounter, UUID operation, net.minecraft.world.InteractionHand hand) { coordinator.entityProjections.swing(actor, encounter, operation, hand); }
    };

    final ActionEvidence actionEvidence = new ActionEvidence() {
        public long planClock() { return coordinator.planClock(); }
        public long executionDeadlineTicks() { return coordinator.config.executionDeadlineTicks(); }
        public void recordAbilityCheckpoint(AbilityCheckpoint evidence) { coordinator.recordAbilityCheckpoint(evidence); }
        public void recordReleaseFailure(UUID operation, String reason) {
            coordinator.persistence.appendAudit(new CombatPersistenceEnvelope.RecoveryAudit(operation, coordinator.generation, coordinator.cumulativeServerTicks, ActionFailure.Code.CONTROL_FAULT, reason));
        }
        public void recordReleaseReconciliation(UUID operation, boolean retired) { coordinator.recordReleaseReconciliation(operation, retired); }
    };
}

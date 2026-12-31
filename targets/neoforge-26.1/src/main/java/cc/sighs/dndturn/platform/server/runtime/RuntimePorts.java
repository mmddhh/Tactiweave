package cc.sighs.dndturn.platform.server.runtime;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.encounter.EncounterLifecycleCoordinator;

import cc.sighs.dndturn.platform.server.action.CombatActionExecution;
import cc.sighs.dndturn.platform.server.world.WorldSimulationCoordinator;
import cc.sighs.dndturn.platform.server.projectile.ProjectileExecutionCoordinator;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator;

import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.projection.PresentationState;
import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController;
import cc.sighs.dndturn.platform.server.control.SimulationPreparation;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.Vec3;

/** Server-local adapters. Each consumer receives only its own host interface. */
record RuntimePorts(EncounterRuntime runtime) implements
        MovementExecutionCoordinator.Host,
        WorldSimulationCoordinator.Host,
        WorldSimulationCoordinator.Projectiles,
        ProjectileExecutionCoordinator.Host,
        LiveActorContext.Facts,
        EncounterLifecycleCoordinator.Host,
        CombatActionExecution.Outcomes,
        CombatActionExecution.Host {
    public boolean supportsMovement(Mob actor) { return cc.sighs.dndturn.platform.server.ai.MovementPorts.find(actor) != null; }

    public cc.sighs.dndturn.platform.server.ai.MovementPorts.Driver startMovement(Mob actor, java.util.List<GridCell> route) {
        return cc.sighs.dndturn.platform.server.ai.MovementPorts.require(actor).port().start(actor, route);
    }

    public long clock() { return runtime.cumulativeServerTicks; }

    public boolean allowsMove(ServerPlayer actor, Vec3 position) { return runtime.actions == null || runtime.actions.allowsMove(actor, position); }

    public void sync(StateView state) { runtime.sync(state); }

    public void syncBodyStateTransitions() { runtime.runtimeProjections.syncBodyStateTransitions(); }

    public void reanchor(UUID encounter) { runtime.lifecycle.reanchor(encounter); }

    public boolean isEntityInsidePausedRegion(Entity entity) { return runtime.world.isEntityInsidePausedRegion(entity); }

    public void movement(Entity actor, PresentationState.Movement value) { runtime.entityProjections.movement(actor, value); }

    public OperationRecord.Snapshot operationSnapshot(UUID operation, UUID parent, UUID encounter, UUID owner,
            UUID source, UUID target, long tick, long version, GridCell from, GridCell to, OperationRecord.Kind kind) {
        return runtime.operationSnapshot(operation, parent, encounter, owner, source, target, tick, version, from, to, kind);
    }

    public boolean prepareBoundary(ServerLevel level) { return runtime.lifecycle.prepareWorldBoundary(level); }

    public boolean blocked(UUID encounter) { return runtime.closing || runtime.persistence.recoveryFailed() || encounter != null && runtime.lifecycle.recovering(encounter); }

    public boolean exitedRegion(Entity entity, UUID encounter) { return runtime.lifecycle.exitedRegion(entity, encounter); }

    public void reconcileMovement(Entity entity) { runtime.movement.reconcileMobMovementStep(entity); }

    public void environmentTurnEnded(UUID encounter) { runtime.vanillaEffects.environmentTurnEnded(encounter); }

    public void stop(UUID encounter) { runtime.lifecycle.stop(encounter); }

    public boolean isProjectileQuarantined(UUID id) { return runtime.projectiles.isProjectileQuarantined(id); }

    public ProjectileOrigin origin(UUID id) { return runtime.projectiles.origin(id); }

    public UUID recordedDomain(UUID id) { return runtime.projectiles.recordedDomain(id); }

    public boolean hasPendingContact(UUID id) { return runtime.projectiles.hasPendingContact(id); }

    public SimulationPreparation validateFlight(net.minecraft.world.entity.Entity entity, UUID domain) {
        return runtime.projectiles.validateFlight(entity, domain);
    }

    public SimulationPreparation prepareArrowSimulation(AbstractArrow arrow) { return runtime.projectiles.prepareArrowSimulation(arrow); }

    public UUID liveProjectileDomain(UUID id) { return runtime.projectiles.liveProjectileDomain(id); }

    public void quarantineProjectile(UUID projectile, UUID encounter, UUID target, String reason) { runtime.projectiles.quarantineProjectile(projectile, encounter, target, reason); }

    public cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController.ApplicationScope applications(java.util.function.Supplier<cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Snapshot> root, java.util.List<LivingEntity> targets) { return runtime.vanillaEffects.applications(root,targets); }

    public cc.sighs.dndturn.platform.server.damage.DamageAttempt damageAttempt() { return runtime.combat; }

    public Map<UUID, EncounterRegion> regions() { return runtime.world.regions(); }

    public boolean knockback(UUID encounter) { return runtime.lifecycle.settingsFor(encounter).tacticalKnockbackEnabled(); }

    public void enterOutcome() { runtime.lifecycle.enterOutcome(); }

    public void exitOutcome() { runtime.lifecycle.exitOutcome(); }

    public void flushOutcome() { runtime.lifecycle.flushWorldOutcome(); }

    public UUID encounterAtBlock(ServerLevel level, BlockPos pos) { return runtime.world.encounterAtBlock(level, pos); }

    public void queueMerge(EncounterAuthority.MergePlan plan) { runtime.lifecycle.queueMerge(plan); }

    public Entity resolve(UUID id) { return runtime.resolve(id); }

    public cc.sighs.dndturn.domain.effect.EffectSnapshot.Vanilla effect(LivingEntity actor, net.minecraft.world.effect.MobEffectInstance effect) { return runtime.vanillaEffects.describe(actor, effect); }

    public boolean hostile(UUID encounter, UUID actor, UUID target) {
        return runtime.engine.isHostile(encounter, actor, target) || runtime.engine.isHostile(encounter, target, actor);
    }

    public cc.sighs.dndturn.domain.actor.ActorStates.State state(UUID actor) { return runtime.actorStates.state(actor); }

    public boolean ownsProjectile(ServerPlayer owner, net.minecraft.world.entity.projectile.Projectile projectile) { return runtime.projectiles.ownsItemProjectile(owner, projectile); }

    public String fault(UUID actor) { return runtime.actorStates.fault(actor); }

    public void requireAbilityWork(UUID actor, UUID encounter, AbilityWorkBudget.Work work) { runtime.requireAbilityWork(actor, encounter, work); }

    public boolean active() { return ServerRuntime.existingEncounter(runtime.server) == runtime; }

    public boolean closing() { return runtime.closing; }

    public void cancelAction(UUID actor, String reason) { if (runtime.actions != null) runtime.actions.cancel(actor, reason); }

    public boolean actionRunning(UUID actor) { return runtime.actions != null && runtime.actions.running(actor); }

    public boolean actionControlFault(UUID actor) { return runtime.actions != null && runtime.actions.controlFault(actor); }

    public void drainImmediateTriggers(LiveActorContext actor, UUID encounter, UUID parent) { runtime.combat.drainImmediateTriggers(actor, encounter, parent); }

    public void persistNow() { runtime.runtimeCheckpoints.persistNow(); }

    public void endTurn(UUID encounter, ServerPlayer player, UUID operation, long version) { runtime.combat.endTurn(encounter, player, operation, version); }

    public int outcomeDepth() { return runtime.lifecycle.outcomeDepth(); }

    public void flushWorldOutcome() { runtime.lifecycle.flushWorldOutcome(); }

    public boolean admitIntruder(UUID attacker, UUID target) { return runtime.lifecycle.admitIntruder(attacker, target); }

    public ActionExecutionCoordinator executions() { return runtime.actions; }

    public void swing(LivingEntity actor, UUID encounter, UUID operation, net.minecraft.world.InteractionHand hand) { runtime.entityProjections.swing(actor, encounter, operation, hand); }
}

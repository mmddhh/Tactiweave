package cc.sighs.dndturn.platform.server.runtime;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.actor.MinecraftSnapshotCapture;
import cc.sighs.dndturn.platform.server.ai.MobTurnStrategies;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime.*;

final class RuntimeDecisions {
    private final EncounterRuntime coordinator;

    RuntimeDecisions(EncounterRuntime owner) { this.coordinator = owner; }

    final MobTurnStrategies.Facts mobDecisionFacts = new MobTurnStrategies.Facts() {
        public cc.sighs.dndturn.domain.mob.MobDefinition definition(UUID encounter, Mob actor) {
            return coordinator.actorStates.content().mob(encounter, actor);
        }
        public MinecraftSnapshotCapture snapshots() { return coordinator.actorStates.snapshots(); }
        public long actorRevision(UUID actor) { return coordinator.actorStates.state(actor).revision(); }
        public UUID continuity(UUID encounter, UUID actor) {
            var member = coordinator.actorStates.content().participant(encounter, actor);
            return member == null ? null : member.continuity();
        }
        public long planClock() { return coordinator.cumulativeServerTicks; }
        public boolean takeAbilityWork(UUID actor, UUID encounter, AbilityWorkBudget.Work work) {
            return coordinator.takeAbilityWork(actor, encounter, work);
        }
    };

    MobTurnStrategies.Facts mobDecisionFacts() { coordinator.requireThread(); return mobDecisionFacts; }

    private final MobTurnStrategies.TurnCommands mobCommands = new MobTurnStrategies.TurnCommands() {
        public boolean recovering(UUID encounter) { return coordinator.lifecycle.recovering(encounter); }
        public boolean runningIn(UUID encounter) { return coordinator.actions().runningIn(encounter); }
        public boolean controlFault(UUID actor) { return coordinator.actions().controlFault(actor); }
        public Entity resolve(UUID actor) { return coordinator.resolve(actor); }
        public UUID mobOperation(UUID actor) { return coordinator.movement.mobOperation(actor); }
        public void observeMobMovement(Mob actor, UUID operation) { coordinator.movement.observeMobPlanMovement(actor, operation); }
        public void endCurrentTurn(UUID encounter, UUID operation, long version) { coordinator.combat.endCurrentTurn(encounter, operation, version); }
        public void submit(LiveActorContext actor, UUID encounter, UUID operation, long version, ActionIntent intent) { coordinator.actions().submit(actor, coordinator.generation, encounter, operation, version, intent, false); }
    };

    void heard(LivingEntity source, net.minecraft.world.phys.Vec3 origin, int radius) {
        UUID id = coordinator.engine.encounterOf(source.getUUID());
        if (id != null && !coordinator.closing && !coordinator.lifecycle.recovering(id)
                && mobDecisions.heard(coordinator.engine.stateView(id), source, origin, radius))
            coordinator.persistence.changed();
    }

    void advanceMobTurns() { mobDecisions.advance(coordinator.server, coordinator.engine, mobCommands); }

    final MobTurnStrategies.Decisions mobDecisions = new MobTurnStrategies.Decisions(mobDecisionFacts);
}

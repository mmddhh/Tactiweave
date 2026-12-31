package cc.sighs.dndturn.platform.server.runtime;

import cc.sighs.dndturn.domain.control.GateDecision;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.control.ControlFacts;
import cc.sighs.dndturn.platform.server.control.OperationAdmissionPolicy;
import cc.sighs.dndturn.platform.server.control.SimulationPolicy;
import cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectHost;
import cc.sighs.dndturn.platform.server.world.CloudOrigins;
import cc.sighs.dndturn.platform.server.world.WorldOutcomeHost;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime.*;

final class RuntimeWorld {
    private final EncounterRuntime coordinator;

    RuntimeWorld(EncounterRuntime owner) { this.coordinator = owner; }

    final WorldOutcomeHost worldOutcomes = new WorldOutcomeHost() {
        public UUID canonicalOutcomeEncounter(UUID encounter) { return coordinator.canonicalOutcomeEncounter(encounter); }
        public void completeWorldOutcome(Runnable completion) { coordinator.completeWorldOutcome(completion); }
    };

    WorldOutcomeHost worldOutcomes() { coordinator.requireThread(); return worldOutcomes; }

    final VanillaEffectHost vanillaEffectHost = new VanillaEffectHost() {
        public cc.sighs.dndturn.domain.actor.ActorStates.State state(UUID actor) { return coordinator.actorStates.state(actor); }
        public cc.sighs.dndturn.domain.actor.ActorStates.State command(LiveActorContext actor, cc.sighs.dndturn.domain.actor.ActorStates.Command command) { return coordinator.actorStates.command(actor, command); }
        public List<cc.sighs.dndturn.domain.encounter.operation.TriggeredExecutionRecord> invocations(UUID actor) { return coordinator.actorStates.invocations(actor); }
        public void invocationStatus(UUID operation, cc.sighs.dndturn.domain.encounter.operation.TriggeredExecutionRecord.Status status, String reason) { coordinator.actorStates.invocationStatus(operation, status, reason); }
        public UUID encounterOf(UUID actor) { return coordinator.engine.encounterOf(actor); }
        public UUID generation() { return coordinator.generation; }
        public long clock() { return coordinator.cumulativeServerTicks; }
        public void completeWorldOutcome(Runnable completion) { coordinator.lifecycle.completeWorldOutcome(completion); }
        public void changed() { coordinator.persistence.changed(); }
    };

    final ControlFacts controlFacts = new ControlFacts() {
        public GateDecision.Evidence controlEvidence(Entity entity) { return coordinator.controlEvidence(entity); }
        public OperationAdmissionPolicy.Facts captureAdmission(LivingEntity actor, boolean rejectRunning) { return coordinator.captureAdmission(actor, rejectRunning); }
        public SimulationPolicy.EntityFacts captureEntitySimulation(Entity entity) { return coordinator.captureEntitySimulation(entity); }
        public boolean cloudSimulationPaused(Entity cloud) { return coordinator.cloudSimulationPaused(cloud); }
        public boolean cloudTargetAllowed(Entity cloud, LivingEntity target) { return coordinator.cloudTargetAllowed(cloud, target); }
    };

    ControlFacts controlFacts() { coordinator.requireThread(); return controlFacts; }

    final CloudOrigins.Evidence cloudEvidence = new CloudOrigins.Evidence() {
        public cc.sighs.dndturn.domain.encounter.operation.TriggeredExecutionRecord invocation(UUID operation) { return coordinator.actorStates.invocation(operation); }
        public UUID canonical(UUID encounter) { return coordinator.engine.canonicalEncounterId(encounter); }
    };

    CloudOrigins.Evidence cloudEvidence() { return cloudEvidence; }
}

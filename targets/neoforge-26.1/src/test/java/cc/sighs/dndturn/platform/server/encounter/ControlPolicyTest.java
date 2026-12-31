package cc.sighs.dndturn.platform.server.encounter;

import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.sighs.dndturn.domain.control.GateDecision;
import cc.sighs.dndturn.platform.server.control.ActorControlPolicy;
import cc.sighs.dndturn.platform.server.control.InputPolicy;
import cc.sighs.dndturn.platform.server.control.SimulationPolicy;
import cc.sighs.dndturn.platform.server.control.WorldOutcomePolicy;
import cc.sighs.dndturn.platform.server.control.EnvironmentProcesses;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Pure policy counterexamples; platform behavior is additionally covered by GameTest. */
final class ControlPolicyTest {
    @Test
    void movementControlDoesNotAuthorizeOtherActions() {
        var evidence = new GateDecision.Evidence(UUID.randomUUID(), UUID.randomUUID(), 7L, UUID.randomUUID(), UUID.randomUUID(), null, 12L);
        var idle = new ActorControlPolicy.Facts(true, false, false, evidence);
        var moving = new ActorControlPolicy.Facts(true, true, false, evidence);
        assertTrue(ActorControlPolicy.autonomousDecision(idle).disposition() == GateDecision.Disposition.HOLD);
        assertTrue(ActorControlPolicy.nativeMovement(idle).disposition() == GateDecision.Disposition.HOLD);
        assertTrue(ActorControlPolicy.nativeMovement(moving).allowed());
        assertTrue(!ActorControlPolicy.autonomousDecision(moving).allowed());
        assertTrue(!ActorControlPolicy.activeUse(moving).allowed());
        assertTrue(SimulationPolicy.entity(new SimulationPolicy.EntityFacts(false, false, false, false)).allowed());
        assertTrue(!ActorControlPolicy.bodyTravel(moving, true).allowed());
        assertTrue(ActorControlPolicy.bodyTravel(idle, true).allowed());
        var input = new InputPolicy.Facts(true, true, true, null, false);
        assertTrue(InputPolicy.movement(input).allowed());
        assertTrue(InputPolicy.gameplay(input).disposition() == GateDecision.Disposition.DENY);
        assertTrue(!InputPolicy.carriedSlot(input).allowed());
    }

    @Test
    void environmentEffectsRespectDomainAndStep() {
        var held = new SimulationPolicy.BlockFacts(true, true);
        assertTrue(!SimulationPolicy.process(EnvironmentProcesses.Policy.ENVIRONMENT, held).allowed());
        assertTrue(SimulationPolicy.process(EnvironmentProcesses.Policy.ENVIRONMENT, new SimulationPolicy.BlockFacts(true, false)).allowed());
        assertTrue(SimulationPolicy.process(EnvironmentProcesses.Policy.DIRECT, held).allowed());
        assertTrue(SimulationPolicy.process(EnvironmentProcesses.Policy.PASS_THROUGH, held).allowed());
        assertTrue(!SimulationPolicy.process(EnvironmentProcesses.Policy.ENVIRONMENT, new SimulationPolicy.BlockFacts(false, false)).allowed());
        assertTrue(!WorldOutcomePolicy.unscopedDamage(new WorldOutcomePolicy.IncomingFacts(true, false)).allowed());
        assertTrue(WorldOutcomePolicy.unscopedDamage(new WorldOutcomePolicy.IncomingFacts(true, true)).allowed());
        for (boolean current : new boolean[]{false,true}) for (boolean paused : new boolean[]{false,true})
            for (boolean same : new boolean[]{false,true}) {
                var impact = new WorldOutcomePolicy.EnvironmentImpact(current,paused,same);
                assertTrue(WorldOutcomePolicy.explosionImpact(impact).allowed() == (current && (!paused || same)));
                assertTrue(WorldOutcomePolicy.explosionDamage(impact).allowed() == (current && same));
            }
        var cloud = new WorldOutcomePolicy.CloudFacts(true,true,true,true,true,false);
        assertTrue(WorldOutcomePolicy.cloudSimulation(cloud).allowed());
        assertTrue(!WorldOutcomePolicy.cloudSimulation(new WorldOutcomePolicy.CloudFacts(true,true,true,true,false,false)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudSimulation(new WorldOutcomePolicy.CloudFacts(true,true,true,true,true,true)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudSimulation(new WorldOutcomePolicy.CloudFacts(false,false,false,false,true,false)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudSimulation(new WorldOutcomePolicy.CloudFacts(true,true,false,false,true,false)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudSimulation(new WorldOutcomePolicy.CloudFacts(true,false,false,true,true,false)).allowed());
        assertTrue(WorldOutcomePolicy.cloudSimulation(new WorldOutcomePolicy.CloudFacts(true,false,false,false,true,false)).allowed());
        assertTrue(WorldOutcomePolicy.cloudTarget(new WorldOutcomePolicy.CloudTargetFacts(true,true,true,true,true)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudTarget(new WorldOutcomePolicy.CloudTargetFacts(true,true,true,false,true)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudTarget(new WorldOutcomePolicy.CloudTargetFacts(true,true,false,true,true)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudTarget(new WorldOutcomePolicy.CloudTargetFacts(false,false,false,false,false)).allowed());
        assertTrue(!WorldOutcomePolicy.cloudTarget(new WorldOutcomePolicy.CloudTargetFacts(true,false,false,false,true)).allowed());
        assertTrue(WorldOutcomePolicy.cloudTarget(new WorldOutcomePolicy.CloudTargetFacts(true,false,false,false,false)).allowed());
    }
}

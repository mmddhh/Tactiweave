package cc.sighs.tactiweave.gametest;
import net.minecraft.world.entity.EntitySpawnReason;
import cc.sighs.tactiweave.platform.server.persistence.CombatRecoveryCandidate;
import cc.sighs.tactiweave.platform.server.ai.MovementPorts;
import cc.sighs.tactiweave.domain.encounter.StateView;

import cc.sighs.tactiweave.application.planning.MovementPlanner;
import cc.sighs.tactiweave.domain.encounter.ConsentWindow;
import cc.sighs.tactiweave.domain.encounter.EncounterAuthority;
import cc.sighs.tactiweave.domain.encounter.EncounterPhase;
import cc.sighs.tactiweave.domain.encounter.EncounterRegion;
import cc.sighs.tactiweave.domain.encounter.StartDisposition;
import cc.sighs.tactiweave.domain.encounter.TurnParticipant;
import cc.sighs.tactiweave.domain.encounter.operation.DamageTrace;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.encounter.time.RoundTime;
import cc.sighs.tactiweave.domain.resolution.CombatRules;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.bootstrap.TactiweaveNeoForge;
import cc.sighs.tactiweave.platform.network.EncounterProtocol;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.platform.spatial.MinecraftCellProbe;
import cc.sighs.tactiweave.platform.server.actor.EffectReactionChecks;
import cc.sighs.tactiweave.platform.server.actor.EffectReactionRestartChecks;
import cc.sighs.tactiweave.platform.server.control.ActorControlPolicy;
import cc.sighs.tactiweave.platform.server.damage.TacticalDamageContext;
import cc.sighs.tactiweave.platform.server.runtime.AuthorityProjection;
import cc.sighs.tactiweave.platform.server.encounter.BodyControlChecks;
import cc.sighs.tactiweave.platform.server.encounter.DiscoveryCursorChecks;
import cc.sighs.tactiweave.platform.server.runtime.EncounterRuntime;
import cc.sighs.tactiweave.platform.server.encounter.EnvironmentBoundaryTimeChecks;
import cc.sighs.tactiweave.platform.server.encounter.EnvironmentCircuitChecks;
import cc.sighs.tactiweave.platform.server.encounter.EnvironmentClassificationChecks;
import cc.sighs.tactiweave.platform.server.encounter.EnvironmentClockChecks;
import cc.sighs.tactiweave.platform.server.encounter.EnvironmentDomainChecks;
import cc.sighs.tactiweave.platform.server.encounter.EnvironmentProcessChecks;
import cc.sighs.tactiweave.platform.server.encounter.EnvironmentTntChecks;
import cc.sighs.tactiweave.platform.server.encounter.MinecraftRegionSampler;
import cc.sighs.tactiweave.platform.server.encounter.ParticipantEffectsChecks;
import cc.sighs.tactiweave.platform.server.encounter.RestartHistoryChecks;
import cc.sighs.tactiweave.platform.server.encounter.RoundTimeChecks;
import cc.sighs.tactiweave.platform.server.encounter.TacticalEffectChecks;
import cc.sighs.tactiweave.platform.server.persistence.CombatPersistenceEnvelope;
import cc.sighs.tactiweave.platform.server.persistence.CombatSavedData;
import cc.sighs.tactiweave.platform.server.persistence.PersistencePolicyChecks;
import cc.sighs.tactiweave.platform.server.persistence.PersistenceTestAccess;
import cc.sighs.tactiweave.platform.server.runtime.MinecraftCombatRuntime;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import cc.sighs.tactiweave.platform.server.world.RegionalScheduledTicks;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlocksAttacks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedStoneOreBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.SavedDataStorage;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Exercises world, connection-driven player, and controller ticks in a real server. */
public final class LocalTimeGameTests {
    public static final DeferredRegister<Consumer<GameTestHelper>> TEST_FUNCTIONS =
        DeferredRegister.create(BuiltInRegistries.TEST_FUNCTION, "dndturn");
    private static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> TACTICAL_EFFECT_STATE =
        TEST_FUNCTIONS.register("tactical_effect_state", () -> TacticalEffectChecks::state);
    private static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> DICE_PEDESTAL =
        TEST_FUNCTIONS.register("dice_pedestal", () -> DicePedestalChecks::run);
    private static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> TACTICAL_EFFECT_REACTIONS =
        TEST_FUNCTIONS.register("tactical_effect_reactions", () -> EffectReactionChecks::run);
    private static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> EFFECT_REACTION_RESTART =
        TEST_FUNCTIONS.register("effect_reaction_restart", () -> EffectReactionRestartChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> CELL_PROBE =
        TEST_FUNCTIONS.register("cell_probe", () -> LocalTimeGameTests::cellProbe);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> REPAIR_VALUES =
        TEST_FUNCTIONS.register("repair_values", () -> RepairGameTests::values);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PRESENTATION_PROTOCOL =
        TEST_FUNCTIONS.register("presentation_protocol", () -> PresentationGameTests::protocol);
    private static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PLAYER_ONLY_START =
        TEST_FUNCTIONS.register("player_only_start", () -> RepairGameTests::playerOnlyStart);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> REGION_SAMPLER =
        TEST_FUNCTIONS.register("region_sampler", () -> LocalTimeGameTests::regionSampler);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENCOUNTER_SERVICE =
        TEST_FUNCTIONS.register("encounter_service", () -> LocalTimeGameTests::encounterService);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> REGIONAL_ENTITY_GATE =
        TEST_FUNCTIONS.register("regional_entity_gate", () -> LocalTimeGameTests::regionalEntityGate);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> TACTICAL_SHIELD_WEAR =
        TEST_FUNCTIONS.register("tactical_shield_wear", () -> LocalTimeGameTests::tacticalShieldWear);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> SCHEDULED_TICK_HOLD =
        TEST_FUNCTIONS.register("scheduled_tick_hold", () -> LocalTimeGameTests::scheduledTickHold);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> VANILLA_AUDIT =
        TEST_FUNCTIONS.register("vanilla_audit", () -> VanillaAudit::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENVIRONMENT_PROCESSES =
        TEST_FUNCTIONS.register("environment_processes", () -> EnvironmentProcessChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENVIRONMENT_CLASSIFICATION =
        TEST_FUNCTIONS.register("environment_classification", () -> EnvironmentClassificationChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENVIRONMENT_TNT =
        TEST_FUNCTIONS.register("environment_tnt", () -> EnvironmentTntChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENVIRONMENT_CLOCK =
        TEST_FUNCTIONS.register("environment_clock", () -> EnvironmentClockChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ROUND_TIME =
        TEST_FUNCTIONS.register("round_time", () -> RoundTimeChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> EFFECT_CLOCK_BUDGET =
        TEST_FUNCTIONS.register("participant_effect_budget", () -> ParticipantEffectsChecks::budgetedClock);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> DARKNESS_CLOCK =
        TEST_FUNCTIONS.register("participant_darkness_clock", () -> ParticipantEffectsChecks::darknessClock);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> VANILLA_EFFECT_REGISTRY =
        TEST_FUNCTIONS.register("vanilla_effect_registry", () -> ParticipantEffectsChecks::registry);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PARTICIPANT_EFFECTS =
        TEST_FUNCTIONS.register("participant_effects", () -> ParticipantEffectsChecks::effects);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PARTICIPANT_FIRE =
        TEST_FUNCTIONS.register("participant_fire", () -> ParticipantEffectsChecks::fire);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> DISCOVERY_CURSOR =
        TEST_FUNCTIONS.register("discovery_cursor", () -> DiscoveryCursorChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENVIRONMENT_BOUNDARY_TIME =
        TEST_FUNCTIONS.register("environment_boundary_time", () -> EnvironmentBoundaryTimeChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENVIRONMENT_DOMAINS =
        TEST_FUNCTIONS.register("environment_domains", () -> EnvironmentDomainChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ENVIRONMENT_CIRCUITS =
        TEST_FUNCTIONS.register("environment_circuits", () -> EnvironmentCircuitChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> RESTART_MOVEMENT =
        TEST_FUNCTIONS.register("restart_movement", () -> cc.sighs.tactiweave.platform.server.encounter.RestartMovementChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> RESTART_HISTORY =
        TEST_FUNCTIONS.register("restart_history", () -> RestartHistoryChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> BODY_CONTROL =
        TEST_FUNCTIONS.register("body_control", () -> BodyControlChecks::run);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PROTOTYPE_ENVIRONMENT_LOOP =
        TEST_FUNCTIONS.register("prototype_environment_loop", () -> LocalTimeGameTests::prototypeEnvironmentLoop);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PROTOTYPE_ZOMBIE_NAVIGATION =
        TEST_FUNCTIONS.register("prototype_zombie_navigation", () -> LocalTimeGameTests::prototypeZombieNavigation);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> MOB_UNKNOWN_REVOKES_LEASE =
        TEST_FUNCTIONS.register("mob_unknown_revokes_lease", () -> LocalTimeGameTests::mobUnknownRevokesLease);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> MOVEMENT_LEASE_EXIT =
        TEST_FUNCTIONS.register("movement_lease_exit", () -> LocalTimeGameTests::movementLeaseExit);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> CANCELED_DEATH =
        TEST_FUNCTIONS.register("canceled_death", () -> LocalTimeGameTests::canceledDeath);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PROTOTYPE_FIVE_ROUNDS =
        TEST_FUNCTIONS.register("prototype_five_rounds", () -> LocalTimeGameTests::prototypeFiveRounds);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> PROTOTYPE_EXIT_RETRY =
        TEST_FUNCTIONS.register("prototype_exit_retry", () -> LocalTimeGameTests::prototypeExitRetry);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> COMPLETED_RETRY_AFTER_LEAVE =
        TEST_FUNCTIONS.register("completed_retry_after_leave", () -> LocalTimeGameTests::completedRetryAfterLeave);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> CANDIDATE_ATTACK_MISS =
        TEST_FUNCTIONS.register("candidate_attack_miss", () -> LocalTimeGameTests::candidateAttackMiss);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> CANDIDATE_TARGET_REVIEW =
        TEST_FUNCTIONS.register("candidate_target_review", () -> LocalTimeGameTests::candidateTargetReview);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> MERGE_WORLD_BOUNDARY =
        TEST_FUNCTIONS.register("merge_world_boundary", () -> LocalTimeGameTests::mergeWorldBoundary);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> MERGE_DISCOVERY_EXPANSION =
        TEST_FUNCTIONS.register("merge_discovery_expansion", () -> LocalTimeGameTests::mergeDiscoveryExpansion);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_FIRST_INGRESS =
        TEST_FUNCTIONS.register("arrow_first_ingress", () -> LocalTimeGameTests::arrowFirstIngress);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_TACTICAL_IMPACT =
        TEST_FUNCTIONS.register("arrow_tactical_impact", () -> LocalTimeGameTests::arrowTacticalImpact);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_CROSS_SESSION =
        TEST_FUNCTIONS.register("arrow_cross_session", () -> LocalTimeGameTests::arrowCrossSession);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_CROSS_SESSION_REVERSE =
        TEST_FUNCTIONS.register("arrow_cross_session_reverse", () -> helper -> arrowCrossSession(helper, true));
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_TRACE_MISS =
        TEST_FUNCTIONS.register("arrow_trace_miss", () -> helper -> arrowTacticalImpact(helper, 1));
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_TRACE_ZERO =
        TEST_FUNCTIONS.register("arrow_trace_zero", () -> helper -> arrowTacticalImpact(helper, 2));
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_TRACE_REJECTED =
        TEST_FUNCTIONS.register("arrow_trace_rejected", () -> helper -> arrowTacticalImpact(helper, 3));
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_TRACE_ABSORBED =
        TEST_FUNCTIONS.register("arrow_trace_absorbed", () -> helper -> arrowTacticalImpact(helper, 4));
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_BLOCK_REJECTION =
        TEST_FUNCTIONS.register("arrow_block_rejection", () -> LocalTimeGameTests::arrowBlockRejection);
    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> COMBAT_SAVE_VALUES =
        TEST_FUNCTIONS.register("combat_save_values", () -> LocalTimeGameTests::combatSaveValues);

    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> CHARACTER_CREATION =
        TEST_FUNCTIONS.register("character_creation",
            () -> cc.sighs.tactiweave.platform.server.character.PlayerCharacterChecks::run);

    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_CROSS_SESSION_MISS =
        TEST_FUNCTIONS.register("arrow_cross_session_miss", () -> helper -> arrowCrossSession(helper, false, true));

    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_PENDING_REMOVAL =
        TEST_FUNCTIONS.register("arrow_pending_removal", () -> helper -> arrowCrossSession(helper, false, false, 1));




    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> ARROW_CROSS_SESSION_PVP =
        TEST_FUNCTIONS.register("arrow_cross_session_pvp", () -> helper -> arrowCrossSession(helper, false, false, 2));

    public static final DeferredHolder<Consumer<GameTestHelper>, Consumer<GameTestHelper>> CONSENT_MULTIPLAYER =
        TEST_FUNCTIONS.register("consent_multiplayer", () -> LocalTimeGameTests::consentMultiplayer);

    private static void consentMultiplayer(GameTestHelper helper) {
        helper.runAtTickTime(5, () -> {
            BlockPos anchor = helper.absolutePos(new BlockPos(16384, 201, 0));
            for (int x = (anchor.getX() - 32) >> 4; x <= (anchor.getX() + 32) >> 4; x++)
                for (int z = (anchor.getZ() - 32) >> 4; z <= (anchor.getZ() + 32) >> 4; z++) {
                    helper.getLevel().getChunk(x, z); helper.getLevel().setChunkForced(x, z, true);
                }
            ServerPlayer first = makeTargetablePlayer(helper);
            ServerPlayer second = makeTargetablePlayer(helper);
            ServerPlayer third = makeTargetablePlayer(helper);
            for (ServerPlayer player : List.of(first, second, third)) {
                player.connection.markClientLoaded(); player.setNoGravity(true);
                player.teleportTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            }
            Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(16386, 201, 0));
            target.setNoAi(true); target.setNoGravity(true);
            EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
            UUID request = UUID.randomUUID();
            service.lifecycle().requestStart(first, request);
            var initial = service.lifecycle().consentView(request);
            helper.assertTrue(initial.members().containsAll(Set.of(first.getUUID(), second.getUUID(), third.getUUID()))
                    && service.encounterOf(first.getUUID()) == null && !service.world().isEntitySimulationPaused(first),
                "consent preflight paused world or lost required participants");
            service.lifecycle().respondToConsent(second, new EncounterProtocol.ConsentReply(service.generation(),
                request, UUID.randomUUID(), second.getUUID(), initial.revision(), true));
            second.teleportTo(anchor.getX() + 80, anchor.getY(), anchor.getZ() + 0.5);
            service.lifecycle().tickConsent();
            helper.assertFalse(service.lifecycle().consentView(request).approvals().contains(second.getUUID()), "departure kept consent");
            second.teleportTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            service.lifecycle().tickConsent();
            var reentered = service.lifecycle().consentView(request);
            helper.assertTrue(reentered.members().contains(second.getUUID()) && !reentered.approvals().contains(second.getUUID()),
                "reentry silently restored consent");
            UUID overlap = UUID.randomUUID();
            service.lifecycle().requestStart(third, overlap);
            var merged = service.lifecycle().consentView(overlap);
            helper.assertTrue(merged.id().equals(service.lifecycle().consentView(request).id())
                    && merged.deadline() == initial.deadline() && service.encounterOf(first.getUUID()) == null,
                "overlapping request extended deadline or started before all consented");
            boolean stale = false;
            try {
                service.lifecycle().respondToConsent(second, new EncounterProtocol.ConsentReply(service.generation(),
                    request, UUID.randomUUID(), second.getUUID(), initial.revision(), true));
            } catch (IllegalStateException expected) { stale = true; }
            helper.assertTrue(stale && service.encounterOf(first.getUUID()) == null, "stale consent created a session");
            var reply = new EncounterProtocol.ConsentReply(service.generation(), request,
                UUID.randomUUID(), second.getUUID(), merged.revision(), true);
            service.lifecycle().respondToConsent(second, reply);
            UUID encounter = service.encounterOf(first.getUUID());
            helper.assertTrue(encounter != null && encounter.equals(service.encounterOf(second.getUUID()))
                    && encounter.equals(service.encounterOf(third.getUUID())), "all consent did not create one shared session");
            var field = service.state(encounter).region();
            helper.assertTrue(field.anchors().size() == 3
                && field.sameContent(service.world().regions().get(encounter))
                && field.version() == service.world().regions().get(encounter).version(),
                "start binding overwrote the first-turn field with the original single-player sample");
            long version = service.state(encounter).version();
            service.lifecycle().respondToConsent(second, reply);
            helper.assertTrue(service.state(encounter).version() == version, "duplicate consent changed the encounter");
            boolean conflict = false;
            try {
                service.lifecycle().respondToConsent(second, new EncounterProtocol.ConsentReply(service.generation(),
                    request, reply.operationId(), second.getUUID(), reply.revision(), false));
            } catch (IllegalStateException expected) { conflict = true; }
            helper.assertTrue(conflict && service.state(encounter).version() == version,
                "conflicting reply rewrote a committed request");
            // Each neutral player exits on their own turn; replay never releases another member.
            Vec3 exitStart = first.position();
            Difficulty exitDifficulty = helper.getLevel().getDifficulty();
            helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
            for (ServerPlayer participant : List.of(first, second, third))
                participant.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            for (int remaining = 3; remaining > 0; remaining--) {
                UUID current = service.state(encounter).current();
                ServerPlayer exiting = List.of(first, second, third).stream()
                    .filter(value -> value.getUUID().equals(current)).findFirst().orElseThrow();
                long beforeExit = service.state(encounter).version();
                UUID exit = UUID.randomUUID();
                service.lifecycle().exitEncounter(exiting, encounter, exit, beforeExit);
                helper.assertTrue(exiting.position().equals(exitStart) && !MinecraftCombatRuntime.isBodyPaused(exiting),
                    "EXIT moved the body or retained control");
                helper.assertTrue(service.encounterOf(exiting.getUUID()) == null,
                    "EXIT retained membership");
                service.lifecycle().exitEncounter(exiting, encounter, exit, beforeExit);
                if (remaining > 1) helper.assertTrue(service.state(encounter).members().size() == remaining - 1,
                    "EXIT replay changed remaining membership");
            }
            target.setTarget(null);
            helper.getLevel().getServer().setDifficulty(exitDifficulty, true);
            UUID disconnect = UUID.randomUUID();
            service.lifecycle().requestStart(first, disconnect);
            service.lifecycle().consentDisconnected(second.getUUID());
            helper.assertTrue(service.lifecycle().consentView(disconnect).status() == ConsentWindow.Status.DISCONNECTED
                    && service.encounterOf(first.getUUID()) == null, "disconnect did not cancel the entire request");
            UUID expiring = UUID.randomUUID();
            service.lifecycle().requestStart(first, expiring);
            helper.runAtTickTime(410, () -> {
                try {
                    helper.assertTrue(service.lifecycle().consentView(expiring).status() == ConsentWindow.Status.EXPIRED,
                        "server did not expire consent after 400 actual ticks");
                    boolean expired = false;
                    try {
                        service.lifecycle().respondToConsent(second, new EncounterProtocol.ConsentReply(service.generation(),
                            expiring, UUID.randomUUID(), second.getUUID(), service.lifecycle().consentView(expiring).revision(), true));
                    } catch (IllegalStateException expected) { expired = true; }
                    helper.assertTrue(expired && service.encounterOf(first.getUUID()) == null, "late consent created a session");
                    helper.succeed();
                } finally {
                    for (ServerPlayer player : List.of(first, second, third)) {
                        UUID id = service.encounterOf(player.getUUID()); if (id != null) service.lifecycle().stop(id);
                    }
                    for (int x = (anchor.getX() - 32) >> 4; x <= (anchor.getX() + 32) >> 4; x++)
                        for (int z = (anchor.getZ() - 32) >> 4; z <= (anchor.getZ() + 32) >> 4; z++)
                            helper.getLevel().setChunkForced(x, z, false);
                }
            });
        });
    }

    /** Normal consent fixture; no special scheduling set or execution permission. */
    private static ServerPlayer makeTargetablePlayer(GameTestHelper helper) {
        return TestPlayers.survival(helper);
    }

    private static StateView startEncounter(GameTestHelper helper, ServerPlayer player) {
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        UUID request = UUID.randomUUID();
        var created = service.lifecycle().requestStart(player, request);
        if (created.status() == StartDisposition.STARTED) return created.state();
        if (created.status() != StartDisposition.WAITING)
            throw new IllegalStateException(created.reason());
        var window = service.lifecycle().consentView(request);
        for (UUID id : window.members()) if (!window.approvals().contains(id)) {
            var member = helper.getLevel().getServer().getPlayerList().getPlayer(id);
            service.lifecycle().respondToConsent(member, new EncounterProtocol.ConsentReply(
                service.generation(), request, UUID.randomUUID(), id, service.lifecycle().consentView(request).revision(), true));
        }
        UUID encounter = service.encounterOf(player.getUUID());
        if (encounter == null) throw new IllegalStateException("normal consent did not create a session: " + service.lifecycle().consentView(request));
        return service.state(encounter);
    }



    private LocalTimeGameTests() {}

    private static void combatSaveValues(GameTestHelper helper) {
        EncounterAuthority engine = new EncounterAuthority(new Random(3), 28, 20);
        UUID member = UUID.randomUUID(), encounter = UUID.randomUUID();
        engine.beginCandidate(encounter,
            EncounterRegion.generate("minecraft:overworld", new EncounterRegion.Discovery(0, 0, 0, 4, 4, 4),
                List.of(new EncounterRegion.Anchor(member, new EncounterRegion.Point(2, 2, 2))), 2, 1), Set.of(member));
        UUID departing = UUID.randomUUID(), late = UUID.randomUUID(), emptyOrder = UUID.randomUUID();
        engine.beginCandidate(emptyOrder,
            EncounterRegion.generate("minecraft:overworld", new EncounterRegion.Discovery(20, 0, 0, 24, 4, 4),
                List.of(new EncounterRegion.Anchor(departing, new EncounterRegion.Point(22, 2, 2))), 2, 1), Set.of(departing));
        engine.join(emptyOrder, late);
        engine.leave(emptyOrder, departing);
        CombatSavedData saved = PersistenceTestAccess.saved();
        saved.update(new CombatPersistenceEnvelope(engine.exportSnapshot(), 24100, 1, java.util.Map.of(encounter, 1L),
            java.util.Map.of(encounter, new CombatPersistenceEnvelope.CapturedSettings(16, 8, 8, 16, 64, false, 16)),
            java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.List.of(),
            java.util.Map.of(member, new CombatPersistenceEnvelope.StartReceipt(member, encounter)),
            java.util.Map.of(departing, new CombatPersistenceEnvelope.ExitReceipt(departing, emptyOrder, 2)), java.util.List.of(), java.util.Map.of(), java.util.List.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of()));
        var read = saved.envelope();
        PersistencePolicyChecks.verify(helper, saved);
        helper.assertTrue(read != null && read.cumulativeServerTicks() == 24100
                && read.capturedSettings().get(encounter).regionRadius() == 8
                && !read.capturedSettings().get(encounter).tacticalKnockbackEnabled(),
            "saved clock or captured encounter settings failed to decode");
        var restored = EncounterAuthority.restoreSnapshot(read.rules(), new Random(4));
        helper.assertTrue(restored.encounterOf(member).equals(encounter)
                && restored.stateView(encounter).members().get(member).movementTicks() == 28,
            "SavedData JSON lost membership or movement resources");
        var server = helper.getLevel().getServer();
        Path folder = server.getWorldPath(LevelResource.ROOT).resolve("dndturn-gametest-save");
        try (SavedDataStorage writer = new SavedDataStorage(helper.getLevel(), folder,
            server.getFixerUpper(), server.registryAccess())) {
            writer.set(CombatSavedData.TYPE, saved);
            writer.saveAndJoin();
        }
        try (SavedDataStorage reader = new SavedDataStorage(helper.getLevel(), folder,
            server.getFixerUpper(), server.registryAccess())) {
            CombatSavedData disk = reader.get(CombatSavedData.TYPE);
            helper.assertTrue(disk != null && disk.envelope() != null
                    && disk.envelope().cumulativeServerTicks() == 24100
                    && EncounterAuthority.restoreSnapshot(disk.envelope().rules(), new Random(5))
                        .encounterOf(member).equals(encounter),
                "SavedData disk round trip lost the captured combat values");
            var resumed = EncounterAuthority.restoreSnapshot(disk.envelope().rules(), new Random(6));
            helper.assertTrue(resumed.stateView(emptyOrder).phase() == EncounterPhase.ENVIRONMENT
                    && resumed.view(emptyOrder).order().equals(List.of(TurnParticipant.environment(emptyOrder).id()))
                    && resumed.view(emptyOrder).current().equals(TurnParticipant.environment(emptyOrder).id()),
                "legal environment empty order was not preserved on disk");
            for (int i = 0; i < 20; i++) {
                UUID step = UUID.randomUUID();
                resumed.authorizeEnvironmentStep(emptyOrder, step);
                resumed.commitEnvironmentStep(emptyOrder, step);
            }
            helper.assertTrue(late.equals(resumed.view(emptyOrder).current()),
                "restored late member did not become eligible next round");
        }
        helper.succeed();
    }

    private static void arrowCrossSession(GameTestHelper helper) {
        arrowCrossSession(helper, false);
    }

    private static void arrowCrossSession(GameTestHelper helper, boolean reverse) {
        arrowCrossSession(helper, reverse, false);
    }

    private static void arrowCrossSession(GameTestHelper helper, boolean reverse, boolean miss) {
        arrowCrossSession(helper, reverse, miss, 0);
    }

    private static void arrowCrossSession(GameTestHelper helper, boolean reverse, boolean miss, int special) {
        boolean removePending = special == 1;
        boolean pvp = special == 2;
        // Up to nine concurrent arrow cases, two domains each, can share the level's
        // one-step-per-tick environment scheduler. A causal merge may need the next
        // environment window: 2 * 9 * 2 * 30 ticks, plus loading/turn-driver margin.
        // This is a fixture deadline; no projectile lifetime or production budget changes.
        int settlementDeadline = 1200;
        int arenaX = pvp ? 12288 : removePending ? 10240 : miss ? 8192 : reverse ? 6144 : 3072;
        int sourceX = reverse ? 96 : 0;
        int destinationX = reverse ? 0 : 96;
        BlockPos anchor = helper.absolutePos(new BlockPos(arenaX, 141, 1));
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        ServerPlayer first = TestPlayers.survival(helper);
        ServerPlayer second = TestPlayers.survival(helper);
        first.connection.markClientLoaded();
        second.connection.markClientLoaded();
        for (var observer : List.of(first, second)) {
            observer.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(1000);
            observer.setHealth(observer.getMaxHealth());
        }
        first.setNoGravity(true);
        second.setNoGravity(true);
        first.teleportTo(anchor.getX() + sourceX + 0.5, anchor.getY(), anchor.getZ() + 2.5);
        second.teleportTo(anchor.getX() + destinationX + 0.5, anchor.getY(), anchor.getZ() + 2.5);
        for (int x = (anchor.getX() - 48) >> 4; x <= (anchor.getX() + 144) >> 4; x++)
            for (int z = (anchor.getZ() - 48) >> 4; z <= (anchor.getZ() + 48) >> 4; z++) {
                helper.getLevel().getChunk(x, z);
                helper.getLevel().setChunkForced(x, z, true);
            }
        // Mob.aiStep still burns undead with NoAI. Keep the collision/health fixture out of
        // sunlight without adding armor, immunity, or intercepting the damage under test.
        for (BlockPos shelter : List.of(anchor.offset(sourceX + 1, 3, 3), anchor.offset(destinationX + 1, 3, 0)))
            for (BlockPos roof : BlockPos.betweenClosed(shelter.offset(-1, 0, -1), shelter.offset(1, 0, 1)))
                helper.getLevel().setBlockAndUpdate(roof, Blocks.OBSIDIAN.defaultBlockState());
        Zombie shooterNeighbor = helper.spawn(EntityType.ZOMBIE, new BlockPos(arenaX + sourceX + 1, 141, 4));
        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(arenaX + destinationX + 1, 141, 1));
        shooterNeighbor.setNoAi(true);
        shooterNeighbor.setNoGravity(true);
        target.setNoAi(true);
        target.setNoGravity(true);
        Arrow[] fired = new Arrow[1];
        java.util.function.Consumer<net.neoforged.neoforge.event.entity.ProjectileImpactEvent> removalProbe = event -> {
            if (!removePending || event.getProjectile() != fired[0]) return;
            service.persistIfChanged();
            var saved = helper.getLevel().getServer().getDataStorage().computeIfAbsent(CombatSavedData.TYPE).envelope();
            if (saved.pendingProjectileAttacks().containsKey(fired[0].getUUID())) {
                helper.assertFalse(service.encounterOf(first.getUUID()).equals(service.encounterOf(second.getUUID())),
                    "removal probe must execute before AB merge");
                fired[0].discard();
            }
        };
        if (removePending) net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
            net.neoforged.bus.api.EventPriority.LOWEST, true, removalProbe);
        // Register the whole driver before execution: mutating GameTestInfo's task hash map
        // with a large batch inside a running task can invalidate its iterator.
        for (int tick = 8; tick <= settlementDeadline - 5; tick += 3) helper.runAtTickTime(tick, () -> {
            UUID firstId = service.encounterOf(first.getUUID());
            UUID secondId = service.encounterOf(second.getUUID());
            if (firstId == null || secondId == null) return;
            if (pvp && fired[0] != null && fired[0].isRemoved()) {
                try {
                    helper.assertFalse(firstId.equals(secondId), "forbidden PvP merged the sessions");
                    helper.assertTrue(second.getHealth() == second.getMaxHealth(), "forbidden arrow harmed the player");
                    var rejected = service.lifecycle().results(firstId, 0, 200).results().stream()
                        .filter(r -> r.snapshot().source().equals(fired[0].getUUID())
                            && second.getUUID().equals(r.snapshot().target())
                            && r.outcome() == OperationRecord.Outcome.REJECTED && r.terminal()).toList();
                    helper.assertTrue(rejected.size() == 1, "PvP did not publish one explicit rejection");
                    helper.succeed();
                } finally {
                    service.lifecycle().stop(firstId); service.lifecycle().stop(secondId);
                    for (int x = (anchor.getX() - 48) >> 4; x <= (anchor.getX() + 144) >> 4; x++)
                        for (int z = (anchor.getZ() - 48) >> 4; z <= (anchor.getZ() + 48) >> 4; z++)
                            helper.getLevel().setChunkForced(x, z, false);
                }
                return;
            }
            if (removePending && fired[0] != null && fired[0].isRemoved()) {
                try {
                    var unknown = service.lifecycle().results(secondId, 0, 200).results().stream()
                        .filter(r -> r.snapshot().source().equals(fired[0].getUUID())
                            && r.outcome() == OperationRecord.Outcome.UNKNOWN).toList();
                    helper.assertTrue(unknown.size() == 1 && unknown.getFirst().terminal(),
                        "pending AB removal lost its unique UNKNOWN result: " + unknown);
                    service.projectiles().noteArrowLeave(fired[0]);
                    helper.assertTrue(service.lifecycle().results(secondId, 0, 200).results().stream()
                            .filter(r -> r.snapshot().source().equals(fired[0].getUUID())).count() == 1,
                        "duplicate removal published another collision result");
                    service.persistIfChanged();
                    var saved = helper.getLevel().getServer().getDataStorage().computeIfAbsent(CombatSavedData.TYPE).envelope();
                    helper.assertTrue(saved.projectileOrigins().containsKey(fired[0].getUUID())
                            && !saved.projectileDomains().containsKey(fired[0].getUUID())
                            && !saved.pendingProjectileAttacks().containsKey(fired[0].getUUID()),
                        "removal lost history or retained simulation/pending ownership");
                    helper.succeed();
                } finally {
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(removalProbe);
                    service.lifecycle().stop(firstId);
                    if (!firstId.equals(secondId)) service.lifecycle().stop(secondId);
                    for (int x = (anchor.getX() - 48) >> 4; x <= (anchor.getX() + 144) >> 4; x++)
                        for (int z = (anchor.getZ() - 48) >> 4; z <= (anchor.getZ() + 48) >> 4; z++)
                            helper.getLevel().setChunkForced(x, z, false);
                }
                return;
            }
            if (firstId.equals(secondId)) {
                var attacks = service.lifecycle().results(firstId, 0, 200).results().stream()
                    .filter(r -> r.snapshot().kind() == OperationRecord.Kind.ATTACK
                        && fired[0] != null && fired[0].getUUID().equals(r.snapshot().source())).toList();
                if (!attacks.isEmpty()) {
                    try {
                        helper.assertTrue(attacks.size() == 1 && attacks.getFirst().damageTrace() != null
                                && (miss ? !attacks.getFirst().damageTrace().hit() && attacks.getFirst().damageTrace().healthLoss() == 0
                                    : attacks.getFirst().damageTrace().healthLoss() > 0),
                            "AB arrow did not settle exactly once with observed damage: " + attacks);
                        helper.succeed();
                    } finally {
                        service.lifecycle().stop(firstId);
                        for (int x = (anchor.getX() - 48) >> 4; x <= (anchor.getX() + 144) >> 4; x++)
                            for (int z = (anchor.getZ() - 48) >> 4; z <= (anchor.getZ() + 48) >> 4; z++)
                                helper.getLevel().setChunkForced(x, z, false);
                    }
                    return;
                }
            }
            for (UUID id : new java.util.HashSet<>(List.of(firstId, secondId))) {
                var state = service.state(id);
                for (int turns = 0; turns < 5 && state.phase() != EncounterPhase.ENVIRONMENT; turns++) {
                    if (state.current() == null || service.actions().running(state.current())) break;
                    service.combat().endCurrentTurn(id, UUID.randomUUID(), state.version());
                    state = service.state(id);
                }
            }
        });
        helper.startSequence().thenWaitUntil(() -> {
            for (int x = (anchor.getX() - 48) >> 4; x <= (anchor.getX() + 144) >> 4; x++)
                for (int z = (anchor.getZ() - 48) >> 4; z <= (anchor.getZ() + 48) >> 4; z++) {
                    long chunk = new net.minecraft.world.level.ChunkPos(x, z).pack();
                    helper.assertTrue(helper.getLevel().shouldTickBlocksAt(chunk)
                        && helper.getLevel().areEntitiesLoaded(chunk), "cross-session collision arena not ticking yet");
                }
        }).thenExecute(() -> {
            first.teleportTo(anchor.getX() + sourceX + 0.5, anchor.getY(), anchor.getZ() + 2.5);
            second.teleportTo(anchor.getX() + destinationX + 0.5, anchor.getY(), anchor.getZ() + 2.5);
            shooterNeighbor.setTarget(first);
            target.setTarget(second);
            var a = startEncounter(helper, first);
            StateView b;
            try {
                b = startEncounter(helper, second);
            } catch (RuntimeException failure) {
                service.lifecycle().stop(a.id());
                throw failure;
            }
            helper.assertFalse(a.region().overlaps(b.region()), "AB fixture regions must be disjoint");
            helper.assertTrue(b.members().containsKey(target.getUUID()) && helper.getLevel().getEntitiesOfClass(Zombie.class,
                target.getBoundingBox().inflate(1)).contains(target), "arrow target not in native collision lookup");
            helper.assertFalse(helper.getLevel().canSeeSky(BlockPos.containing(target.getX(), target.getEyeY(), target.getZ())),
                "arrow target shelter does not block sunlight");
            Random hit = new Random() {
                @Override public int nextInt(int bound) { return miss ? 0 : bound - 1; }
            };
            service.useAttackRandomForGameTest(a.id(), hit);
            service.useAttackRandomForGameTest(b.id(), hit);
            Arrow arrow = new Arrow(helper.getLevel(), anchor.getX() + sourceX + 0.5, anchor.getY() + 1,
                anchor.getZ() + (pvp ? 2.5 : 0.5), new ItemStack(Items.ARROW), null);
            fired[0] = arrow;
            arrow.setOwner(first);
            arrow.setNoGravity(true);
            arrow.setDeltaMovement(reverse ? -26 : 26, 0, 0);
            helper.getLevel().addFreshEntity(arrow);
            float health = target.getHealth();
            for (UUID id : List.of(a.id(), b.id())) {
                for (int turns = 0; turns < 4 && service.state(id).phase() != EncounterPhase.ENVIRONMENT; turns++)
                    service.combat().endCurrentTurn(id, UUID.randomUUID(), service.state(id).version());
            }
            helper.runAtTickTime(settlementDeadline, () -> {
                net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(removalProbe);
                UUID primary = service.encounterOf(first.getUUID());
                try {
                    helper.assertFalse(removePending || pvp, "arrow never reached pending removal/PvP rejection probe");
                    helper.assertTrue(primary != null && service.encounterOf(second.getUUID()) != null,
                        "cross-session encounter lost its observer: source=" + primary + " destination=" + service.encounterOf(second.getUUID())
                        + " sourceHealth=" + first.getHealth() + " destinationHealth=" + second.getHealth()
                        + " sourcePosition=" + first.position() + " destinationPosition=" + second.position());
                    if (!primary.equals(service.encounterOf(second.getUUID()))) {
                        service.persistIfChanged();
                        var evidence = helper.getLevel().getServer().getDataStorage().computeIfAbsent(CombatSavedData.TYPE).envelope();
                        System.out.println("TACTIWEAVE_ARROW_MERGE_TIMEOUT arrow=" + arrow.getUUID()
                            + " pending=" + evidence.pendingProjectileAttacks().get(arrow.getUUID())
                            + " domain=" + evidence.projectileDomains().get(arrow.getUUID())
                            + " quarantine=" + evidence.quarantinedProjectiles().get(arrow.getUUID())
                            + " plans=" + evidence.pendingMerges().stream().filter(plan -> plan.encounters().contains(primary)).toList()
                            + " sourceState=" + service.state(primary).phase() + ":" + service.state(primary).round()
                            + " targetState=" + service.state(service.encounterOf(second.getUUID())).phase()
                            + ":" + service.state(service.encounterOf(second.getUUID())).round());
                    }
                    helper.assertTrue(primary.equals(service.encounterOf(second.getUUID())),
                        "A arrow did not causally merge B: ticks=" + arrow.tickCount
                            + " removed=" + arrow.isRemoved() + " position=" + arrow.position()
                            + " target=" + target.getBoundingBox() + " alive=" + target.isAlive()
                            + " nativeLookup=" + helper.getLevel().getEntitiesOfClass(Zombie.class, target.getBoundingBox().inflate(1)).contains(target)
                            + " stateA=" + service.state(primary)
                            + " A=" + service.lifecycle().results(primary, 0, 200).results()
                            + " B=" + service.lifecycle().results(service.encounterOf(second.getUUID()), 0, 200).results());
                    var attacks = service.lifecycle().results(primary, 0, 200).results().stream()
                        .filter(r -> r.snapshot().kind() == OperationRecord.Kind.ATTACK
                            && arrow.getUUID().equals(r.snapshot().source())).toList();
                    helper.assertTrue(attacks.size() == 1 && attacks.getFirst().damageTrace() != null
                            && (miss ? target.getHealth() == health : target.getHealth() < health),
                        "cross-session arrow did not settle exactly once with damage evidence: " + attacks
                            + " initialHealth=" + health + " health=" + target.getHealth() + " fireTicks=" + target.getRemainingFireTicks());
                    helper.succeed();
                } finally {
                    if (primary != null) service.lifecycle().stop(primary);
                    UUID remaining = service.encounterOf(second.getUUID());
                    if (remaining != null) service.lifecycle().stop(remaining);
                    for (int x = (anchor.getX() - 48) >> 4; x <= (anchor.getX() + 144) >> 4; x++)
                        for (int z = (anchor.getZ() - 48) >> 4; z <= (anchor.getZ() + 48) >> 4; z++)
                            helper.getLevel().setChunkForced(x, z, false);
                }
            });
        });
    }

    private static void arrowTacticalImpact(GameTestHelper helper) {
        arrowTacticalImpact(helper, 0);
    }

    private static void arrowTacticalImpact(GameTestHelper helper, int scenario) {
        helper.runAtTickTime(5, () -> {
            int arenaX = 260000 + scenario * 1024;
            int arenaY = 121;
            ServerPlayer player = TestPlayers.survival(helper);
            player.connection.markClientLoaded();
            BlockPos anchor = helper.absolutePos(new BlockPos(arenaX + 1, arenaY, 1));
            player.teleportTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            for (int x = (anchor.getX() - 32) >> 4; x <= (anchor.getX() + 32) >> 4; x++)
                for (int z = (anchor.getZ() - 32) >> 4; z <= (anchor.getZ() + 32) >> 4; z++) {
                    helper.getLevel().getChunk(x, z);
                    helper.getLevel().setChunkForced(x, z, true);
                }
            // Forced tickets become entity/block ticking asynchronously; elapsed test ticks
            // alone do not prove that an off-structure arena is ready for collision.
            helper.startSequence().thenWaitUntil(() -> {
                for (int x = (anchor.getX() - 32) >> 4; x <= (anchor.getX() + 32) >> 4; x++)
                    for (int z = (anchor.getZ() - 32) >> 4; z <= (anchor.getZ() + 32) >> 4; z++) {
                        long chunk = new net.minecraft.world.level.ChunkPos(x, z).pack();
                        helper.assertTrue(helper.getLevel().shouldTickBlocksAt(chunk)
                            && helper.getLevel().areEntitiesLoaded(chunk), "arrow arena not ticking yet");
                    }
            }).thenExecute(() -> {
            for (int x = arenaX + 1; x <= arenaX + 2; x++)
                helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY - 1, 1)),
                    Blocks.STONE.defaultBlockState());
            Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(arenaX + 2, arenaY, 1));
            target.setNoGravity(true);
            target.setNoAi(true);
            target.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,new ItemStack(Items.IRON_CHESTPLATE));
            target.setTarget(player);
            for (BlockPos roof : BlockPos.betweenClosed(target.blockPosition().offset(-1,3,-1), target.blockPosition().offset(1,3,1)))
                helper.getLevel().setBlockAndUpdate(roof, Blocks.OBSIDIAN.defaultBlockState());
            if (scenario == 2) target.getAttribute(Attributes.ARMOR_TOUGHNESS).setBaseValue(64);
            if (scenario == 3) target.setInvulnerable(true);
            if (scenario == 4) {
                target.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(10);
                target.setAbsorptionAmount(10);
            }
            player.teleportTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
            StateView created = startEncounter(helper, player);
            service.useAttackRandomForGameTest(created.id(), new Random() {
                @Override public int nextInt(int bound) { return scenario == 1 ? 0 : bound - 1; }
            });
            Arrow arrow = new Arrow(helper.getLevel(), anchor.getX() + 13, anchor.getY() + 1,
                anchor.getZ() + 0.5, new ItemStack(Items.ARROW), null);
            var stationaryShooter = scenario == 1
                    ? helper.spawn(EntityType.SHULKER, new BlockPos(arenaX + 8, arenaY, 4)) : null;
            if (stationaryShooter != null) {
                stationaryShooter.setNoAi(true);
                arrow.setOwner(stationaryShooter);
                helper.assertTrue(service.encounterOf(stationaryShooter.getUUID()) == null, "projectile owner already admitted");
            }
            arrow.setNoGravity(true);
            arrow.setDeltaMovement(-14, 0, 0);
            helper.getLevel().addFreshEntity(arrow);
            for (int i = 0; i < 3 && service.state(created.id()).phase() != EncounterPhase.ENVIRONMENT; i++) {
                var state = service.state(created.id());
                service.combat().endCurrentTurn(created.id(), UUID.randomUUID(), state.version());
            }
            helper.assertTrue(service.state(created.id()).phase() == EncounterPhase.ENVIRONMENT,
                "arrow test did not reach environment phase");
            float healthBefore = target.getHealth();
            helper.startSequence().thenWaitUntil(() -> helper.assertTrue(
                service.lifecycle().results(created.id(), 0, 100).results().stream().anyMatch(result ->
                    result.snapshot().kind() == OperationRecord.Kind.ATTACK
                        && result.snapshot().source().equals(arrow.getUUID())), "waiting for scheduled arrow collision: arrow=" + arrow.position() + " removed=" + arrow.isRemoved() + " target=" + target.position() + " member=" + service.encounterOf(target.getUUID()) + " results=" + service.lifecycle().results(created.id(),0,100).results()))
                .thenExecute(() -> {
                try {
                    var attacks = service.lifecycle().results(created.id(), 0, 100).results().stream()
                        .filter(result -> result.snapshot().kind() == OperationRecord.Kind.ATTACK
                            && result.snapshot().source().equals(arrow.getUUID())).toList();
                    helper.assertTrue(attacks.size() == 1 && attacks.getFirst().terminal(),
                        "arrow collision did not publish exactly one terminal causal attack: " + attacks
                            + "; arrow=" + arrow.position() + ", removed=" + arrow.isRemoved()
                            + ", target=" + target.getBoundingBox() + ", phase=" + service.state(created.id()).phase()
                            + ", results=" + service.lifecycle().results(created.id(), 0, 100).results());
                    helper.assertTrue(scenario == 0 ? target.getHealth() < healthBefore
                            : target.getHealth() == healthBefore,
                        "arrow health observation did not match the scenario " + scenario);
                    if (stationaryShooter != null) {
                        var member = service.state(created.id()).members().get(stationaryShooter.getUUID());
                        helper.assertTrue(member != null && member.movementTicks() == 0,
                            "arrow admission lost the shulker's zero movement allowance");
                    }
                    var trace = attacks.getFirst().damageTrace();
                    helper.assertTrue(trace != null && trace.evidence() != null
                            && trace.evidence().sourceId().equals(arrow.getUUID())
                            && trace.healthLoss() == healthBefore - target.getHealth(),
                        "arrow result lost structured source or observed health evidence");
                    var expectedStage = switch (scenario) {
                        case 1 -> DamageTrace.Stage.MISS;
                        case 2 -> DamageTrace.Stage.ZERO_DAMAGE;
                        case 3 -> DamageTrace.Stage.VANILLA_REJECTED;
                        default -> DamageTrace.Stage.VANILLA_ACCEPTED;
                    };
                    helper.assertTrue(trace.evidence().stage() == expectedStage,
                        "arrow trace stage mismatch: " + trace);
                    var channel = (io.netty.channel.embedded.EmbeddedChannel) player.connection.getConnection().channel();
                    channel.runPendingTasks();
                    channel.flushOutbound();
                    var feedback = new java.util.ArrayList<cc.sighs.tactiweave.platform.network.AttackFeedback>();
                    Object packet;
                    while ((packet = channel.readOutbound()) != null) {
                        if (packet instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket custom
                            && custom.payload() instanceof cc.sighs.tactiweave.platform.network.AttackFeedback label
                            && label.target().equals(target.getUUID())) feedback.add(label);
                        io.netty.util.ReferenceCountUtil.release(packet);
                    }
                    var expected = scenario == 1 || scenario == 2
                        ? java.util.List.of(new cc.sighs.tactiweave.platform.network.AttackFeedback(target.getId(), target.getUUID(), scenario == 1))
                        : java.util.List.of();
                    helper.assertTrue(feedback.equals(expected), "arrow feedback mismatch: " + feedback);
                    if (scenario == 0 || scenario == 3 || scenario == 4) {
                        helper.assertTrue(trace.evidence().application() != null && attacks.getFirst().outcome() == trace.evidence().application().outcome(),
                            "arrow terminal outcome differs from numerical child");
                        helper.assertTrue(trace.evidence().application().nativeType().equals("minecraft:arrow")
                            && trace.evidence().application().channel().equals("dndturn:piercing")
                            && trace.evidence().application().healthLoss() == trace.healthLoss()
                            && trace.evidence().application().absorptionLoss() == trace.absorptionLoss(), "arrow native and application receipts differ");
                    }
                    if (scenario == 0) helper.assertTrue(trace.tacticalDamage() == 4 && trace.healthLoss() == 4,
                        "resolved arrow applied native armor reduction a second time");
                    if (scenario == 4) helper.assertTrue(trace.absorptionLoss() > 0,
                        "accepted absorbed arrow lost its absorption evidence");
                    service.persistIfChanged();
                    var saved = helper.getLevel().getServer().getDataStorage()
                        .computeIfAbsent(CombatSavedData.TYPE).envelope();
                    var savedTrace = saved.rules().encounters().stream().filter(e -> e.id().equals(created.id()))
                        .flatMap(e -> e.history().stream())
                        .filter(r -> r.snapshot().operationId().equals(attacks.getFirst().snapshot().operationId()))
                        .findFirst().orElseThrow().damageTrace();
                    helper.assertTrue(trace.equals(savedTrace), "arrow trace did not survive SavedData encoding");
                    helper.succeed();
                } finally {
                    service.lifecycle().stop(created.id());
                    arrow.discard(); target.discard();
                    for (int x = (anchor.getX() - 32) >> 4; x <= (anchor.getX() + 32) >> 4; x++)
                        for (int z = (anchor.getZ() - 32) >> 4; z <= (anchor.getZ() + 32) >> 4; z++)
                            helper.getLevel().setChunkForced(x, z, false);
                }
            });
            });
        });
    }

    private static void arrowBlockRejection(GameTestHelper helper) {
        helper.runAtTickTime(5, () -> {
            int arenaX = 256;
            int arenaY = 121;
            ServerPlayer player = TestPlayers.creative(helper);
            BlockPos anchor = helper.absolutePos(new BlockPos(arenaX + 1, arenaY, 1));
            player.teleportTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            for (int x = (anchor.getX() - 32) >> 4; x <= (anchor.getX() + 32) >> 4; x++)
                for (int z = (anchor.getZ() - 32) >> 4; z <= (anchor.getZ() + 32) >> 4; z++) {
                    helper.getLevel().getChunk(x, z);
                    helper.getLevel().setChunkForced(x, z, true);
                }
            for (int x = arenaX + 1; x <= arenaX + 2; x++)
                helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY - 1, 1)),
                    Blocks.STONE.defaultBlockState());
            Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(arenaX + 2, arenaY, 1));
            target.setNoGravity(true);
            target.setNoAi(true);
            helper.getLevel().setBlockAndUpdate(anchor.offset(6, 1, 0), Blocks.STONE.defaultBlockState());
            helper.runAtTickTime(6, () -> {
            EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
            StateView created = startEncounter(helper, player);
            Arrow arrow = new Arrow(helper.getLevel(), anchor.getX() + 13, anchor.getY() + 1,
                anchor.getZ() + 0.5, new ItemStack(Items.ARROW), null);
            arrow.setNoGravity(true);
            arrow.setDeltaMovement(-14, 0, 0);
            helper.getLevel().addFreshEntity(arrow);
            for (int i = 0; i < 3 && service.state(created.id()).phase() != EncounterPhase.ENVIRONMENT; i++) {
                var state = service.state(created.id());
                service.combat().endCurrentTurn(created.id(), UUID.randomUUID(), state.version());
            }
            float healthBefore = target.getHealth();
            helper.runAtTickTime(12, () -> {
                try {
                    var rejected = service.lifecycle().results(created.id(), 0, 100).results().stream()
                        .filter(result -> result.snapshot().source().equals(arrow.getUUID())
                            && result.snapshot().kind() == OperationRecord.Kind.ENVIRONMENT
                            && result.outcome() == OperationRecord.Outcome.REJECTED).toList();
                    helper.assertTrue(rejected.size() == 1 && arrow.isRemoved()
                            && rejected.getFirst().snapshot().target() == null && rejected.getFirst().terminal(),
                        "blocked arrow did not hit the pre-effect gate and terminate: " + rejected);
                    helper.assertTrue(target.getHealth() == healthBefore,
                        "blocked arrow damaged the tactical target");
                    service.persistIfChanged();
                    var saved = helper.getLevel().getServer().getDataStorage()
                        .computeIfAbsent(CombatSavedData.TYPE).envelope();
                    helper.assertTrue(saved != null
                            && !saved.projectileDomains().containsKey(arrow.getUUID())
                            && saved.projectileOrigins().containsKey(arrow.getUUID()),
                        "destroyed arrow retained a live scheduler domain or lost launch history");
                    helper.succeed();
                } finally {
                    service.lifecycle().stop(created.id());
                    for (int x = (anchor.getX() - 32) >> 4; x <= (anchor.getX() + 32) >> 4; x++)
                        for (int z = (anchor.getZ() - 32) >> 4; z <= (anchor.getZ() + 32) >> 4; z++)
                            helper.getLevel().setChunkForced(x, z, false);
                }
            });
            });
        });
    }

    private static void arrowFirstIngress(GameTestHelper helper) {
        int arenaX = 0;
        int arenaY = 41;
        ServerPlayer player = TestPlayers.creative(helper);
        BlockPos anchor = helper.absolutePos(new BlockPos(arenaX, arenaY, 1));
        player.teleportTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
        for (int x = (anchor.getX() - 64) >> 4; x <= (anchor.getX() + 64) >> 4; x++)
            for (int z = (anchor.getZ() - 64) >> 4; z <= (anchor.getZ() + 64) >> 4; z++) {
                helper.getLevel().getChunk(x, z);
                helper.getLevel().setChunkForced(x, z, true);
            }
        for (int x = arenaX; x <= arenaX + 2; x++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY - 1, 1)),
                Blocks.STONE.defaultBlockState());
        Zombie target = helper.spawn(EntityType.ZOMBIE, new BlockPos(arenaX + 2, arenaY, 1));
        target.setNoGravity(true);
        target.setNoAi(true);
        helper.runAtTickTime(2, () -> {
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        StateView state = startEncounter(helper, player);
        Arrow crossing = new Arrow(helper.getLevel(), anchor.getX() - 48, anchor.getY() + 1,
            anchor.getZ() + 0.5, new ItemStack(Items.ARROW), null);
        crossing.setNoGravity(true);
        crossing.setDeltaMovement(96, 0, 0);
        helper.getLevel().addFreshEntity(crossing);
        Arrow outside = new Arrow(helper.getLevel(), anchor.getX() - 48, anchor.getY() + 1,
            anchor.getZ() + 48.5, new ItemStack(Items.ARROW), null);
        outside.setNoGravity(true);
        outside.setDeltaMovement(1, 0, 0);
        helper.getLevel().addFreshEntity(outside);
        helper.runAtTickTime(8, () -> {
            try {
                helper.assertTrue(crossing.tickCount == 0,
                    "fast arrow crossed a paused encounter before first-entry classification");
                helper.assertTrue(outside.tickCount > 0,
                    "unrelated outside arrow was incorrectly paused");
                service.lifecycle().stop(state.id());
                var next = startEncounter(helper, player);
                helper.runAtTickTime(11, () -> {
                    try {
                        helper.assertTrue(crossing.tickCount == 0,
                            "arrow kept an ended domain and bypassed the new paused region");
                        service.persistIfChanged();
                        var saved = helper.getLevel().getServer().getDataStorage()
                            .computeIfAbsent(CombatSavedData.TYPE).envelope();
                        helper.assertTrue(next.id().equals(saved.projectileDomains().get(crossing.getUUID()))
                                && saved.projectileOrigins().containsKey(crossing.getUUID()),
                            "arrow did not rebind scheduling independently of launch history");
                        helper.succeed();
                    } finally {
                        service.lifecycle().stop(next.id());
                        for (int x = (anchor.getX() - 64) >> 4; x <= (anchor.getX() + 64) >> 4; x++)
                            for (int z = (anchor.getZ() - 64) >> 4; z <= (anchor.getZ() + 64) >> 4; z++)
                                helper.getLevel().setChunkForced(x, z, false);
                    }
                });
            } catch (RuntimeException | Error failure) {
                service.lifecycle().stop(state.id());
                for (int x = (anchor.getX() - 64) >> 4; x <= (anchor.getX() + 64) >> 4; x++)
                    for (int z = (anchor.getZ() - 64) >> 4; z <= (anchor.getZ() + 64) >> 4; z++)
                        helper.getLevel().setChunkForced(x, z, false);
                throw failure;
            }
        });
        });
    }

    private static void mergeDiscoveryExpansion(GameTestHelper helper) {
        helper.runAtTickTime(5, () -> {
            BlockPos base = helper.absolutePos(BlockPos.ZERO);
            int x = Math.floorMod(-base.getX(), 16);
            int z = Math.floorMod(-base.getZ(), 16);
            BlockPos origin = helper.absolutePos(new BlockPos(x, 301, z));
            // Two independent 35-radius fields must start more than ~70 apart; a third player then
            // arrives between them so resampling expands and commits the closure.
            int[] offsets = {0, 90, 40};
            int span = 100;
            for (int floorX = x - 8; floorX <= x + span; floorX++)
                for (int floorZ = z - 8; floorZ <= z + 8; floorZ++)
                    helper.getLevel().setBlockAndUpdate(
                        helper.absolutePos(new BlockPos(floorX, 300, floorZ)),
                        Blocks.STONE.defaultBlockState());
            int minChunkX = (origin.getX() - 48) >> 4;
            int maxChunkX = (origin.getX() + span + 48) >> 4;
            int minChunkZ = (origin.getZ() - 48) >> 4;
            int maxChunkZ = (origin.getZ() + 48) >> 4;
            for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++)
                for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++)
                    helper.getLevel().setChunkForced(chunkX, chunkZ, true);
            for (int offset : offsets)
                helper.getLevel().waitForEntities(net.minecraft.world.level.ChunkPos.containing(origin.offset(offset, 0, 0)), 1);
            ServerPlayer[] players = new ServerPlayer[3];
            Zombie[] mobs = new Zombie[3];
            for (int i = 0; i < players.length; i++) {
                players[i] = TestPlayers.survival(helper);
                players[i].connection.markClientLoaded();
                players[i].setPos(origin.getX() + offsets[i] + 0.5,
                    origin.getY(), origin.getZ() + 0.5);
                mobs[i] = helper.spawn(EntityType.ZOMBIE,
                    new BlockPos(x + offsets[i] + 1, 301, z + 1));
                mobs[i].setTarget(players[i]);
            }
            helper.startSequence().thenWaitUntil(() -> {
                for (int i = 0; i < mobs.length; i++) {
                    helper.assertTrue(helper.getLevel().getEntity(mobs[i].getUUID()) == mobs[i]
                            && helper.getLevel().isPositionEntityTicking(mobs[i].blockPosition()),
                        "merge fixture entity section is not yet loaded and ticking");
                }
                helper.assertTrue(helper.getLevel().isPositionEntityTicking(origin.offset(offsets[2], 0, 1)),
                    "merge expansion anchor section is not yet ticking");
            }).thenExecute(() -> {
            EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
            UUID[] ids = new UUID[3];
            Vec3[] positions = java.util.Arrays.stream(players).map(ServerPlayer::position).toArray(Vec3[]::new);
            // Start the two outer sessions while the bridge player is parked far away.
            for (ServerPlayer player : players) player.teleportTo(player.getX() + 256, player.getY(), player.getZ());
            for (int i = 0; i < 2; i++) {
                players[i].teleportTo(positions[i].x, positions[i].y, positions[i].z);
                mobs[i].setTarget(players[i]);
                ids[i] = startEncounter(helper, players[i]).id();
            }
            helper.assertFalse(service.state(ids[0]).region().overlaps(service.state(ids[1]).region()),
                "fixture started with the two outer sessions already overlapping");
            // The third player arrives between them, so the resampled closure covers all three.
            players[2].teleportTo(positions[2].x, positions[2].y, positions[2].z);
            mobs[2].setTarget(players[2]);
            ids[2] = startEncounter(helper, players[2]).id();
            helper.assertFalse(ids[0].equals(ids[2]) || ids[1].equals(ids[2]),
                "bridging session merged before it could overlap");
            for (UUID id : ids)
                for (int turn = 0; turn < 6
                    && service.state(id).phase() != EncounterPhase.ENVIRONMENT; turn++) {
                    var state = service.state(id);
                    service.combat().endCurrentTurn(id, UUID.randomUUID(), state.version());
                }
            helper.startSequence().thenExecuteFor(90, () -> {
                UUID canonical = service.encounterOf(players[0].getUUID());
                if (canonical != null && canonical.equals(service.encounterOf(players[1].getUUID()))
                    && canonical.equals(service.encounterOf(players[2].getUUID()))) return;
                for (UUID original : ids) {
                    var current = service.state(original);
                    for (int turn = 0; turn < 6 && current.phase() != EncounterPhase.ENVIRONMENT; turn++) {
                        service.combat().endCurrentTurn(current.id(), UUID.randomUUID(), current.version());
                        current = service.state(current.id());
                    }
                }
            }).thenExecute(() -> {
                try {
                    UUID canonical = service.encounterOf(players[0].getUUID());
                    helper.assertTrue(canonical != null
                        && canonical.equals(service.encounterOf(players[1].getUUID()))
                        && canonical.equals(service.encounterOf(players[2].getUUID()))
                        && canonical.equals(service.encounterOf(mobs[0].getUUID()))
                        && canonical.equals(service.encounterOf(mobs[1].getUUID()))
                        && canonical.equals(service.encounterOf(mobs[2].getUUID())),
                        "resampling did not expand and commit the bridged overlap; canonical=" + canonical
                            + " p1=" + service.encounterOf(players[1].getUUID())
                            + " p2=" + service.encounterOf(players[2].getUUID())
                            + " m0=" + service.encounterOf(mobs[0].getUUID())
                            + " m1=" + service.encounterOf(mobs[1].getUUID())
                            + " m2=" + service.encounterOf(mobs[2].getUUID()));
                    helper.assertTrue(service.state(canonical).region().anchors().stream()
                        .anyMatch(anchor -> anchor.entityId().equals(players[2].getUUID())),
                        "merged region did not capture the newly arrived player anchor");
                    helper.succeed();
                } finally {
                    Set<UUID> stopped = new java.util.HashSet<>();
                    for (ServerPlayer player : players) {
                        UUID active = service.encounterOf(player.getUUID());
                        if (active != null && stopped.add(active)) service.lifecycle().stop(active);
                    }
                    for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++)
                        for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++)
                            helper.getLevel().setChunkForced(chunkX, chunkZ, false);
                }
            });
            });
        });
    }

    private static void mergeWorldBoundary(GameTestHelper helper) {
        helper.runAtTickTime(5, () -> {
            ServerPlayer firstPlayer = TestPlayers.survival(helper);
            ServerPlayer secondPlayer = TestPlayers.survival(helper);
            firstPlayer.connection.markClientLoaded();
            secondPlayer.connection.markClientLoaded();
            BlockPos origin = helper.absolutePos(new BlockPos(1, 221, 1));
            for (int x = 0; x <= 128; x++) for (int z = 0; z <= 3; z++)
                helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 220, z)),
                    Blocks.STONE.defaultBlockState());
            firstPlayer.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
            secondPlayer.setPos(origin.getX() + 120.5, origin.getY(), origin.getZ() + 0.5);
            for (int x = (origin.getX() - 48) >> 4; x <= (origin.getX() + 168) >> 4; x++)
                for (int z = (origin.getZ() - 48) >> 4; z <= (origin.getZ() + 48) >> 4; z++)
                    {
                        helper.getLevel().getChunk(x, z);
                        helper.getLevel().setChunkForced(x, z, true);
                    }
            helper.startSequence().thenWaitUntil(() -> {
                for (int x = (origin.getX() - 48) >> 4; x <= (origin.getX() + 168) >> 4; x++)
                    for (int z = (origin.getZ() - 48) >> 4; z <= (origin.getZ() + 48) >> 4; z++) {
                        long key = new net.minecraft.world.level.ChunkPos(x, z).pack();
                        helper.assertTrue(helper.getLevel().shouldTickBlocksAt(key)
                            && helper.getLevel().areEntitiesLoaded(key), "merge arena is not yet ticking");
                    }
            }).thenExecute(() -> {
            Zombie firstMob = helper.spawn(EntityType.ZOMBIE, new BlockPos(2, 221, 2));
            Zombie secondMob = helper.spawn(EntityType.ZOMBIE, new BlockPos(122, 221, 2));
            firstMob.setNoAi(true); secondMob.setNoAi(true);
            // The field only admits mobs with an actual directed lock; presence alone is not enough.
            firstMob.setTarget(firstPlayer);
            secondMob.setTarget(secondPlayer);
            EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
            Vec3 secondPosition = secondPlayer.position();
            secondPlayer.teleportTo(secondPosition.x + 128, secondPosition.y, secondPosition.z);
            UUID firstId = startEncounter(helper, firstPlayer).id();
            secondPlayer.teleportTo(secondPosition.x, secondPosition.y, secondPosition.z);
            var firstCatalog = service.contentCache().find(firstId).content();
            ServerRuntime.content(helper.getLevel().getServer()).reload();
            UUID secondId = startEncounter(helper, secondPlayer).id();
            var secondCatalog = service.contentCache().find(secondId).content();
            helper.assertFalse(firstId.equals(secondId), "merge fixture did not create two sessions");
            helper.assertFalse(service.state(firstId).region().overlaps(service.state(secondId).region()),
                "Mob causal merge fixture already overlaps");
            firstMob.setTarget(secondMob);
            helper.assertTrue(service.lifecycle().pendingMerges().values().stream().anyMatch(plan ->
                plan.encounters().contains(firstId) && plan.encounters().contains(secondId)),
                "committed Mob target did not request a causal merge");
            var pendingMerge = service.lifecycle().pendingMerges();
            firstMob.setTarget(secondMob);
            helper.assertTrue(pendingMerge.equals(service.lifecycle().pendingMerges()),
                "duplicate Mob target replaced the pending merge");
            long firstProjection = service.sessionProjectionSequence(firstId);
            long secondProjection = service.sessionProjectionSequence(secondId);
            helper.assertTrue(firstProjection < secondProjection,
                "fixture did not create the source-order counterexample");
            BlockPos held = helper.absolutePos(new BlockPos(122, 221, 3));
            helper.getLevel().setBlockAndUpdate(held,
                Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
            helper.getLevel().getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP,
                held, helper.getLevel().getGameTime() + 15, TickPriority.HIGH, 11));
            // Both possible primaries can reach their next environment entry through normal turns.
            UUID[] ids = {firstId, secondId};
            ServerPlayer[] players = {firstPlayer, secondPlayer};
            UUID[] oldOperations = new UUID[2];
            long[] oldVersions = new long[2];
            OperationRecord.Result[] oldResults = new OperationRecord.Result[2];
            for (int i = 0; i < ids.length; i++) {
                UUID id = ids[i];
                for (int turn = 0; turn < 6
                    && service.state(id).phase() != EncounterPhase.ENVIRONMENT; turn++) {
                    var state = service.state(id);
                    if (players[i].getUUID().equals(state.current()) && oldResults[i] == null) {
                        oldOperations[i] = UUID.randomUUID();
                        oldVersions[i] = state.version();
                        oldResults[i] = service.combat().endTurn(id, players[i], oldOperations[i], oldVersions[i]);
                    } else service.combat().endCurrentTurn(id, UUID.randomUUID(), state.version());
                }
                helper.assertTrue(oldResults[i] != null, "fixture did not record a player turn receipt");
            }
            helper.runAfterDelay(5, () -> {
                UUID canonical = service.encounterOf(firstPlayer.getUUID());
                helper.assertTrue(canonical != null && canonical.equals(service.encounterOf(secondPlayer.getUUID()))
                    && canonical.equals(service.encounterOf(firstMob.getUUID()))
                    && canonical.equals(service.encounterOf(secondMob.getUUID())),
                    "Mob-linked sessions did not merge at the real world tick boundary; first=" + canonical
                        + " second=" + service.encounterOf(secondPlayer.getUUID())
                        + " firstMob=" + service.encounterOf(firstMob.getUUID())
                        + " secondMob=" + service.encounterOf(secondMob.getUUID()));
                helper.assertTrue(cc.sighs.tactiweave.platform.server.action.ActionTestAccess.authority(service.actions())
                    .isHostile(canonical, firstMob.getUUID(), secondMob.getUUID()),
                    "merged Mob target lost its hostility");
                helper.assertTrue(service.sessionProjectionSequence(canonical) > secondProjection,
                    "merged primary reused a projection sequence older than a source tombstone");
                helper.assertTrue(service.lifecycle().results(canonical, 0, 100).results().stream()
                    .anyMatch(result -> result.snapshot().kind() == OperationRecord.Kind.MERGE),
                    "merged domain has no immutable merge result");
                var binding = service.contentCache().find(canonical);
                helper.assertTrue(!firstCatalog.revision().equals(secondCatalog.revision())
                    && binding.contentFor(firstMob.getUUID()).equals(firstCatalog)
                    && binding.contentFor(secondMob.getUUID()).equals(secondCatalog),
                    "merged members lost their pinned catalog");
                validateContentCheckpoint(helper, service);
                int sourceIndex = canonical.equals(firstId) ? 1 : 0;
                helper.assertTrue(oldResults[sourceIndex].equals(service.lifecycle().completedRetry(players[sourceIndex],
                    ids[sourceIndex], oldOperations[sourceIndex], OperationRecord.Kind.END_TURN,
                    oldVersions[sourceIndex], null)),
                    "a completed request under the source encounter ID was not replayable after merge");
                boolean conflict = false;
                try {
                    service.lifecycle().completedRetry(players[sourceIndex], ids[sourceIndex], oldOperations[sourceIndex],
                        OperationRecord.Kind.END_TURN, oldVersions[sourceIndex] + 1, null);
                } catch (IllegalStateException expected) { conflict = true; }
                helper.assertTrue(conflict, "same operation ID with a changed version was accepted");
                boolean disclosed = false;
                try {
                    service.lifecycle().completedRetry(players[1 - sourceIndex], ids[sourceIndex],
                        oldOperations[sourceIndex], OperationRecord.Kind.END_TURN,
                        oldVersions[sourceIndex], null);
                } catch (IllegalStateException expected) { disclosed = true; }
                helper.assertTrue(disclosed, "old encounter result was disclosed to a different participant");
                service.lifecycle().leave(players[sourceIndex].getUUID());
                long versionAfterLeave = service.state(canonical).version();
                int resultsAfterLeave = service.lifecycle().results(canonical, 0, 100).results().size();
                helper.assertTrue(service.encounterOf(players[sourceIndex].getUUID()) == null
                    && oldResults[sourceIndex].equals(service.lifecycle().completedRetry(players[sourceIndex],
                        ids[sourceIndex], oldOperations[sourceIndex], OperationRecord.Kind.END_TURN,
                        oldVersions[sourceIndex], null))
                    && service.state(canonical).version() == versionAfterLeave
                    && service.lifecycle().results(canonical, 0, 100).results().size() == resultsAfterLeave,
                    "departed source owner could not replay an immutable merged receipt");
                helper.assertTrue(helper.getLevel().getChunkAt(held)
                    .getTicksForSerialization(helper.getLevel().getGameTime()).blocks().stream()
                    .filter(tick -> tick.pos().equals(held) && tick.type() == Blocks.REDSTONE_LAMP
                        && tick.delay() == 15 - (30 - service.state(canonical).environmentRemaining())
                        && tick.priority() == TickPriority.HIGH).count() == 1,
                    "merge changed the sole held tick owner, delay, or priority");
                int remaining = service.state(canonical).environmentRemaining();
                helper.runAfterDelay(5, () -> {
                    try {
                        helper.assertTrue(service.state(canonical).environmentRemaining() == remaining - 5,
                            "merged encounter did not automatically execute exactly five environment steps");
                        helper.assertTrue(helper.getLevel().getChunkAt(held)
                            .getTicksForSerialization(helper.getLevel().getGameTime()).blocks().stream()
                            .filter(tick -> tick.pos().equals(held) && tick.type() == Blocks.REDSTONE_LAMP
                                && tick.delay() == 15 - (30 - remaining) - 5).count() == 1,
                            "held tick delay did not decrease by exactly five authorized environment steps");
                        var summoned = EntityType.VEX.create(helper.getLevel(), EntitySpawnReason.MOB_SUMMONED);
                        var summoner = players[1 - sourceIndex];
                        summoned.setPos(summoner.position());
                        helper.getLevel().addFreshEntity(summoned);
                        try {
                            service.lifecycle().joinGeneratedMob(summoner, summoned, canonical);
                            var merged = service.contentCache().find(canonical);
                            helper.assertTrue(merged.require(summoned.getUUID()).catalogRevision().equals(merged.content().revision())
                                && "dndturn:flying_navigation".equals(MovementPorts.require(summoned).id()),
                                "post-merge summon lacks the primary catalog or its flying port");
                            validateContentCheckpoint(helper, service);
                        } finally { summoned.discard(); }
                        helper.succeed();
                    } finally {
                        service.lifecycle().stop(canonical);
                        for (int x = (origin.getX() - 48) >> 4; x <= (origin.getX() + 168) >> 4; x++)
                            for (int z = (origin.getZ() - 48) >> 4; z <= (origin.getZ() + 48) >> 4; z++)
                                helper.getLevel().setChunkForced(x, z, false);
                    }
                });
            });
            });
        });
    }

    private static void candidateTargetReview(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.survival(helper);
        BlockPos playerPos = helper.absolutePos(new BlockPos(2049, 261, 1));
        for (int x = 2048; x <= 2052; x++) for (int z = 0; z <= 4; z++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 260, z)),
                Blocks.STONE.defaultBlockState());
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        for (int chunkX = (playerPos.getX() - 16) >> 4; chunkX <= (playerPos.getX() + 16) >> 4; chunkX++)
            for (int chunkZ = (playerPos.getZ() - 16) >> 4; chunkZ <= (playerPos.getZ() + 16) >> 4; chunkZ++)
                helper.getLevel().getChunk(chunkX, chunkZ);
        Zombie zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(2050, 261, 1));
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        StateView candidate = startEncounter(helper, player);
        try {
            if (!player.getUUID().equals(candidate.current())) {
                zombie.setTarget(null);
                service.combat().endCurrentTurn(candidate.id(), UUID.randomUUID(), service.state(candidate.id()).version());
                candidate = service.state(candidate.id());
            }
            helper.assertTrue(candidate.phase() == EncounterPhase.CANDIDATE
                && player.getUUID().equals(candidate.current()), "player candidate turn was not available");
            Difficulty priorDifficulty = helper.getLevel().getDifficulty();
            helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
            try {
                zombie.setTarget(player);
                helper.assertTrue(zombie.getTarget() == player,
                    "test target was rejected by vanilla Mob validation: mode=" + player.gameMode()
                        + " invulnerable=" + player.isInvulnerable() + " canAttack=" + zombie.canAttack(player)
                        + " difficulty=" + helper.getLevel().getDifficulty());
                service.combat().endCurrentTurn(candidate.id(), UUID.randomUUID(), service.state(candidate.id()).version());
                helper.assertTrue(service.state(candidate.id()).phase() == EncounterPhase.ACTIVE,
                    "player turn end did not review another member's directed target");
            } finally {
                helper.getLevel().getServer().setDifficulty(priorDifficulty, true);
            }
            helper.succeed();
        } finally {
            service.lifecycle().stop(candidate.id());
        }
    }

    private static void candidateAttackMiss(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.survival(helper);
        BlockPos playerPos = helper.absolutePos(new BlockPos(1025, 261, 1));
        for (int x = 1024; x <= 1028; x++) for (int z = 0; z <= 4; z++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 260, z)),
                Blocks.STONE.defaultBlockState());
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        for (int chunkX = (playerPos.getX() - 16) >> 4; chunkX <= (playerPos.getX() + 16) >> 4; chunkX++)
            for (int chunkZ = (playerPos.getZ() - 16) >> 4; chunkZ <= (playerPos.getZ() + 16) >> 4; chunkZ++)
                helper.getLevel().getChunk(chunkX, chunkZ);
        Zombie zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(1026, 261, 1));
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        StateView candidate = startEncounter(helper, player);
        zombie.setTarget(player);
        helper.assertTrue(candidate.id().equals(service.encounterOf(zombie.getUUID())), "hostile lock did not admit the zombie");
        candidate = service.state(candidate.id());
        try {
            if (!candidate.current().equals(player.getUUID())) {
                zombie.setTarget(null);
                service.combat().endCurrentTurn(candidate.id(), UUID.randomUUID(), service.state(candidate.id()).version());
                candidate = service.state(candidate.id());
            }
            helper.assertTrue(candidate.phase() == EncounterPhase.CANDIDATE
                && candidate.current().equals(player.getUUID()),
                "candidate player turn was not available for deterministic attack");
            boolean rejected = false;
            try {
                service.combat().attack(player, UUID.randomUUID(), UUID.randomUUID(),
                    candidate.version());
            } catch (IllegalStateException expected) {
                rejected = true;
            }
            helper.assertTrue(rejected && service.state(candidate.id()).phase() == EncounterPhase.CANDIDATE,
                "invalid attack activated candidate combat");
            service.useAttackRandomForGameTest(candidate.id(), new Random() {
                @Override public int nextInt(int bound) { return 0; }
            });
            zombie.setTarget(null);
            float playerHealth = player.getHealth();
            float zombieHealth = zombie.getHealth();
            OperationRecord.Result miss = service.combat().attack(player, zombie.getUUID(),
                UUID.randomUUID(), service.state(candidate.id()).version());
            helper.assertTrue(miss != null && miss.outcome() == OperationRecord.Outcome.COMPLETED
                && miss.damageTrace() != null && !miss.damageTrace().hit()
                && miss.damageTrace().rollMode() == CombatRules.RollMode.ADVANTAGE
                && service.state(candidate.id()).phase() == EncounterPhase.ACTIVE
                && player.getHealth() == playerHealth && zombie.getHealth() == zombieHealth,
                "legal candidate miss did not spend the action and activate combat");
            helper.assertFalse(service.state(candidate.id()).members().get(miss.snapshot().owner()).action(),
                "candidate miss returned the initiating actor's action");
            helper.succeed();
        } finally {
            service.lifecycle().stop(candidate.id());
        }
    }

    private static void prototypeExitRetry(GameTestHelper helper) {
        ServerPlayer player = makeTargetablePlayer(helper);
        BlockPos playerPos = helper.absolutePos(new BlockPos(3073, 341, 1));
        for (int x = 3072; x <= 3076; x++) for (int z = 0; z <= 4; z++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 340, z)),
                Blocks.STONE.defaultBlockState());
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        for (int chunkX = (playerPos.getX() - 24) >> 4; chunkX <= (playerPos.getX() + 24) >> 4; chunkX++)
            for (int chunkZ = (playerPos.getZ() - 24) >> 4; chunkZ <= (playerPos.getZ() + 24) >> 4; chunkZ++)
                helper.getLevel().getChunk(chunkX, chunkZ);
        Zombie exitEnemy = helper.spawn(EntityType.ZOMBIE, new BlockPos(3074, 341, 1));
        player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        Difficulty exitDifficulty = helper.getLevel().getDifficulty();
        helper.getLevel().getServer().setDifficulty(Difficulty.NORMAL, true);
        exitEnemy.setTarget(player);
        helper.assertTrue(exitEnemy.getTarget() == player, "single exit fixture target missing");
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        var started = startEncounter(helper, player);
        UUID exitId = UUID.randomUUID();
        // Candidate activation rerolls initiative; ending the first Mob turn need not select the player.
        for (int turn = 0; turn < 2 && !player.getUUID().equals(service.state(started.id()).current()); turn++)
            service.combat().endCurrentTurn(started.id(), UUID.randomUUID(), service.state(started.id()).version());
        helper.assertTrue(player.getUUID().equals(service.state(started.id()).current()), "EXIT fixture has not reached the player turn");
        long version = service.state(started.id()).version();
        boolean insideRejected = false;
        try { service.lifecycle().exitEncounter(player, started.id(), exitId, version); }
        catch (IllegalStateException expected) { insideRejected = true; }
        helper.assertTrue(insideRejected && started.id().equals(service.encounterOf(player.getUUID()))
            && service.state(started.id()).version() == version, "inside EXIT mutated the encounter");
        // Height does not help escape; exactly sixteen horizontal blocks does, even for the last player.
        exitEnemy.setPos(player.getX(), player.getY() + 40, player.getZ());
        helper.assertFalse(service.lifecycle().assessExit(player, started.id()).allowed(), "height allowed escape");
        exitEnemy.setPos(player.getX() + 16, player.getY() + 40, player.getZ());
        helper.assertTrue(service.lifecycle().assessExit(player, started.id()).allowed(), "sixteen-block boundary rejected");
        service.lifecycle().exitEncounter(player, started.id(), exitId, version);
        helper.assertFalse(MinecraftCombatRuntime.isBodyPaused(player), "no-enemy inside EXIT retained body control");
        helper.assertTrue(service.encounterOf(player.getUUID()) == null
            && service.lifecycle().completedExitRetry(player, started.id(), exitId, version),
            "successful EXIT did not retain its same-generation receipt");
        service.lifecycle().exitEncounter(player, started.id(), exitId, version);
        helper.assertTrue(exitEnemy.getTarget() == player, "escape cleared native aggression");
        helper.getLevel().getServer().setDifficulty(exitDifficulty, true);
        boolean conflict = false;
        try {
            service.lifecycle().completedExitRetry(player, started.id(), exitId, version + 1);
        } catch (IllegalStateException expected) {
            conflict = true;
        }
        helper.assertTrue(conflict, "EXIT replay accepted a changed request version");
        ServerPlayer stranger = makeTargetablePlayer(helper);
        boolean disclosed = false;
        try {
            service.lifecycle().completedExitRetry(stranger, started.id(), exitId, version);
            disclosed = true;
        } catch (IllegalStateException expected) {
            // The receipt belongs to the original connection player.
        }
        helper.assertFalse(disclosed, "EXIT receipt was disclosed to another player");
        boolean reusedAsAnotherKind = false;
        try {
            service.lifecycle().rejectExitIdReuse(exitId);
        } catch (IllegalStateException expected) {
            reusedAsAnotherKind = true;
        }
        helper.assertTrue(reusedAsAnotherKind, "EXIT ID was available for another intent kind");
        helper.succeed();
    }

    private static void validateContentCheckpoint(GameTestHelper helper, EncounterRuntime runtime) {
        runtime.persistIfChanged();
        var saved = helper.getLevel().getServer().getDataStorage().computeIfAbsent(
            CombatSavedData.TYPE).envelope();
        CombatRecoveryCandidate.validate(saved, new Random(1));
        helper.assertTrue(saved.encounterContent().equals(runtime.contentCache().snapshot()),
            "saved content differs from live bindings");
    }

    private static void completedRetryAfterLeave(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.creative(helper);
        player.connection.markClientLoaded();
        BlockPos playerPos = helper.absolutePos(new BlockPos(4097, 201, 1));
        for (int x = 4096; x <= 4101; x++) for (int z = 0; z <= 4; z++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 200, z)),
                Blocks.STONE.defaultBlockState());
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        for (int chunkX = (playerPos.getX() - 24) >> 4; chunkX <= (playerPos.getX() + 24) >> 4; chunkX++)
            for (int chunkZ = (playerPos.getZ() - 24) >> 4; chunkZ <= (playerPos.getZ() + 24) >> 4; chunkZ++)
                helper.getLevel().getChunk(chunkX, chunkZ);
        Zombie zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(4098, 201, 1));
        zombie.setTarget(player);
        ServerPlayer other = TestPlayers.survival(helper);
        other.setPos(player.getX() + 1, player.getY(), player.getZ());
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        var state = startEncounter(helper, player);
        UUID encounterId = state.id();
        if (service.encounterOf(other.getUUID()) == null) service.lifecycle().admitIntruder(other.getUUID(), player.getUUID());
        if (service.encounterOf(zombie.getUUID()) == null) service.lifecycle().admitIntruder(zombie.getUUID(), player.getUUID());
        state = service.state(encounterId);
        UUID nextId = null;
        try {
            while (!player.getUUID().equals(state.current()) && state.phase() != EncounterPhase.ENVIRONMENT) {
                service.combat().endCurrentTurn(encounterId, UUID.randomUUID(), state.version());
                state = service.state(encounterId);
            }
            UUID operationId = UUID.randomUUID();
            long version = state.version();
            OperationRecord.Result original = service.combat().endTurn(encounterId, player, operationId, version);
            service.lifecycle().leave(player.getUUID());
            helper.assertTrue(service.encounterOf(player.getUUID()) == null
                && service.encounterOf(zombie.getUUID()).equals(encounterId),
                "fixture did not leave an active encounter after the owner departed");
            validateContentCheckpoint(helper, service);
            long unchangedVersion = service.state(encounterId).version();
            int unchangedResults = service.lifecycle().results(encounterId, 0, 100).results().size();
            int unchangedBudget = service.state(encounterId).members().get(zombie.getUUID()).movementTicks();
            float playerHealth = player.getHealth();
            float zombieHealth = zombie.getHealth();
            helper.assertTrue(original.equals(service.lifecycle().completedRetry(player, encounterId, operationId,
                OperationRecord.Kind.END_TURN, version, null)),
                "departed owner could not read a completed result from an active encounter");
            boolean foreign = false;
            try {
                service.lifecycle().completedRetry(other, encounterId, operationId,
                    OperationRecord.Kind.END_TURN, version, null);
            } catch (IllegalStateException expected) { foreign = true; }
            helper.assertTrue(foreign, "another connection read the departed owner's result");
            for (int change = 0; change < 3; change++) {
                boolean conflict = false;
                try {
                    service.lifecycle().completedRetry(player, encounterId, operationId,
                        change == 0 ? OperationRecord.Kind.ATTACK : OperationRecord.Kind.END_TURN,
                        change == 1 ? version + 1 : version,
                        change == 2 ? UUID.randomUUID() : null);
                } catch (IllegalStateException expected) { conflict = true; }
                helper.assertTrue(conflict, "changed completed request payload was accepted: " + change);
            }
            helper.assertTrue(service.lifecycle().completedRetry(player, encounterId, UUID.randomUUID(),
                OperationRecord.Kind.END_TURN, version, null) == null,
                "unknown operation ID acquired a historical result");
            helper.assertTrue(service.state(encounterId).version() == unchangedVersion
                && service.lifecycle().results(encounterId, 0, 100).results().size() == unchangedResults
                && service.state(encounterId).members().get(zombie.getUUID()).movementTicks() == unchangedBudget
                && player.getHealth() == playerHealth && zombie.getHealth() == zombieHealth,
                "old receipt lookup changed rules or world effects");
            service.lifecycle().leave(other.getUUID());
            validateContentCheckpoint(helper, service);
            helper.assertTrue(original.equals(service.lifecycle().completedRetry(player, encounterId, operationId,
                OperationRecord.Kind.END_TURN, version, null)),
                "departed owner could not query the closed encounter");
            var next = startEncounter(helper, player);
            nextId = next.id();
            helper.assertTrue(!nextId.equals(encounterId)
                && original.equals(service.lifecycle().completedRetry(player, encounterId, operationId,
                    OperationRecord.Kind.END_TURN, version, null)),
                "joining a new encounter obscured the owner's earlier result");
            helper.succeed();
        } finally {
            helper.getLevel().getServer().getPlayerList().remove(other);
            if (nextId != null) service.lifecycle().stop(nextId);
            if (service.encounterOf(zombie.getUUID()) != null) service.lifecycle().stop(encounterId);
        }
    }

    private static void prototypeFiveRounds(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.survival(helper);
        BlockPos playerPos = helper.absolutePos(new BlockPos(513, 121, 1));
        for (int x = 512; x <= 516; x++) for (int z = 0; z <= 4; z++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 120, z)),
                Blocks.STONE.defaultBlockState());
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        for (int chunkX = (playerPos.getX() - 24) >> 4; chunkX <= (playerPos.getX() + 24) >> 4; chunkX++)
            for (int chunkZ = (playerPos.getZ() - 24) >> 4; chunkZ <= (playerPos.getZ() + 24) >> 4; chunkZ++)
                helper.getLevel().getChunk(chunkX, chunkZ);
        player.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
        player.setHealth(1000);
        Zombie zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(514, 121, 1));
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
        zombie.setHealth(1000);
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        var started = startEncounter(helper, player);
        zombie.setTarget(player);
        helper.assertTrue(started.id().equals(service.encounterOf(zombie.getUUID())), "hostile lock did not admit the zombie");
        EncounterRegion region = started.region();
        int minX = Math.floorDiv((int) Math.floor(region.discovery().minX() - region.radius()), 16);
        int maxX = Math.floorDiv((int) Math.floor(region.discovery().maxX() + region.radius()), 16);
        int minZ = Math.floorDiv((int) Math.floor(region.discovery().minZ() - region.radius()), 16);
        int maxZ = Math.floorDiv((int) Math.floor(region.discovery().maxZ() + region.radius()), 16);
        for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++)
            helper.getLevel().setChunkForced(x, z, true);
        AtomicBoolean closed = new AtomicBoolean();
        Runnable cleanup = () -> {
            if (!closed.compareAndSet(false, true)) return;
            service.lifecycle().stop(started.id());
            for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++)
                helper.getLevel().setChunkForced(x, z, false);
        };
        AtomicBoolean restored = new AtomicBoolean();
        AtomicBoolean laterAttackChecked = new AtomicBoolean();
        AtomicBoolean dashChecked = new AtomicBoolean();
        AtomicBoolean dodgeChecked = new AtomicBoolean();
        AtomicBoolean disengageChecked = new AtomicBoolean();
        // This fixture verifies the player's candidate opener is not renewed. Candidate
        // Zombie AI may now legitimately attack first, so arrange that opener synchronously.
        var opening = service.state(started.id());
        if (!player.getUUID().equals(opening.current())) {
            service.combat().endCurrentTurn(opening.id(), UUID.randomUUID(), opening.version());
            opening = service.state(started.id());
        }
        helper.assertTrue(opening.phase() == EncounterPhase.CANDIDATE && player.getUUID().equals(opening.current()),
            "five-round fixture did not arrange the player's candidate opener");
        service.combat().attack(player, zombie.getUUID(), UUID.randomUUID(), opening.version());
        // Each round includes the complete environment clock and the mob's staged attack.
        final int deadline = 400;
        for (int tick = 1; tick <= deadline; tick++) {
            final int observedTick = tick;
            helper.runAtTickTime(tick, () -> {
                if (closed.get()) return;
                try {
                    var state = service.state(started.id());
                    // The environment follows both actors. At round entry the fifth Mob turn may still be pending.
                    if (state.round() >= 5 && state.phase() == EncounterPhase.ENVIRONMENT) {
                        var history = service.lifecycle().results(started.id(), 0, 200).results();
                        long attacks = history.stream().filter(result -> result.terminal()
                            && result.outcome() == OperationRecord.Outcome.COMPLETED
                            && zombie.getUUID().equals(result.snapshot().owner())
                            && player.getUUID().equals(result.snapshot().target())
                            && result.snapshot().parentId() == null)
                            .map(result -> result.snapshot().operationId()).distinct().count();
                        helper.assertTrue(attacks >= 5, "missing completed Mob actions against the player: " + attacks);
                        helper.assertTrue(restored.get() && laterAttackChecked.get()
                                && dashChecked.get() && dodgeChecked.get() && disengageChecked.get(),
                            "five rounds did not restore action resources: restored=" + restored + " later=" + laterAttackChecked + " dash=" + dashChecked
                                + " dodge=" + dodgeChecked + " disengage=" + disengageChecked
                                + " results=" + history.stream()
                                    .filter(OperationRecord.Result::terminal).map(OperationRecord.Result::reason).toList());
                        cleanup.run();
                        helper.assertFalse(service.world().isEntitySimulationPaused(player),
                            "normal prototype exit retained regional player control");
                        helper.succeed();
                        return;
                    }
                    if (player.getUUID().equals(state.current())) {
                        if (state.phase() == EncounterPhase.CANDIDATE)
                            service.combat().attack(player, zombie.getUUID(), UUID.randomUUID(),
                                state.version());
                        else if (state.phase() == EncounterPhase.ACTIVE) {
                            if (state.round() > 0 && state.members().get(player.getUUID()).action())
                                restored.set(true);
                            if (restored.get() && !laterAttackChecked.get()) {
                                zombie.setTarget(null);
                                var laterAttack = service.combat().attack(player, zombie.getUUID(),
                                    UUID.randomUUID(), state.version());
                                helper.assertTrue(laterAttack.damageTrace() != null
                                    && laterAttack.damageTrace().rollMode() == CombatRules.RollMode.NORMAL,
                                    "candidate first attack incorrectly reset in the active phase");
                                laterAttackChecked.set(true);
                            }
                            if (state.round() >= 2 && !dashChecked.get()) {
                                var beforeDash = service.state(started.id());
                                int movementBefore = beforeDash.members().get(player.getUUID()).movementTicks();
                                UUID dashId = UUID.randomUUID();
                                var dash = service.combat().dash(player, dashId, beforeDash.version());
                                var afterDash = service.state(started.id());
                                helper.assertTrue(dash.snapshot().kind() == OperationRecord.Kind.DASH
                                        && afterDash.members().get(player.getUUID()).movementTicks()
                                            == movementBefore + 30
                                        && !afterDash.members().get(player.getUUID()).action(),
                                    "DASH did not consume action and grant one movement budget");
                                helper.assertTrue(service.combat().dash(player, dashId, beforeDash.version()).equals(dash)
                                        && service.state(started.id()).version() == afterDash.version(),
                                    "retrying DASH changed resources or result identity");
                                boolean conflict = false;
                                try {
                                    service.combat().dash(player, dashId, afterDash.version());
                                } catch (IllegalStateException expected) {
                                    conflict = true;
                                }
                                helper.assertTrue(conflict, "DASH operation ID accepted a changed request version");
                                dashChecked.set(true);
                            }
                            if (state.round() >= 3 && !dodgeChecked.get()) {
                                var before = service.state(started.id());
                                UUID actionId = UUID.randomUUID();
                                var action = service.combat().defensiveAction(player, actionId,
                                    before.version(), OperationRecord.Kind.DODGE);
                                var after = service.state(started.id());
                                helper.assertTrue(after.members().get(player.getUUID()).dodging()
                                        && !after.members().get(player.getUUID()).action(),
                                    "DODGE did not spend action and set defense");
                                helper.assertTrue(service.combat().defensiveAction(player, actionId,
                                        before.version(), OperationRecord.Kind.DODGE).equals(action)
                                        && service.state(started.id()).version() == after.version(),
                                    "DODGE retry changed resources or result");
                                dodgeChecked.set(true);
                            }
                            if (state.round() >= 4 && !disengageChecked.get()) {
                                var before = service.state(started.id());
                                UUID actionId = UUID.randomUUID();
                                service.combat().defensiveAction(player, actionId, before.version(),
                                    OperationRecord.Kind.DISENGAGE);
                                helper.assertTrue(service.state(started.id()).members()
                                        .get(player.getUUID()).disengaged(),
                                    "DISENGAGE did not set this-turn protection");
                                disengageChecked.set(true);
                            }
                            service.combat().endTurn(started.id(), player, UUID.randomUUID(),
                                service.state(started.id()).version());
                            if (disengageChecked.get())
                                helper.assertFalse(service.state(started.id()).members()
                                    .get(player.getUUID()).disengaged(),
                                    "DISENGAGE remained active after its turn ended");
                        }
                    }
                    if (observedTick == deadline) {
                        String diagnosis = "round=" + state.round() + " phase=" + state.phase()
                            + " current=" + state.current() + " player=" + player.getUUID()
                            + " zombie=" + zombie.getUUID() + " env=" + state.environmentRemaining()
                            + " results=" + service.lifecycle().results(started.id(), 0, 200).results().stream()
                                .map(OperationRecord.Result::reason).toList();
                        cleanup.run();
                        helper.assertTrue(false, "prototype did not finish five world-driven rounds: " + diagnosis);
                    }
                } catch (RuntimeException | AssertionError error) {
                    cleanup.run();
                    throw error;
                }
            });
        }
    }

    private static void canceledDeath(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.survival(helper);
        player.connection.markClientLoaded();
        BlockPos playerPos = helper.absolutePos(new BlockPos(1, 81, 1));
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        for (int x = (playerPos.getX() - 16) >> 4; x <= (playerPos.getX() + 16) >> 4; x++)
            for (int z = (playerPos.getZ() - 16) >> 4; z <= (playerPos.getZ() + 16) >> 4; z++)
                helper.getLevel().getChunk(x, z);
        Zombie zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(2, 81, 2));
        zombie.setTarget(player);
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        var state = startEncounter(helper, player);
        helper.assertTrue(state.id().equals(service.encounterOf(zombie.getUUID())), "death fixture needs a participating target");
        Consumer<LivingDeathEvent> cancel = event -> {
            if (event.getEntity() == zombie) {
                event.setCanceled(true);
                zombie.setHealth(1);
            }
        };
        NeoForge.EVENT_BUS.addListener(cancel);
        try {
            zombie.setHealth(1);
            var source = helper.getLevel().damageSources().source(TacticalDamageContext.DAMAGE_TYPE, player);
            TacticalDamageContext.hurt(helper.getLevel(), zombie, source, 10);
            service.lifecycle().confirmPendingDeaths();
            helper.assertTrue(service.encounterOf(zombie.getUUID()) != null,
                "a canceled death event released a surviving member");
        } finally {
            NeoForge.EVENT_BUS.unregister(cancel);
        }
        try {
            var source = helper.getLevel().damageSources().source(TacticalDamageContext.DAMAGE_TYPE, player);
            TacticalDamageContext.hurt(helper.getLevel(), zombie, source, 10);
            helper.assertTrue(!zombie.isAlive(), "authorized second hit did not kill the target");
            service.lifecycle().confirmPendingDeaths();
            helper.assertTrue(service.encounterOf(zombie.getUUID()) == null,
                "confirmed death retained formal membership");
        } finally {
            service.lifecycle().stop(state.id());
        }
        helper.succeed();
    }

    private static void movementLeaseExit(GameTestHelper helper) {
        helper.runAtTickTime(50, () -> {
            ServerPlayer player = TestPlayers.survival(helper);
            player.connection.markClientLoaded();
            for (int teleportId = 0; teleportId < 4; teleportId++)
                player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(teleportId));
            BlockPos pos = helper.absolutePos(new BlockPos(22001, 121, 1));
            player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
            player.connection.resetPosition();
            for (int x = (pos.getX() - 32) >> 4; x <= (pos.getX() + 32) >> 4; x++)
                for (int z = (pos.getZ() - 32) >> 4; z <= (pos.getZ() + 32) >> 4; z++)
                    helper.getLevel().getChunk(x, z);
            for (int x = 22000; x <= 22004; x++) for (int z = 0; z <= 4; z++)
                helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 120, z)), Blocks.STONE.defaultBlockState());
            Zombie zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(22002, 121, 2));
            EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
            for (int scenario = 0; scenario < 3; scenario++) {
                boolean stop = scenario == 0;
                boolean special = scenario == 2;
                if (!zombie.isAlive() || zombie.isRemoved())
                    zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(22002, 121, 2));
                BlockPos zombiePos = helper.absolutePos(new BlockPos(22002, 121, 2));
                zombie.setPos(zombiePos.getX() + 0.5, zombiePos.getY(), zombiePos.getZ() + 0.5);
                zombie.setHealth(zombie.getMaxHealth());
                zombie.setTarget(player);
                StateView state = startEncounter(helper, player);
                helper.assertTrue(state.members().containsKey(zombie.getUUID()),
                    "hostile movement fixture target did not join, scenario " + scenario);
                if (scenario == 0) {
                    helper.assertTrue(MinecraftCombatRuntime.isPlayerMovementPaused(player),
                        "rotation fixture must have no movement lease");
                    Vec3 stationary = player.position();
                    int movement = state.members().get(player.getUUID()).movementTicks();
                    player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Rot(120, 25, false, true));
                    helper.assertTrue(player.getYRot() == 120 && player.getXRot() == 25,
                        "movement gate discarded a valid look packet");
                    helper.assertTrue(player.position().equals(stationary), "look packet moved player");
                    player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.PosRot(
                        stationary.add(2, 1, 0), -170, -30, false, true));
                    helper.assertTrue(player.getYRot() == -170 && player.getXRot() == -30,
                        "position rejection discarded the packet's independent rotation");
                    helper.assertTrue(player.position().equals(stationary), "look packet bypassed movement gate");
                    player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(
                        Double.POSITIVE_INFINITY, stationary.y, stationary.z, false, true));
                    helper.assertTrue(player.position().equals(stationary), "infinite position bypassed movement gate");
                    helper.assertTrue(service.state(state.id()).members().get(player.getUUID()).movementTicks() == movement,
                        "rotation consumed tactical movement");
                    for (int teleportId = 0; teleportId < 8; teleportId++)
                        player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(teleportId));
                    CursorFacingChecks.verify(helper, player);
                }
                for (int turn = 0; turn < state.members().size() && !player.getUUID().equals(state.current()); turn++) {
                    service.combat().endCurrentTurn(state.id(), UUID.randomUUID(), state.version());
                    state = service.state(state.id());
                }
                helper.assertTrue(player.getUUID().equals(state.current()),
                    "movement fixture player turn unavailable in scenario " + scenario + ": " + state);
                service.combat().attack(player, zombie.getUUID(), UUID.randomUUID(), state.version());
                state = service.state(state.id());
                if (!player.getUUID().equals(state.current())) {
                    service.combat().endCurrentTurn(state.id(), UUID.randomUUID(), state.version());
                    state = service.state(state.id());
                }
                if (special) {
                    player.getAbilities().flying = true;
                    boolean denied = false;
                    try {
                        service.movement().beginPlayerMove(player, UUID.randomUUID(), state.version());
                    } catch (IllegalStateException expected) {
                        denied = true;
                    }
                    helper.assertTrue(denied, "flying player received an ordinary movement lease");
                    player.getAbilities().flying = false;
                }
                UUID moveId = UUID.randomUUID();
                service.movement().beginPlayerMove(player, moveId, state.version());
                if (scenario == 1) player.applyPostImpulseGraceTime(40);
                player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(
                    new Input(true, false, false, false, false, false, false)));
                Vec3 before = player.position();
                player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(
                    before.x + 0.2, before.y, before.z, true, false));
                helper.assertTrue(player.position().distanceToSqr(before) > 1.0E-10,
                    "lease exit test did not accept vanilla movement");
                if (special) {
                    player.getAbilities().flying = true;
                    Vec3 proposed = player.position();
                    helper.assertFalse(service.movement().preparePlayerMovePacket(player,
                        new ServerboundMovePlayerPacket.Pos(proposed.x + 0.2,
                            proposed.y, proposed.z, true, false), false),
                        "special movement packet used an ordinary movement lease");
                    helper.assertFalse(service.movement().hasPlayerMoveLease(player.getUUID()),
                        "special movement state did not release the ordinary movement lease");
                    player.getAbilities().flying = false;
                }
                if (stop) {
                    // A server position correction in the same tick makes the packet's
                    // active share unprovable, so closing the lease must not charge it.
                    Vec3 beforeCorrection = player.position();
                    player.setPos(beforeCorrection.x + 0.1, beforeCorrection.y, beforeCorrection.z);
                    service.movement().observePlayerMovePacket(player, beforeCorrection, true,
                        player.onGround(), player.isInWater(), true);
                    Vec3 inside = player.position();
                    player.setPos(inside.x + 64, inside.y, inside.z);
                    service.lifecycle().reconcileMemberLocations();
                    helper.assertTrue(state.id().equals(service.encounterOf(player.getUUID())),
                        "crossing the field removed encounter membership");
                    helper.assertTrue(service.movement().hasPlayerMoveLease(player.getUUID()),
                        "crossing the field revoked an otherwise valid movement lease");
                    player.setPos(inside.x, inside.y, inside.z);
                }
                if (stop) service.lifecycle().stop(state.id());
                else {
                    service.lifecycle().leave(zombie.getUUID());
                    service.lifecycle().leave(player.getUUID());
                }
                helper.assertFalse(service.movement().hasPlayerMoveLease(player.getUUID()),
                    "lease survived stop or leave");
                int charged = service.lifecycle().results(state.id(), 0, 100).results().stream()
                    .filter(result -> result.snapshot().operationId().equals(moveId))
                    .mapToInt(OperationRecord.Result::actualMovementTicks).sum();
                helper.assertTrue(charged == (stop || special ? 0 : 1),
                    "mixed correction, special mode or ordinary move had the wrong charge in scenario "
                        + scenario + ": " + charged);
            }
            helper.succeed();
        });
    }

    private static void prototypeZombieNavigation(GameTestHelper helper) {
        class NavigationProbe {
            ServerPlayer player;
            BlockPos playerPos;
            Zombie zombie;
            EncounterRuntime service;
            UUID encounterId;
            Vec3 initial;
            boolean completed;
            final java.util.List<String> transitions = new java.util.ArrayList<>();
            String lastState;

            void release() {
                if (encounterId != null) service.lifecycle().stop(encounterId);
                if (zombie != null) zombie.discard();
                if (playerPos != null)
                    for (int chunkX = (playerPos.getX() - 32) >> 4;
                         chunkX <= (playerPos.getX() + 32) >> 4; chunkX++)
                        for (int chunkZ = (playerPos.getZ() - 32) >> 4;
                             chunkZ <= (playerPos.getZ() + 32) >> 4; chunkZ++)
                            helper.getLevel().setChunkForced(chunkX, chunkZ, false);
            }
        }
        NavigationProbe probe = new NavigationProbe();
        int arenaX = 12000;
        int arenaY = 141;
        helper.runAtTickTime(30, () -> {
            probe.player = TestPlayers.survival(helper);
            // Give this concurrent GameTest its own arena, including the final region margin.
            probe.playerPos = helper.absolutePos(new BlockPos(arenaX + 1, arenaY, 1));
            probe.player.teleportTo(probe.playerPos.getX() + 0.5, probe.playerPos.getY(),
                probe.playerPos.getZ() + 0.5);
            for (int chunkX = (probe.playerPos.getX() - 32) >> 4;
                 chunkX <= (probe.playerPos.getX() + 32) >> 4; chunkX++)
                for (int chunkZ = (probe.playerPos.getZ() - 32) >> 4;
                     chunkZ <= (probe.playerPos.getZ() + 32) >> 4; chunkZ++) {
                    helper.getLevel().getChunk(chunkX, chunkZ);
                    helper.getLevel().setChunkForced(chunkX, chunkZ, true);
                }
            for (int x = arenaX + 1; x <= arenaX + 12; x++)
                for (int z = 1; z <= 3; z++) {
                    helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY - 1, z)),
                        Blocks.STONE.defaultBlockState());
                    helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY, z)),
                        Blocks.AIR.defaultBlockState());
                    helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY + 1, z)),
                        Blocks.AIR.defaultBlockState());
                }
            probe.zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(arenaX + 2, arenaY, 2));
        });
        helper.startSequence().thenIdle(32).thenWaitUntil(() -> {
            helper.assertTrue(probe.zombie != null && helper.getLevel().getEntitiesOfClass(Zombie.class,
                probe.player.getBoundingBox().inflate(8)).contains(probe.zombie),
                "navigation fixture is not yet visible in native discovery");
            for (int x = arenaX + 1; x <= arenaX + 12; x++)
                helper.assertTrue(helper.getLevel().isPositionEntityTicking(helper.absolutePos(new BlockPos(x, arenaY, 2))),
                    "navigation destination entity section is not yet ticking");
        }).thenExecute(() -> {
            probe.service = ServerRuntime.encounters(helper.getLevel().getServer());
            try {
                helper.assertTrue(!probe.zombie.isRemoved()
                        && helper.getLevel().getEntity(probe.zombie.getUUID()) == probe.zombie,
                    "navigation fixture Zombie disappeared before discovery: zombie="
                        + probe.zombie.position() + " player=" + probe.player.position()
                        + " removal=" + probe.zombie.getRemovalReason());
                probe.zombie.setTarget(probe.player);
                var state = startEncounter(helper, probe.player);
                probe.encounterId = state.id();
                helper.assertTrue(state.members().containsKey(probe.zombie.getUUID()),
                    "native discovery omitted the navigation fixture Zombie");
                for (int turns = 0; turns < state.members().size() && !probe.player.getUUID().equals(state.current()); turns++) {
                    helper.assertTrue(state.phase() != EncounterPhase.ENVIRONMENT, "navigation fixture reached environment before player");
                    probe.service.combat().endCurrentTurn(state.id(), UUID.randomUUID(), state.version());
                    state = probe.service.state(state.id());
                }
                helper.assertTrue(probe.player.getUUID().equals(state.current()), "navigation fixture player turn unavailable");
                probe.service.combat().attack(probe.player, probe.zombie.getUUID(),
                    UUID.randomUUID(), state.version());
                BlockPos distant = helper.absolutePos(new BlockPos(arenaX + 10, arenaY, 2));
                probe.zombie.setPos(distant.getX() + 0.5, distant.getY(), distant.getZ() + 0.5);
                helper.assertTrue(probe.service.state(state.id()).members().containsKey(probe.zombie.getUUID()),
                    "navigation fixture lost membership while moving to its loaded starting position");
                probe.zombie.setOnGround(true);
                probe.zombie.setTarget(probe.player);
                var active = probe.service.state(state.id());
                helper.assertTrue(active.phase() == EncounterPhase.ACTIVE,
                    "legal candidate attack did not open an active encounter");
                if (probe.player.getUUID().equals(active.current()))
                    probe.service.combat().endTurn(state.id(), probe.player, UUID.randomUUID(), active.version());
                probe.initial = probe.zombie.position();
                probe.transitions.add("setup=" + probe.service.state(state.id()));
            } catch (RuntimeException | Error failure) {
                probe.release();
                throw failure;
            }
        });
        for (int tick = 40; tick <= 150; tick++) {
            final int observedTick = tick;
            helper.runAtTickTime(tick, () -> {
                    if (probe.completed) return;
                    if (probe.initial == null) return;
                    var observed = probe.service.state(probe.encounterId);
                    String signature = observed.phase() + ":" + observed.current() + ":" + observed.members().keySet();
                    if (!signature.equals(probe.lastState)) {
                        probe.lastState = signature;
                        if (probe.transitions.size() < 16) probe.transitions.add(observedTick + "=" + signature);
                    }
                    if (probe.service.movement().hasMobMoveLease(probe.zombie.getUUID())) {
                        var control = AuthorityProjection.actor(probe.zombie);
                        helper.assertTrue(ActorControlPolicy.nativeMovement(control).allowed()
                            && !ActorControlPolicy.autonomousDecision(control).allowed()
                            && !ActorControlPolicy.activeUse(control).allowed(),
                            "movement lease authorized autonomous decisions or item use");
                    }
                    boolean moved = probe.initial.distanceToSqr(probe.zombie.position()) > 0.01;
                    boolean charged = probe.service.lifecycle().results(probe.encounterId, 0, 100).results().stream()
                        .anyMatch(result -> result.snapshot().kind() == OperationRecord.Kind.MOVE
                            && result.snapshot().owner().equals(probe.zombie.getUUID())
                            && result.actualMovementTicks() > 0);
                    if (!(moved && charged) && observedTick < 150) return;
                    probe.completed = true;
                    try {
                        helper.assertTrue(moved && charged,
                            "Zombie did not travel through vanilla navigation during its leased turn: initial="
                                + probe.initial + " current=" + probe.zombie.position() + " player=" + probe.player.position()
                                + " phase=" + probe.service.state(probe.encounterId).phase() + " currentActor="
                                + probe.service.state(probe.encounterId).current() + " navDone="
                                + probe.zombie.getNavigation().isDone() + " leased="
                                + probe.service.movement().hasMobMoveLease(probe.zombie.getUUID()) + " results="
                                + probe.service.lifecycle().results(probe.encounterId, 0, 100).results().stream()
                                    .map(OperationRecord.Result::reason).toList() + " transitions=" + probe.transitions
                                + " zombieAlive=" + probe.zombie.isAlive() + " removal=" + probe.zombie.getRemovalReason()
                                + " playerAlive=" + probe.player.isAlive());
                        helper.succeed();
                    } finally {
                        probe.release();
                    }
            });
        }
    }

    private static void mobUnknownRevokesLease(GameTestHelper helper) {
        class WaterProbe {
            BlockPos playerPos;
            ServerPlayer player;
            Zombie zombie;
            EncounterRuntime service;
            UUID encounterId;
            int terminalTick = -1;
            int bodyTicks;
            int resultCount;
            Vec3 stoppedAt;
            boolean completed;

            void release() {
                if (encounterId != null) service.lifecycle().stop(encounterId);
                if (playerPos != null)
                    for (int chunkX = (playerPos.getX() - 32) >> 4;
                         chunkX <= (playerPos.getX() + 32) >> 4; chunkX++)
                        for (int chunkZ = (playerPos.getZ() - 32) >> 4;
                             chunkZ <= (playerPos.getZ() + 32) >> 4; chunkZ++)
                            helper.getLevel().setChunkForced(chunkX, chunkZ, false);
            }
        }
        WaterProbe probe = new WaterProbe();
        helper.runAtTickTime(50, () -> {
            int arenaX = 0;
            int arenaY = 181;
            probe.player = TestPlayers.survival(helper);
            probe.playerPos = helper.absolutePos(new BlockPos(arenaX + 1, arenaY, 1));
            probe.player.teleportTo(probe.playerPos.getX() + 0.5, probe.playerPos.getY(),
                probe.playerPos.getZ() + 0.5);
            for (int chunkX = (probe.playerPos.getX() - 32) >> 4;
                 chunkX <= (probe.playerPos.getX() + 32) >> 4; chunkX++)
                for (int chunkZ = (probe.playerPos.getZ() - 32) >> 4;
                     chunkZ <= (probe.playerPos.getZ() + 32) >> 4; chunkZ++) {
                    helper.getLevel().getChunk(chunkX, chunkZ);
                    helper.getLevel().setChunkForced(chunkX, chunkZ, true);
                }
            try {
                for (int x = arenaX; x <= arenaX + 12; x++) for (int z = 0; z <= 4; z++) {
                    helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY - 1, z)),
                        Blocks.STONE.defaultBlockState());
                    helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY, z)),
                        Blocks.AIR.defaultBlockState());
                    helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, arenaY + 1, z)),
                        Blocks.AIR.defaultBlockState());
                }
                BlockPos water = helper.absolutePos(new BlockPos(arenaX + 10, arenaY, 2));
                helper.getLevel().setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
                probe.zombie = helper.spawn(EntityType.DROWNED, new BlockPos(arenaX + 2, arenaY, 2));
            } catch (RuntimeException | Error failure) {
                probe.release();
                throw failure;
            }
        });
        helper.startSequence().thenIdle(51).thenWaitUntil(() -> {
            helper.assertTrue(probe.zombie != null && helper.getLevel().getEntitiesOfClass(Zombie.class,
                probe.player.getBoundingBox().inflate(8)).contains(probe.zombie),
                "water fixture is waiting for native entity discovery");
        }).thenExecute(() -> {
            try {
                var water = helper.absolutePos(new BlockPos(10, 181, 2));
                probe.service = ServerRuntime.encounters(helper.getLevel().getServer());
                probe.zombie.setTarget(probe.player);
                var state = startEncounter(helper, probe.player);
                probe.encounterId = state.id();
                helper.assertTrue(state.members().containsKey(probe.zombie.getUUID()), "water fixture zombie missing from encounter");
                for (int turn = 0; turn < state.members().size() && !probe.player.getUUID().equals(state.current()); turn++) {
                    helper.assertTrue(state.phase() != EncounterPhase.ENVIRONMENT, "water fixture missed player turn");
                    probe.service.combat().endCurrentTurn(state.id(), UUID.randomUUID(), state.version());
                    state = probe.service.state(state.id());
                }
                helper.assertTrue(probe.player.getUUID().equals(state.current()), "water fixture player turn unavailable");
                probe.service.combat().attack(probe.player, probe.zombie.getUUID(),
                    UUID.randomUUID(), state.version());
                probe.zombie.setPos(water.getX() + 0.5, water.getY(), water.getZ() + 0.5);
                probe.zombie.setOnGround(true);
                probe.zombie.setTarget(probe.player);
                var active = probe.service.state(state.id());
                helper.assertTrue(active.phase() == EncounterPhase.ACTIVE,
                    "legal candidate attack did not open the water-step encounter");
                if (probe.player.getUUID().equals(active.current()))
                    probe.service.combat().endTurn(state.id(), probe.player, UUID.randomUUID(), active.version());
            } catch (RuntimeException | Error failure) {
                probe.release();
                throw failure;
            }
        });
        for (int tick = 53; tick <= 115; tick++) {
            final int observedTick = tick;
            helper.runAtTickTime(tick, () -> {
                if (probe.completed || probe.encounterId == null) return;
                try {
                    if (probe.terminalTick < 0) {
                        if (probe.service.movement().hasMobMoveLease(probe.zombie.getUUID()))
                            probe.service.movement().underreserveNextMobStepForGameTest(probe.zombie.getUUID());
                        var results = probe.service.lifecycle().results(probe.encounterId, 0, 100).results();
                        var unknown = results.stream()
                            .filter(result -> result.snapshot().kind() == OperationRecord.Kind.MOVE
                                && result.snapshot().owner().equals(probe.zombie.getUUID())
                                && result.outcome() == OperationRecord.Outcome.UNKNOWN).toList();
                        if (unknown.isEmpty()) {
                            helper.assertTrue(observedTick < 110,
                                "real water step did not produce UNKNOWN: "
                                    + results.stream().map(OperationRecord.Result::reason).toList()
                                    + " phase=" + probe.service.state(probe.encounterId).phase()
                                    + " current=" + probe.service.state(probe.encounterId).current()
                                    + " water=" + probe.zombie.isInWater()
                                    + " leased=" + probe.service.movement().hasMobMoveLease(probe.zombie.getUUID())
                                    + " bodyTicks=" + probe.zombie.tickCount);
                            return;
                        }
                        helper.assertTrue(unknown.size() == 1
                                && unknown.getFirst().reason().contains("reserved=0 observed=1")
                                && unknown.getFirst().reason().contains("delta=(")
                                && unknown.getFirst().reason().contains("remaining="
                                    + probe.service.state(probe.encounterId).members()
                                        .get(probe.zombie.getUUID()).movementTicks()
                                    + " pathOwned=true"),
                            "water step UNKNOWN lacked actual displacement evidence: " + unknown);
                        helper.assertFalse(probe.service.movement().hasMobMoveLease(probe.zombie.getUUID()),
                            "terminal UNKNOWN retained the Mob movement lease");
                        helper.assertTrue(!probe.service.world().isEntitySimulationPaused(probe.zombie)
                                && !probe.service.movement().hasMobMoveLease(probe.zombie.getUUID()),
                            "terminal Mob lease did not separate body maintenance from active control");
                        probe.service.movement().noteMobTick(probe.zombie.getUUID());
                        probe.bodyTicks = probe.zombie.tickCount;
                        probe.stoppedAt = probe.zombie.position();
                        probe.resultCount = results.size();
                        probe.terminalTick = observedTick;
                    } else if (observedTick >= probe.terminalTick + 3) {
                        helper.assertTrue(probe.zombie.tickCount > probe.bodyTicks
                                && !probe.service.movement().hasMobMoveLease(probe.zombie.getUUID())
                                && probe.zombie.getNavigation().isDone(),
                            "terminal lease retained navigation or blocked body maintenance");
                        helper.assertTrue(probe.service.lifecycle().results(probe.encounterId, 0, 100)
                                .results().size() == probe.resultCount,
                            "terminal lease emitted a duplicate result after revocation");
                        probe.completed = true;
                        helper.succeed();
                        probe.release();
                    }
                } catch (RuntimeException | Error failure) {
                    probe.completed = true;
                    probe.release();
                    throw failure;
                }
            });
        }
    }

    private static void prototypeEnvironmentLoop(GameTestHelper helper) {
        helper.runAtTickTime(24, () -> {
            ServerPlayer player = TestPlayers.survival(helper);
            player.connection.markClientLoaded();
            BlockPos playerPos = helper.absolutePos(new BlockPos(1, 1, 1));
            player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
            for (int chunkX = (playerPos.getX() - 32) >> 4; chunkX <= (playerPos.getX() + 32) >> 4; chunkX++)
                for (int chunkZ = (playerPos.getZ() - 32) >> 4; chunkZ <= (playerPos.getZ() + 32) >> 4; chunkZ++)
                    helper.getLevel().getChunk(chunkX, chunkZ);
            Zombie zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(2, 1, 2));
            zombie.setTarget(player);
            EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
            var created = startEncounter(helper, player);
            // The environment step requires every sampled region chunk to have a block-ticking ticket.
            EncounterRegion region = created.region();
            int minChunkX = Math.floorDiv((int) Math.floor(region.discovery().minX() - region.radius()), 16);
            int maxChunkX = Math.floorDiv((int) Math.floor(region.discovery().maxX() + region.radius()), 16);
            int minChunkZ = Math.floorDiv((int) Math.floor(region.discovery().minZ() - region.radius()), 16);
            int maxChunkZ = Math.floorDiv((int) Math.floor(region.discovery().maxZ() + region.radius()), 16);
            for (int x = minChunkX; x <= maxChunkX; x++)
                for (int z = minChunkZ; z <= maxChunkZ; z++)
                    helper.getLevel().setChunkForced(x, z, true);
            float healthBeforeExternal = zombie.getHealth();
            helper.assertTrue(created.members().containsKey(zombie.getUUID())
                    && created.id().equals(service.encounterOf(zombie.getUUID())),
                "environment fixture did not enroll its adjacent zombie: " + created.members().keySet());
            zombie.hurtServer(helper.getLevel(), helper.getLevel().damageSources().generic(), 3);
            helper.assertTrue(zombie.getHealth() == healthBeforeExternal,
                "unsupported external damage changed a prototype member");
            BlockPos lamp = helper.absolutePos(new BlockPos(2, 1, 3));
            helper.getLevel().setBlockAndUpdate(lamp,
                Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
            helper.getLevel().getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP,
                lamp, helper.getLevel().getGameTime() + 1, TickPriority.NORMAL, 1));
            helper.runAtTickTime(26, () -> {
                helper.assertTrue(helper.getLevel().getBlockState(lamp).getValue(RedstoneLampBlock.LIT),
                    "prototype member phase did not hold a due scheduled block tick");
                for (int i = 0; i < 3 && service.state(created.id()).phase() != EncounterPhase.ENVIRONMENT; i++) {
                    var state = service.state(created.id());
                    service.combat().endCurrentTurn(created.id(), UUID.randomUUID(), state.version());
                }
                var environment = service.state(created.id());
                helper.assertTrue(environment.phase() == EncounterPhase.ENVIRONMENT,
                    "member turns did not enter environment phase");
                int budget = environment.environmentRemaining();
                helper.runAtTickTime(29, () -> {
                    try {
                        var stepped = service.state(created.id());
                        helper.assertFalse(helper.getLevel().getBlockState(lamp).getValue(RedstoneLampBlock.LIT),
                            "authorized environment step did not run the held vanilla block tick; budget="
                                + stepped.environmentRemaining() + " expected=" + (budget - 1));
                        helper.assertTrue(stepped.environmentRemaining() < budget,
                            "environment budget was not charged after real world simulation");
                        helper.succeed();
                    } finally {
                        service.lifecycle().stop(created.id());
                        zombie.discard();
                        for (int x = minChunkX; x <= maxChunkX; x++)
                            for (int z = minChunkZ; z <= maxChunkZ; z++)
                                helper.getLevel().setChunkForced(x, z, false);
                    }
                });
            });
        });
    }

    private static void scheduledTickHold(GameTestHelper helper) {
        var level = helper.getLevel();
        var service = ServerRuntime.encounters(level.getServer());
        class Fixture {
            final java.util.Set<Long> forced = new java.util.HashSet<>();
            ServerPlayer player;
            Zombie zombie;
            UUID encounter;
            final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> originals = new java.util.LinkedHashMap<>();

            void place(BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                originals.putIfAbsent(pos, level.getBlockState(pos));
                level.setBlockAndUpdate(pos, state);
            }

            void close() {
                try {
                    var owner = encounter != null || player == null ? encounter : service.encounterOf(player.getUUID());
                    if (owner != null) service.lifecycle().stop(owner);
                } finally {
                    try {
                        if (zombie != null) zombie.discard();
                        if (player != null) level.getServer().getPlayerList().remove(player);
                        originals.forEach(level::setBlockAndUpdate);
                    } finally {
                        for (var key : forced) {
                            var chunk = net.minecraft.world.level.ChunkPos.unpack(key);
                            level.setChunkForced(chunk.x(), chunk.z(), false);
                        }
                    }
                }
            }

            void at(int tick, Runnable step) {
                helper.runAtTickTime(tick, () -> {
                    try { step.run(); }
                    catch (RuntimeException | Error failure) {
                        try { close(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                        throw failure;
                    }
                });
            }
        }
        var fixture = new Fixture();
        fixture.at(24, () -> {
            ServerPlayer player = fixture.player = TestPlayers.creative(helper);
            player.connection.markClientLoaded();
            BlockPos playerPos = helper.absolutePos(new BlockPos(1, 1, 1));
            player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
            for (int chunkX = (playerPos.getX() - 16) >> 4; chunkX <= (playerPos.getX() + 16) >> 4; chunkX++)
                for (int chunkZ = (playerPos.getZ() - 16) >> 4; chunkZ <= (playerPos.getZ() + 16) >> 4; chunkZ++) {
                    helper.getLevel().getChunk(chunkX, chunkZ);
                    if (level.setChunkForced(chunkX, chunkZ, true)) fixture.forced.add(net.minecraft.world.level.ChunkPos.pack(chunkX, chunkZ));
                }
            fixture.zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(2, 1, 2));
            BlockPos preexisting = helper.absolutePos(new BlockPos(2, 1, 4));
            fixture.place(preexisting,
                Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
            helper.getLevel().getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP,
                preexisting, helper.getLevel().getGameTime() + 1, TickPriority.NORMAL, 0));
            var preexistingChunk = helper.getLevel().getChunkAt(preexisting);
            preexistingChunk.tryMarkSaved();
            var state = startEncounter(helper, player);
            fixture.encounter = state.id();
            helper.assertTrue(preexistingChunk.isUnsaved(),
                "capturing an existing vanilla tick did not make its chunk eligible for saving");
            BlockPos inside = helper.absolutePos(new BlockPos(2, 1, 3));
            BlockPos outside = helper.absolutePos(new BlockPos(2, 25, 3));
            BlockPos fluid = helper.absolutePos(new BlockPos(5, 1, 5));
            fixture.place(inside,
                Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
            fixture.place(outside,
                Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
            for (Direction side : Direction.Plane.HORIZONTAL)
                fixture.place(fluid.relative(side), Blocks.STONE.defaultBlockState());
            fixture.place(fluid.below(), Blocks.STONE.defaultBlockState());
            fixture.place(fluid, Blocks.WATER.defaultBlockState());
            long due = helper.getLevel().getGameTime() + 1;
            var insideChunk = helper.getLevel().getChunkAt(inside);
            insideChunk.tryMarkSaved();
            helper.getLevel().getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP,
                inside, due, TickPriority.NORMAL, 1));
            helper.assertTrue(insideChunk.isUnsaved(),
                "moving a tick into held ownership did not make its chunk eligible for saving");
            helper.getLevel().getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP,
                outside, due, TickPriority.NORMAL, 2));
            helper.getLevel().getFluidTicks().schedule(new ScheduledTick<>(Fluids.WATER,
                fluid, due, TickPriority.HIGH, 3));
            fixture.at(26, () -> {
                helper.assertTrue(helper.getLevel().getBlockState(preexisting).getValue(RedstoneLampBlock.LIT),
                    "vanilla tick captured at encounter creation ran during the paused phase: initial=" + state.phase()
                        + " current=" + service.state(state.id()).phase() + " domain=" + service.world().encounterAtBlock(helper.getLevel(), preexisting)
                        + " expected=" + state.id() + " held=" + helper.getLevel().getBlockTicks().hasScheduledTick(preexisting, Blocks.REDSTONE_LAMP));
                helper.assertTrue(helper.getLevel().getBlockState(inside).getValue(RedstoneLampBlock.LIT),
                    "regional scheduled block tick ran during paused member phase");
                helper.assertFalse(helper.getLevel().getBlockState(outside).getValue(RedstoneLampBlock.LIT),
                    "outside scheduled block tick was paused: inRegion="
                        + state.region().containsBlock(outside.getX(), outside.getY(), outside.getZ())
                        + " queued=" + helper.getLevel().getBlockTicks()
                            .hasScheduledTick(outside, Blocks.REDSTONE_LAMP)
                        + " blockTicking=" + helper.getLevel().shouldTickBlocksAt(outside)
                        + " gameTime=" + helper.getLevel().getGameTime());
                helper.assertTrue(helper.getLevel().getBlockTicks().hasScheduledTick(inside, Blocks.REDSTONE_LAMP),
                    "held tick disappeared from hasScheduledTick query");
                helper.assertTrue(helper.getLevel().getFluidTicks().hasScheduledTick(fluid, Fluids.WATER),
                    "regional scheduled fluid tick was not held");
                int heldCount = helper.getLevel().getBlockTicks().count();
                helper.getLevel().getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP,
                    inside, helper.getLevel().getGameTime() + 40, TickPriority.LOW, 40));
                helper.assertTrue(helper.getLevel().getBlockTicks().count() == heldCount,
                    "duplicate position/type was accepted while the first tick was held");
                var area = new net.minecraft.world.level.levelgen.structure.BoundingBox(
                    inside.getX(), inside.getY(), inside.getZ(),
                    inside.getX(), inside.getY(), inside.getZ());
                BlockPos copied = inside.east();
                helper.getLevel().getBlockTicks().copyArea(area, new net.minecraft.core.Vec3i(1, 0, 0));
                helper.assertTrue(helper.getLevel().getBlockTicks().hasScheduledTick(copied, Blocks.REDSTONE_LAMP),
                    "copyArea omitted the held source tick");
                helper.assertFalse(helper.getLevel().getBlockTicks().hasScheduledTick(copied.east(), Blocks.REDSTONE_LAMP),
                    "copyArea copied a tick it had just generated");
                helper.getLevel().getBlockTicks().clearArea(new net.minecraft.world.level.levelgen.structure.BoundingBox(
                    copied.getX(), copied.getY(), copied.getZ(),
                    copied.getX(), copied.getY(), copied.getZ()));
                helper.assertFalse(helper.getLevel().getBlockTicks().hasScheduledTick(copied, Blocks.REDSTONE_LAMP),
                    "clearArea retained a copied held tick");
                helper.assertTrue(helper.getLevel().getChunkAt(inside)
                    .getTicksForSerialization(helper.getLevel().getGameTime()).blocks().stream()
                    .anyMatch(tick -> tick.pos().equals(inside) && tick.type() == Blocks.REDSTONE_LAMP
                        && tick.delay() == 1),
                    "chunk serialization omitted the held scheduled tick");
                helper.assertTrue(helper.getLevel().getChunkAt(inside)
                    .getTicksForSerialization(helper.getLevel().getGameTime()).blocks().stream()
                    .filter(tick -> tick.pos().equals(inside) && tick.type() == Blocks.REDSTONE_LAMP)
                    .count() == 1 && helper.getLevel().getBlockTicks().count() == heldCount,
                    "repeated serialization changed live held ownership");
                helper.assertTrue(helper.getLevel().getChunkAt(fluid)
                    .getTicksForSerialization(helper.getLevel().getGameTime()).fluids().stream()
                    .anyMatch(tick -> tick.pos().equals(fluid) && tick.type() == Fluids.WATER),
                    "chunk serialization omitted the held fluid tick");
                // Exercise the same fixed-version unregister/register seam used by actual chunk
                // unload and load. This remains an in-memory lifecycle check, not disk recovery.
                insideChunk.unregisterTickContainerFromLevel(helper.getLevel());
                try {
                    helper.assertFalse(helper.getLevel().getBlockTicks().hasScheduledTick(inside, Blocks.REDSTONE_LAMP),
                        "unregistered chunk left a held tick in the level queue");
                    helper.assertTrue(insideChunk.getTicksForSerialization(helper.getLevel().getGameTime())
                        .blocks().stream().filter(tick -> tick.pos().equals(inside)
                            && tick.type() == Blocks.REDSTONE_LAMP).count() == 1,
                        "unload transfer duplicated or lost the scheduled block tick");
                } finally {
                    insideChunk.registerTickContainerInLevel(helper.getLevel());
                }
                helper.assertTrue(helper.getLevel().getBlockTicks().hasScheduledTick(inside, Blocks.REDSTONE_LAMP)
                    && helper.getLevel().getBlockTicks().count() == heldCount,
                    "reload changed the single owner of the scheduled tick");
            });
            fixture.at(28, () -> {
                helper.assertTrue(helper.getLevel().getBlockState(inside).getValue(RedstoneLampBlock.LIT),
                    "reloaded scheduled tick ran before the paused encounter advanced");
                helper.assertTrue(helper.getLevel().getBlockTicks().hasScheduledTick(inside, Blocks.REDSTONE_LAMP),
                    "reloaded scheduled tick was lost during paused recapture");
                service.lifecycle().reanchor(state.id());
                var anchored = service.state(state.id());
                service.lifecycle().reanchor(state.id());
                helper.assertTrue(service.state(state.id()).version() == anchored.version()
                    && service.state(state.id()).region().version() == anchored.region().version(),
                    "unchanged field invalidated rule or region revision");
                Vec3 loadedPosition = player.position();
                player.setPos(player.getX() + 100000, player.getY(), player.getZ());
                service.lifecycle().reanchor(state.id());
                helper.assertTrue(service.state(state.id()).equals(anchored)
                    && RegionalScheduledTicks.isHeld(helper.getLevel().getBlockTicks(), inside, Blocks.REDSTONE_LAMP),
                    "failed sampling partially committed the field or released a held tick");
                player.setPos(loadedPosition.x, loadedPosition.y, loadedPosition.z);
                player.setPos(player.getX(), player.getY() + 40, player.getZ());
                service.lifecycle().reanchor(state.id());
                helper.assertTrue(service.state(state.id()).region().version() == anchored.region().version() + 1
                    && service.state(state.id()).members().equals(anchored.members())
                    && service.state(state.id()).environmentRemaining() == anchored.environmentRemaining(),
                    "reanchor changed resources or did not update the field once");
                helper.assertFalse(RegionalScheduledTicks.isHeld(helper.getLevel().getBlockTicks(), inside, Blocks.REDSTONE_LAMP),
                    "departing field retained a scheduled tick under its old owner");
                helper.assertTrue(helper.getLevel().getChunkAt(inside)
                    .getTicksForSerialization(helper.getLevel().getGameTime()).blocks().stream()
                    .filter(tick -> tick.pos().equals(inside) && tick.type() == Blocks.REDSTONE_LAMP && tick.delay() == 1)
                    .count() == 1, "field release lost remaining delay or duplicated a tick");
                helper.assertTrue(helper.getLevel().getBlockTicks().hasScheduledTick(preexisting,
                    Blocks.REDSTONE_LAMP) && helper.getLevel().getBlockTicks().hasScheduledTick(inside,
                    Blocks.REDSTONE_LAMP), "encounter exit did not return held ticks to vanilla");
            });
            // GameTest callbacks may run before this world's scheduled queue in the same tick.
            fixture.at(32, () -> {
                helper.assertFalse(helper.getLevel().getBlockState(preexisting).getValue(RedstoneLampBlock.LIT),
                    "captured vanilla tick did not resume after the encounter ended: domain="
                        + service.world().encounterAtBlock(helper.getLevel(), preexisting)
                        + " queued=" + helper.getLevel().getBlockTicks().hasScheduledTick(preexisting, Blocks.REDSTONE_LAMP)
                        + " held=" + RegionalScheduledTicks.isHeld(helper.getLevel().getBlockTicks(), preexisting, Blocks.REDSTONE_LAMP)
                        + " ticking=" + helper.getLevel().shouldTickBlocksAt(preexisting)
                        + " powered=" + helper.getLevel().hasNeighborSignal(preexisting));
                helper.assertFalse(helper.getLevel().getBlockState(inside).getValue(RedstoneLampBlock.LIT),
                    "normal encounter exit did not return the held tick to vanilla");
                // A missing native queue container must not prevent other owners from releasing.
                BlockPos blocked = player.blockPosition();
                BlockPos releasable = blocked.offset(16, 0, 0);
                var queue = helper.getLevel().getBlockTicks();
                helper.getLevel().scheduleTick(blocked, Blocks.REDSTONE_LAMP, 9);
                helper.getLevel().scheduleTick(releasable, Blocks.REDSTONE_LAMP, 11);
                helper.assertTrue(RegionalScheduledTicks.isHeld(queue, blocked, Blocks.REDSTONE_LAMP)
                    && RegionalScheduledTicks.isHeld(queue, releasable, Blocks.REDSTONE_LAMP),
                    "release fault fixture did not capture both ticks");
                var containers = ((cc.sighs.tactiweave.platform.mixin.server.control.LevelTicksAccessor<net.minecraft.world.level.block.Block>) queue)
                    .tactiweave$containers();
                long chunk = net.minecraft.world.level.ChunkPos.pack(blocked);
                var missing = containers.remove(chunk);
                try {
                    boolean failed = false;
                    try { service.lifecycle().stop(state.id()); }
                    catch (IllegalStateException expected) { failed = true; }
                    helper.assertTrue(failed && service.lifecycle().recovering(state.id())
                        && service.encounterOf(player.getUUID()) == null,
                        "partial cleanup was reported as successful or retained rule membership");
                    helper.assertTrue(RegionalScheduledTicks.isHeld(queue, blocked, Blocks.REDSTONE_LAMP)
                        && !RegionalScheduledTicks.isHeld(queue, releasable, Blocks.REDSTONE_LAMP)
                        && queue.hasScheduledTick(releasable, Blocks.REDSTONE_LAMP),
                        "failed release lost its tick or skipped another chunk");
                } finally {
                    containers.put(chunk, missing);
                }
                service.lifecycle().tickDeadlines();
                service.lifecycle().stop(state.id());
                helper.assertFalse(service.lifecycle().recovering(state.id()), "cleanup retry stayed blocked");
                helper.assertTrue(helper.getLevel().getChunkAt(blocked)
                    .getTicksForSerialization(helper.getLevel().getGameTime()).blocks().stream()
                    .filter(tick -> tick.pos().equals(blocked) && tick.type() == Blocks.REDSTONE_LAMP && tick.delay() == 9)
                    .count() == 1, "cleanup retry duplicated a tick or changed its remaining delay");
                fixture.close();
                helper.succeed();
            });
        });
    }

    private static void tacticalShieldWear(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.creative(helper);
        player.connection.markClientLoaded();
        player.getAbilities().invulnerable = false;
        player.getAbilities().instabuild = false;
        ItemStack shield = new ItemStack(Items.SHIELD);
        BlocksAttacks originalBlocking = shield.get(DataComponents.BLOCKS_ATTACKS);
        helper.assertTrue(originalBlocking != null, "test shield has no blocking component");
        // Embedded mock players do not advance item-use time. Keep every vanilla blocking
        // component value except the delay so getItemBlockingWith can become true.
        shield.set(DataComponents.BLOCKS_ATTACKS, new BlocksAttacks(0.0F,
            originalBlocking.disableCooldownScale(), originalBlocking.damageReductions(),
            originalBlocking.itemDamage(), originalBlocking.bypassedBy(),
            originalBlocking.blockSound(), originalBlocking.disableSound()));
        player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, shield);
        Zombie attacker = helper.spawn(EntityType.ZOMBIE, new BlockPos(2, 1, 2));
        attacker.setNoAi(true); // The fixture must not interrupt the timed blocking setup.
        player.startUsingItem(InteractionHand.OFF_HAND);
        helper.runAtTickTime(10, () -> {
            helper.assertTrue(player.getItemBlockingWith() != null,
                "shield never reached the vanilla blocking state: using=" + player.isUsingItem()
                    + " remaining=" + player.getUseItemRemainingTicks()
                    + " useItem=" + player.getUseItem()
                    + " offhand=" + player.getOffhandItem());
            var source = helper.getLevel().damageSources().source(TacticalDamageContext.DAMAGE_TYPE, attacker);
            Vec3 toward = attacker.position().subtract(player.position());
            float facingAttacker = (float) (Math.atan2(toward.z, toward.x) * 180.0 / Math.PI) - 90.0F;
            player.setYHeadRot(facingAttacker);
            int before = player.getOffhandItem().getDamageValue();
            float healthBefore = player.getHealth();
            var front = cc.sighs.tactiweave.platform.server.runtime.DamageHooks.hurtObserved(helper.getLevel(), player, source, 5,
                false, UUID.randomUUID());
            helper.assertTrue(front.accepted() && front.shieldWearCalled()
                && front.shieldBlockedContribution() > 0,
                "scoped tactical damage was rejected while blocking");
            helper.assertTrue(player.getOffhandItem().getDamageValue() > before,
                "accepted tactical damage skipped blocking shield durability");
            helper.assertTrue(Math.abs(healthBefore - player.getHealth() - 5) < 0.001F,
                "directional shield wear reduced tactical damage a second time");
            player.setYHeadRot(facingAttacker + 180.0F);
            int afterFrontHit = player.getOffhandItem().getDamageValue();
            var back = cc.sighs.tactiweave.platform.server.runtime.DamageHooks.hurtObserved(helper.getLevel(), player, source, 5,
                false, UUID.randomUUID());
            helper.assertTrue(back.accepted() && !back.shieldWearCalled(),
                "back-facing tactical damage was rejected");
            helper.assertTrue(player.getOffhandItem().getDamageValue() == afterFrontHit,
                "back-facing tactical damage wore the raised shield");
            player.stopUsingItem();
            int afterBlocking = player.getOffhandItem().getDamageValue();
            helper.assertTrue(TacticalDamageContext.hurt(helper.getLevel(), player, source, 5),
                "follow-up tactical damage was rejected after shield use ended");
            helper.assertTrue(player.getOffhandItem().getDamageValue() == afterBlocking,
                "a held but inactive shield lost durability");
            helper.succeed();
        });
    }

    private static void regionalEntityGate(GameTestHelper helper) {
        int arenaX = 12288;
        ServerPlayer player = TestPlayers.creative(helper);
        player.connection.markClientLoaded();
        BlockPos playerPos = helper.absolutePos(new BlockPos(arenaX + 1, 1, 1));
        for (int x = arenaX; x <= arenaX + 6; x++) for (int z = 0; z <= 6; z++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 0, z)),
                Blocks.STONE.defaultBlockState());
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        player.addEffect(new MobEffectInstance(MobEffects.SPEED, 100));
        int effectDuration = player.getEffect(MobEffects.SPEED).getDuration();
        for (int chunkX = (playerPos.getX() - 16) >> 4; chunkX <= (playerPos.getX() + 24) >> 4; chunkX++) {
            for (int chunkZ = (playerPos.getZ() - 16) >> 4; chunkZ <= (playerPos.getZ() + 16) >> 4; chunkZ++) {
                helper.getLevel().getChunk(chunkX, chunkZ);
            }
        }
        int arenaMinChunkX = (playerPos.getX() - 1) >> 4;
        int arenaMaxChunkX = (playerPos.getX() + 5) >> 4;
        int arenaMinChunkZ = (playerPos.getZ() - 1) >> 4;
        int arenaMaxChunkZ = (playerPos.getZ() + 5) >> 4;
        for (int chunkX = arenaMinChunkX; chunkX <= arenaMaxChunkX; chunkX++)
            for (int chunkZ = arenaMinChunkZ; chunkZ <= arenaMaxChunkZ; chunkZ++)
                helper.getLevel().setChunkForced(chunkX, chunkZ, true);
        helper.spawn(EntityType.ZOMBIE, new BlockPos(arenaX + 2, 1, 2));
        ArmorStand inside = helper.spawn(EntityType.ARMOR_STAND, new BlockPos(arenaX + 3, 1, 2));
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        StateView state = startEncounter(helper, player);
        ArmorStand outside = helper.spawn(EntityType.ARMOR_STAND, new BlockPos(arenaX + 3, 25, 2));
        outside.setNoGravity(true);
        var outsideVehicle = helper.spawn(EntityType.PIG, new BlockPos(arenaX + 3, 25, 4));
        outsideVehicle.setNoGravity(true);
        ArmorStand insidePassenger = helper.spawn(EntityType.ARMOR_STAND,
            new BlockPos(arenaX + 3, 25, 4));
        helper.assertTrue(insidePassenger.startRiding(outsideVehicle, true, false),
            "passenger test could not establish riding relation");
        BlockPos passengerPos = helper.absolutePos(new BlockPos(arenaX + 3, 1, 4));
        insidePassenger.setPos(passengerPos.getX() + 0.5, passengerPos.getY(), passengerPos.getZ() + 0.5);
        TickCounter insideBlock = new TickCounter(helper.absolutePos(new BlockPos(arenaX + 2, 1, 4)));
        TickCounter outsideBlock = new TickCounter(helper.absolutePos(new BlockPos(arenaX + 2, 25, 4)));
        helper.getLevel().addBlockEntityTicker(insideBlock);
        helper.getLevel().addBlockEntityTicker(outsideBlock);
        BlockPos insidePiston = helper.absolutePos(new BlockPos(arenaX + 3, 1, 3));
        BlockPos outsidePiston = helper.absolutePos(new BlockPos(arenaX + 3, 25, 3));
        var piston = Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.WEST);
        for (BlockPos pos : new BlockPos[] {insidePiston, outsidePiston}) {
            helper.getLevel().setBlock(pos, piston, 3);
            helper.getLevel().setBlock(pos.east(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            helper.getLevel().blockEvent(pos, Blocks.PISTON, 0, Direction.WEST.get3DDataValue());
        }
        BlockPos insideOre = helper.absolutePos(new BlockPos(arenaX + 2, 1, 5));
        BlockPos outsideOre = helper.absolutePos(new BlockPos(arenaX + 2, 25, 5));
        var litOre = Blocks.REDSTONE_ORE.defaultBlockState().setValue(RedStoneOreBlock.LIT, true);
        helper.getLevel().setBlock(insideOre, litOre, 3);
        helper.getLevel().setBlock(outsideOre, litOre, 3);
        for (int attempt = 0; attempt < 3
            && helper.getLevel().getBlockState(outsideOre).getValue(RedStoneOreBlock.LIT); attempt++) {
            helper.getLevel().tickChunk(helper.getLevel().getChunk(outsideOre.getX() >> 4,
                outsideOre.getZ() >> 4), 65536);
        }
        helper.assertTrue(helper.getLevel().getBlockState(insideOre).getValue(RedStoneOreBlock.LIT),
            "inside random tick advanced during decision pause");
        helper.assertFalse(helper.getLevel().getBlockState(outsideOre).getValue(RedStoneOreBlock.LIT),
            "outside random tick did not advance");
        int insideTicks = inside.tickCount;
        int outsideTicks = outside.tickCount;
        int vehicleTicks = outsideVehicle.tickCount;
        int passengerTicks = insidePassenger.tickCount;
        helper.assertFalse(service.world().isEntitySimulationPaused(inside), "ordinary inside body was paused");
        helper.assertFalse(service.world().isEntitySimulationPaused(outside), "outside entity incorrectly classified as paused");
        helper.assertFalse(service.world().isEntitySimulationPaused(insidePassenger), "ordinary passenger lifecycle was paused");
        helper.assertTrue(service.world().isBlockSimulationPaused(helper.getLevel(), insideBlock.getPos()),
            "inside block not classified as paused");
        helper.assertFalse(service.world().isBlockSimulationPaused(helper.getLevel(), outsideBlock.getPos()),
            "outside block incorrectly classified as paused");
        helper.runAtTickTime(20, () -> {
            helper.assertFalse(MinecraftCombatRuntime.isBodyPaused(player), "ordinary player body was paused");
            player.connection.tick();
            var effectTime = new RoundTime(30);
            helper.assertTrue(player.getEffect(MobEffects.SPEED).getDuration() == effectTime.realtimeTicks(effectTime.durationRounds(effectDuration)),
                "participant effect duration advanced outside its owner's turn end: started=" + effectDuration
                    + " now=" + player.getEffect(MobEffects.SPEED).getDuration() + " encounter=" + service.encounterOf(player.getUUID()));
            helper.assertTrue(inside.tickCount > insideTicks, "ordinary inside body did not advance");
            helper.assertTrue(outside.tickCount > outsideTicks, "outside entity did not advance");
            helper.assertTrue(outsideVehicle.tickCount > vehicleTicks, "outside vehicle did not advance");
            helper.assertTrue(insidePassenger.tickCount > passengerTicks, "ordinary passenger lifecycle did not advance");
            helper.assertTrue(insideBlock.ticks == 0, "inside block entity advanced during decision pause");
            helper.assertTrue(outsideBlock.ticks > 0, "outside block entity did not advance");
            helper.assertFalse(helper.getLevel().getBlockState(insidePiston).getValue(PistonBaseBlock.EXTENDED),
                "inside block event executed during decision pause");
            helper.assertTrue(helper.getLevel().getBlockState(outsidePiston).getValue(PistonBaseBlock.EXTENDED),
                "outside block event did not execute");
            service.lifecycle().stop(state.id());
            for (int attempt = 0; attempt < 3
                && helper.getLevel().getBlockState(insideOre).getValue(RedStoneOreBlock.LIT); attempt++) {
                helper.getLevel().tickChunk(helper.getLevel().getChunk(insideOre.getX() >> 4,
                    insideOre.getZ() >> 4), 65536);
            }
        });
        helper.runAtTickTime(25, () -> {
            try {
            player.connection.tick();
            var effectTime = new RoundTime(30);
            helper.assertTrue(player.getEffect(MobEffects.SPEED).getDuration() < effectTime.realtimeTicks(effectTime.durationRounds(effectDuration)),
                "formal player effect timer did not resume after stop");
            helper.assertTrue(inside.tickCount > insideTicks, "inside entity did not resume after stop");
            helper.assertTrue(insideBlock.ticks > 0, "inside block entity did not resume after stop");
            helper.assertTrue(helper.getLevel().getBlockState(insidePiston).getValue(PistonBaseBlock.EXTENDED),
                "inside block event was lost instead of rescheduled: state="
                    + helper.getLevel().getBlockState(insidePiston) + " front="
                    + helper.getLevel().getBlockState(insidePiston.west()) + " east="
                    + helper.getLevel().getBlockState(insidePiston.east()) + " signal="
                    + helper.getLevel().hasNeighborSignal(insidePiston));
            helper.assertFalse(helper.getLevel().getBlockState(insideOre).getValue(RedStoneOreBlock.LIT),
                "inside random tick did not resume after stop");
            helper.succeed();
            } finally {
                for (int chunkX = arenaMinChunkX; chunkX <= arenaMaxChunkX; chunkX++)
                    for (int chunkZ = arenaMinChunkZ; chunkZ <= arenaMaxChunkZ; chunkZ++)
                        helper.getLevel().setChunkForced(chunkX, chunkZ, false);
            }
        });
    }

    private static final class TickCounter implements TickingBlockEntity {
        private final BlockPos pos;
        private int ticks;

        private TickCounter(BlockPos pos) { this.pos = pos; }
        @Override public void tick() { ticks++; }
        @Override public boolean isRemoved() { return false; }
        @Override public BlockPos getPos() { return pos; }
        @Override public String getType() { return "dndturn:test_counter"; }
    }

    private static void encounterService(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.survival(helper);
        BlockPos playerPos = helper.absolutePos(new BlockPos(1537, 301, 1));
        for (int x = 1536; x <= 1540; x++) for (int z = 0; z <= 4; z++)
            helper.getLevel().setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 300, z)),
                Blocks.STONE.defaultBlockState());
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        for (int chunkX = (playerPos.getX() - 16) >> 4; chunkX <= (playerPos.getX() + 16) >> 4; chunkX++) {
            for (int chunkZ = (playerPos.getZ() - 16) >> 4; chunkZ <= (playerPos.getZ() + 16) >> 4; chunkZ++) {
                helper.getLevel().getChunk(chunkX, chunkZ);
            }
        }
        var zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(1538, 301, 2));
        var neutral = helper.spawn(EntityType.SHEEP, new BlockPos(1538, 301, 1));
        zombie.setTarget(player);
        EncounterRuntime service = ServerRuntime.encounters(helper.getLevel().getServer());
        StateView view = startEncounter(helper, player);
        var pos = neutral.blockPosition();
        helper.assertTrue(view.region().containsBlock(pos.getX(), pos.getY(), pos.getZ())
            && service.encounterOf(neutral.getUUID()) == null && !view.members().containsKey(neutral.getUUID()),
            "field presence admitted a neutral mob to initiative");
        helper.assertTrue(view.members().size() == 2, "Service did not create two rule members");
        helper.assertTrue(view.members().containsKey(zombie.getUUID()), "Service omitted supported Mob");
        helper.assertTrue(view.region().anchors().stream().anyMatch(anchor -> anchor.entityId().equals(player.getUUID())),
            "field lost its participating player anchor");
        helper.assertTrue(view.members().get(zombie.getUUID()).movementTicks() == 20, "start ignored bound zombie speed");
        UUID operationId = UUID.randomUUID();
        var result = service.combat().endCurrentTurn(view.id(), operationId, view.version());
        long advancedVersion = service.state(view.id()).version();
        var advanced = service.state(view.id());
        helper.assertTrue(advancedVersion > view.version() && (advanced.phase() != view.phase()
            || advanced.round() != view.round() || !view.current().equals(advanced.current())),
            "END_TURN did not advance the scheduled participant");
        helper.assertTrue(service.combat().endCurrentTurn(view.id(), operationId, view.version()).equals(result),
            "Repeated operation did not return its original result");
        helper.assertTrue(service.state(view.id()).version() == advancedVersion,
            "Repeated operation advanced the session again");
        var reinforcement = helper.spawn(EntityType.ZOMBIE, new BlockPos(1539, 301, 2));
        service.lifecycle().joinGeneratedMob(player, reinforcement, view.id());
        helper.assertTrue(service.state(view.id()).members().get(reinforcement.getUUID()).movementTicks() == 20,
                "reinforcement and starting member have different zombie budgets");
        helper.assertTrue(service.lifecycle().stop(view.id()).size() == 3, "Service did not release every member");
        helper.assertTrue(service.lifecycle().stop(view.id()).isEmpty(), "Repeated stop was not idempotent");
        helper.assertTrue(service.encounterOf(player.getUUID()) == null, "Service retained player membership");
        helper.succeed();
    }

    private static void regionSampler(GameTestHelper helper) {
        ArmorStand first = helper.spawn(EntityType.ARMOR_STAND, new BlockPos(2, 1, 2));
        ArmorStand second = helper.spawn(EntityType.ARMOR_STAND, new BlockPos(4, 1, 2));
        var firstCenter = first.getBoundingBox().getCenter();
        var secondCenter = second.getBoundingBox().getCenter();
        var discovery = new EncounterRegion.Discovery(firstCenter.x - 0.1, firstCenter.y - 0.1,
            firstCenter.z - 0.1, secondCenter.x + 0.1, secondCenter.y + 0.1, secondCenter.z + 0.1);
        var region = MinecraftRegionSampler.capture(helper.getLevel(), first, discovery, 1.0, 1, 4, 2);
        helper.assertTrue(region.anchors().size() == 2, "Sampler did not capture both entity centers");
        helper.assertTrue(region.anchors().stream().anyMatch(anchor -> anchor.entityId().equals(second.getUUID())),
            "Sampler omitted the second entity");
        helper.assertTrue(region.containsPoint((firstCenter.x + secondCenter.x) / 2,
            firstCenter.y, firstCenter.z), "Region did not fill the span between anchors");
        helper.assertTrue(region.minY() == firstCenter.y - 16.0 && region.maxY() == secondCenter.y + 16.0,
            "Sampler region has wrong vertical envelope");
        boolean rejected = false;
        try {
            MinecraftRegionSampler.capture(helper.getLevel(), first, discovery, 1.0, 1, 4, 1);
        } catch (IllegalStateException expected) {
            rejected = true;
        }
        helper.assertTrue(rejected, "Sampler silently truncated an over-budget discovery");
        helper.succeed();
    }

    private static void cellProbe(GameTestHelper helper) {
        ArmorStand mover = helper.spawn(EntityType.ARMOR_STAND, new BlockPos(2, 1, 2));
        var origin = mover.blockPosition();
        GridCell start = new GridCell(origin.getX(), origin.getY(), origin.getZ());
        GridCell goal = new GridCell(start.x() + 1, start.y(), start.z());
        var center = mover.getBoundingBox().getCenter();
        var discovery = new EncounterRegion.Discovery(center.x - 2, center.y - 1, center.z - 2,
            center.x + 2, center.y + 2, center.z + 2);
        var region = MinecraftRegionSampler.capture(helper.getLevel(), mover, discovery, 2, 1, 4, 64);
        MinecraftCellProbe probe = new MinecraftCellProbe(helper.getLevel(), mover, region);
        var proposal = MovementPlanner.propose(start, goal, 2, 32, 1, probe);
        helper.assertTrue(proposal.cost() == 1, "Open floor has no one-step proposal");
        helper.setBlock(new BlockPos(3, 1, 2), Blocks.STONE);
        helper.assertFalse(MovementPlanner.revalidate(start, proposal, 1, probe),
            "Collision change did not invalidate proposal");
        helper.succeed();
    }

}

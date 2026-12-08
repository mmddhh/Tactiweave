package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.domain.encounter.EncounterAuthority;
import cc.sighs.tactiweave.domain.encounter.EncounterPhase;
import cc.sighs.tactiweave.domain.encounter.EncounterRegion;
import cc.sighs.tactiweave.domain.encounter.operation.ActionFailure;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.platform.network.EncounterProtocol;
import cc.sighs.tactiweave.platform.server.control.InputPolicy;
import cc.sighs.tactiweave.platform.server.runtime.AuthorityProjection;
import cc.sighs.tactiweave.platform.server.runtime.EncounterRuntime;
import cc.sighs.tactiweave.platform.server.encounter.ExitAuthorizationChecks;
import cc.sighs.tactiweave.platform.server.encounter.MeleeAdapterChecks;
import cc.sighs.tactiweave.platform.server.network.CombatIntentHandler;
import cc.sighs.tactiweave.platform.server.persistence.CombatPersistenceEnvelope;
import cc.sighs.tactiweave.platform.server.persistence.CombatSavedData;
import cc.sighs.tactiweave.platform.server.persistence.PersistenceTestAccess;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Regression evidence for rejected recovery candidates and normal START terminal receipts. */
public final class RepairGameTests {
    private RepairGameTests() {}

    public static void inventorySwap(GameTestHelper helper, ServerPlayer player) {
        var inventory = player.getInventory();
        var original = new java.util.ArrayList<ItemStack>();
        for (int i = 0; i < inventory.getContainerSize(); i++) original.add(inventory.getItem(i).copy());
        ItemStack carried = player.inventoryMenu.getCarried().copy();
        boolean creative = player.getAbilities().instabuild;
        var bounds = player.getBoundingBox().inflate(8);
        int drops = helper.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, bounds).size();
        try {
            helper.assertTrue(InputPolicy.organize(AuthorityProjection.input(player)).allowed(), "fixture lacks inventory capability");
            player.inventoryMenu.setCarried(ItemStack.EMPTY);
            for (int source : new int[] {0, 40}) {
                for (boolean damaged : new boolean[] {false, true}) {
                    for (boolean infinite : new boolean[] {false, true}) {
                        player.getAbilities().instabuild = infinite;
                        fillInventory(player);
                        ItemStack helmet = new ItemStack(Items.IRON_HELMET);
                        if (damaged) helmet.setDamageValue(7);
                        inventory.setItem(39, helmet.copy());
                        inventory.setItem(source, new ItemStack(Items.CARVED_PUMPKIN, 64));
                        swap(player, 5, source);
                        helper.assertTrue(ItemStack.matches(inventory.getItem(39), helmet)
                            && inventory.getItem(source).getCount() == 64,
                            "full inventory SWAP lost equipment or consumed source");
                        inventory.setItem(9, ItemStack.EMPTY);
                        swap(player, 5, source);
                        helper.assertTrue(inventory.getItem(39).is(Items.CARVED_PUMPKIN)
                            && inventory.getItem(39).getCount() == 1 && inventory.getItem(source).getCount() == 63
                            && ItemStack.matches(inventory.getItem(9), helmet),
                            "empty main slot did not receive displaced equipment");
                    }
                }
                player.getAbilities().instabuild = false;
                fillInventory(player);
                inventory.setItem(39, new ItemStack(Items.CARVED_PUMPKIN));
                inventory.setItem(source, new ItemStack(Items.CARVED_PUMPKIN, 64));
                swap(player, 5, source);
                helper.assertTrue(inventory.getItem(source).getCount() == 64
                    && inventory.getItem(39).is(Items.CARVED_PUMPKIN), "split source capacity was ignored");

                fillInventory(player);
                inventory.setItem(39, new ItemStack(Items.IRON_HELMET));
                inventory.setItem(source, new ItemStack(Items.DIAMOND_HELMET));
                swap(player, 5, source);
                helper.assertTrue(inventory.getItem(39).is(Items.DIAMOND_HELMET)
                    && inventory.getItem(source).is(Items.IRON_HELMET), "normal full-inventory swap was rejected");
            }
            // Existing matching offhand capacity counts, but its empty slot is not getFreeSlot.
            fillInventory(player);
            inventory.setItem(0, new ItemStack(Items.CARVED_PUMPKIN, 64));
            inventory.setItem(39, new ItemStack(Items.IRON_HELMET));
            inventory.setItem(40, ItemStack.EMPTY);
            swap(player, 5, 0);
            helper.assertTrue(inventory.getItem(39).is(Items.IRON_HELMET), "empty offhand was treated as insertion space");
            inventory.setItem(39, new ItemStack(Items.CARVED_PUMPKIN));
            inventory.setItem(0, new ItemStack(Items.STONE, 64));
            // Equip a stackable helmet source with different components to force merging into offhand.
            ItemStack named = new ItemStack(Items.CARVED_PUMPKIN, 64);
            named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("source"));
            inventory.setItem(0, named);
            inventory.setItem(40, new ItemStack(Items.CARVED_PUMPKIN, 63));
            swap(player, 5, 0);
            helper.assertTrue(inventory.getItem(0).getCount() == 63 && inventory.getItem(40).getCount() == 64,
                "matching offhand stack was not used for overflow");
            helper.assertTrue(helper.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, bounds).size() == drops,
                "inventory organization spawned an ItemEntity");
        } finally {
            for (int i = 0; i < original.size(); i++) inventory.setItem(i, original.get(i));
            player.inventoryMenu.setCarried(carried);
            player.getAbilities().instabuild = creative;
            player.inventoryMenu.broadcastChanges();
        }
    }

    private static void fillInventory(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++)
            player.getInventory().setItem(i, ItemStack.EMPTY);
        for (int i = 0; i < 36; i++) player.getInventory().setItem(i, new ItemStack(Items.STONE, 64));
    }

    private static void swap(ServerPlayer player, int slot, int source) {
        player.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
            player.inventoryMenu.containerId, player.inventoryMenu.getStateId(), (short) slot, (byte) source,
            net.minecraft.world.inventory.ContainerInput.SWAP, it.unimi.dsi.fastutil.ints.Int2ObjectMaps.emptyMap(),
            net.minecraft.network.HashedStack.EMPTY));
    }

    public static void values(GameTestHelper helper) {
        cc.sighs.tactiweave.platform.server.persistence.EncounterPersistenceChecks.verify(helper);
        MeleeAdapterChecks.run(helper);
        var absent = helper.spawn(net.minecraft.world.entity.EntityType.ZOMBIE, new BlockPos(1, 1, 1));
        UUID member = absent.getUUID(), encounter = UUID.randomUUID(), arrow = UUID.randomUUID();
        var server = helper.getLevel().getServer();
        var live = ServerRuntime.encounters(server);
        var content = Map.of(encounter, live.contentCache().prepareStart(encounter, List.of(absent), live.actorStates()));
        absent.discard();
        EncounterAuthority rules = new EncounterAuthority(new Random(1), 28, 20);
        rules.beginCandidate(encounter, EncounterRegion.generate("minecraft:overworld",
            new EncounterRegion.Discovery(0, 0, 0, 4, 4, 4),
            List.of(new EncounterRegion.Anchor(member, new EncounterRegion.Point(2, 2, 2))), 2, 1), Set.of(member));
        var snapshot = rules.exportSnapshot();
        verifyMobTurnGap(helper, rules, encounter);
        var quarantine = new CombatPersistenceEnvelope.QuarantinedProjectile(UUID.randomUUID(), encounter, member,
            "restart cannot prove collision outcome");
        CombatSavedData saved = PersistenceTestAccess.saved();
        saved.update(new CombatPersistenceEnvelope(snapshot,
            20, 1, Map.of(encounter, 1L), Map.of(), Map.of(), Map.of(), Map.of(), List.of(),
            Map.of(), Map.of(), List.of(), Map.of(arrow, quarantine), List.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), Map.of(), Map.of(), java.util.Map.of(), content, Map.of(), Map.of()));
        String original = saved.json();
        var rejected = EncounterRuntime.restoreForGameTest(server, saved);
        helper.assertTrue(rejected.encounterOf(member) == null, "bad metadata installed a member");
        boolean refused = false;
        try { rejected.lifecycle().requestStart(TestPlayers.creative(helper), UUID.randomUUID()); }
        catch (IllegalStateException expected) { refused = true; }
        rejected.persistIfChanged();
        helper.assertTrue(refused && original.equals(saved.json()), "bad recovery allowed START or overwrote original JSON");
        helper.assertTrue(saved.envelope().quarantinedProjectiles().get(arrow).equals(quarantine),
            "quarantine evidence did not survive serialization");
        helper.assertTrue(ServerRuntime.existingEncounter(server) == live && live.encounterOf(member) == null,
            "isolated recovery replaced or changed live service");
        var settings = Map.of(encounter, new CombatPersistenceEnvelope.CapturedSettings(16, 8, 2, 16, 64, false, 16));
        saved.update(new CombatPersistenceEnvelope(snapshot,
            40, 1, Map.of(encounter, 1L), settings, Map.of(), Map.of(), Map.of(), List.of(),
            Map.of(), Map.of(), List.of(), Map.of(arrow, quarantine), List.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), Map.of(), Map.of(), java.util.Map.of(), content, Map.of(encounter, 4), Map.of()));
        var restored = EncounterRuntime.restoreForGameTest(server, saved);
        helper.assertTrue(encounter.equals(restored.encounterOf(member))
            && restored.state(encounter).members().containsKey(member), "valid recovery did not install member");
        helper.assertTrue(restored.projectiles().isProjectileQuarantined(arrow), "production recovery lost quarantine evidence");
        helper.assertTrue(ServerRuntime.existingEncounter(server) == live, "valid recovery replaced live service");
        helper.assertTrue(saved.envelope().cumulativeServerTicks() == 40
            && saved.envelope().mobTurnGaps().get(encounter) == 4, "save lost clock or remaining mob turn gap");
        var tickRate = helper.getLevel().tickRateManager();
        boolean frozen = tickRate.isFrozen();
        int steps = tickRate.frozenTicksToRun();
        var beforeAudit = restored.state(encounter);
        try {
            tickRate.setFrozen(true);
            tickRate.setFrozenTicksToRun(0);
            tickRate.tick();
            restored.world().beforeLevelTick(helper.getLevel());
            helper.assertTrue(beforeAudit.equals(restored.state(encounter)),
                "frozen recovery settled or released an unaudited encounter");
            tickRate.setFrozen(false);
            tickRate.tick();
            // An absent member is an availability wait, not evidence of an unknown effect.
            for (int i = 0; i < 100; i++) {
                restored.advanceMobTurns();
                restored.advancePersistenceClock();
                restored.world().beforeLevelTick(helper.getLevel());
                restored.lifecycle().tickDeadlines();
            }
            helper.assertTrue(beforeAudit.equals(restored.state(encounter))
                && restored.lifecycle().recovering(encounter), "recovery wait advanced or released the encounter");
            restored.persistIfChanged();
            helper.assertTrue(saved.envelope().recoveryAudits().isEmpty()
                && saved.envelope().rules().closed().isEmpty()
                && saved.envelope().mobTurnGaps().get(encounter) == 4,
                "availability wait fabricated terminal evidence or consumed the mob turn gap");
            restored.lifecycle().stop(encounter);
            helper.assertTrue(restored.encounterOf(member) == null && !restored.lifecycle().recovering(encounter),
                "explicit stop retained the waiting member");
            restored.persistIfChanged();
            var audited = saved.envelope();
            helper.assertTrue(audited.rules().encounters().isEmpty()
                && audited.rules().closed().size() == 1,
                "explicitly ended recovery was not archived");
            var results = audited.rules().closed().getFirst().results();
            helper.assertTrue(results.stream().noneMatch(result -> result.outcome() == OperationRecord.Outcome.UNKNOWN),
                "missing member alone produced UNKNOWN");
            helper.assertTrue(restored.projectiles().isProjectileQuarantined(arrow), "release removed projectile quarantine");
            restored.world().beforeLevelTick(helper.getLevel());
            restored.persistIfChanged();
            helper.assertTrue(audited.equals(saved.envelope()), "repeated audit changed terminal evidence");
            var reloaded = EncounterRuntime.restoreForGameTest(server, saved);
            reloaded.world().beforeLevelTick(helper.getLevel());
            helper.assertTrue(reloaded.encounterOf(member) == null && reloaded.projectiles().isProjectileQuarantined(arrow),
                "reloading recovery results resurrected control or lost quarantine");
        } finally {
            tickRate.setFrozen(frozen);
            tickRate.setFrozenTicksToRun(steps);
            tickRate.tick();
        }
        var intent = new EncounterProtocol.CombatIntent(UUID.randomUUID(), UUID.randomUUID(), encounter,
            73, EncounterProtocol.IntentKind.END_TURN, null);
        // CAP-T30: localization changes do not change retry classification, including over the wire.
        var translated = new ActionFailure(ActionFailure.Code.STALE_ENCOUNTER,
            ActionFailure.Retry.REFRESH_AND_REPROPOSE, "版本已更新");
        var status = EncounterProtocol.IntentStatus.rejected(UUID.randomUUID(), encounter, UUID.randomUUID(),
            EncounterProtocol.IntentKind.EXIT, translated);
        var statusBuffer = io.netty.buffer.Unpooled.buffer();
        try {
            EncounterProtocol.IntentStatus.STREAM_CODEC.encode(statusBuffer, status);
            var decodedStatus = EncounterProtocol.IntentStatus.STREAM_CODEC.decode(statusBuffer);
            helper.assertTrue(decodedStatus.equals(status) && !statusBuffer.isReadable()
                && decodedStatus.code() == ActionFailure.Code.STALE_ENCOUNTER
                && decodedStatus.retry() == ActionFailure.Retry.REFRESH_AND_REPROPOSE,
                "typed rejection lost its retry contract");
        } finally { statusBuffer.release(); }
        var buffer = io.netty.buffer.Unpooled.buffer();
        try {
            EncounterProtocol.CombatIntent.STREAM_CODEC.encode(buffer, intent);
            var decoded = EncounterProtocol.CombatIntent.STREAM_CODEC.decode(buffer);
            helper.assertTrue(decoded.equals(intent) && decoded.expectedVersion() == 73
                && decoded.kind() == EncounterProtocol.IntentKind.END_TURN && !buffer.isReadable(),
                "intent identity and rule version did not round trip");
        } finally { buffer.release(); }
        boolean retiredCodeRejected = false;
        try { EncounterProtocol.IntentKind.fromCode(6); }
        catch (IllegalArgumentException expected) { retiredCodeRejected = true; }
        helper.assertTrue(retiredCodeRejected, "retired log subscription code was reused");
        // A non-default server budget must survive the wire; clients cannot assume 28 or a local peak.
        var projection = new EncounterProtocol.EncounterState(UUID.randomUUID(), encounter, 3, true, 7,
            EncounterPhase.ACTIVE, 2, member, 1, 18, true, true, 20, false, null,
            List.of(), 0, true, 9, 36, new EncounterProtocol.ExitNotice(ActionFailure.Code.EXIT_TOO_CLOSE, 12.5, 20),
            List.of(new EncounterProtocol.EffectNotice("minecraft:speed", 2, 60, 2, false, "MANAGED"),
                new EncounterProtocol.EffectNotice("minecraft:instant_health", 1, 0, 1, true, "MANAGED")));
        var projectionBuffer = io.netty.buffer.Unpooled.buffer();
        try {
            EncounterProtocol.EncounterState.STREAM_CODEC.encode(projectionBuffer, projection);
            var decodedProjection = EncounterProtocol.EncounterState.STREAM_CODEC.decode(projectionBuffer);
            helper.assertTrue(decodedProjection.equals(projection) && !projectionBuffer.isReadable()
                && decodedProjection.movementTicksPerTurn() == 36 && decodedProjection.movementTicks() == 18,
                "projection lost captured movement budget, remaining resource or escape assessment");
        } finally { projectionBuffer.release(); }
        helper.succeed();
    }

    private static void verifyMobTurnGap(GameTestHelper helper, EncounterAuthority rules, UUID encounter) {
        var server = helper.getLevel().getServer();
        var decisions = new cc.sighs.tactiweave.platform.server.ai.MobTurnStrategies.Decisions(
            ServerRuntime.encounters(server).mobDecisionFacts());
        class Commands implements cc.sighs.tactiweave.platform.server.ai.MobTurnStrategies.TurnCommands {
            int lookups;
            public boolean recovering(UUID id) { return false; }
            public boolean runningIn(UUID id) { return false; }
            public boolean controlFault(UUID actor) { return false; }
            public net.minecraft.world.entity.Entity resolve(UUID actor) { lookups++; return null; }
            public UUID mobOperation(UUID actor) { throw new AssertionError("no loaded actor"); }
            public void observeMobMovement(net.minecraft.world.entity.Mob mob, UUID operation) { throw new AssertionError("no loaded actor"); }
            public void endCurrentTurn(UUID id, UUID operation, long revision) { throw new AssertionError("no loaded actor"); }
            public void submit(cc.sighs.tactiweave.platform.server.entity.LiveActorContext actor, UUID id, UUID operation,
                    long revision, cc.sighs.tactiweave.domain.action.ActionIntent intent) { throw new AssertionError("no loaded actor"); }
        }
        var commands = new Commands();
        decisions.mobTurnEnded(encounter);
        for (int i = 0; i < 10; i++) decisions.advance(server, rules, commands);
        helper.assertTrue(commands.lookups == 0, "next Mob decision was evaluated during the turn gap");
        decisions.advance(server, rules, commands);
        helper.assertTrue(commands.lookups == 1, "next Mob decision did not resume after the turn gap");
    }

    public static void playerOnlyStart(GameTestHelper helper) {
        var player = TestPlayers.creative(helper);
        ExitAuthorizationChecks.verify(helper, player);
        BlockPos position = helper.absolutePos(new BlockPos(41001, 121, 1));
        player.setPos(position.getX() + 0.5, position.getY(), position.getZ() + 0.5);
        player.setNoGravity(true);
        Set<Long> forcedChunks = new java.util.HashSet<>();
        for (int x = (position.getX() - 24) >> 4; x <= (position.getX() + 24) >> 4; x++)
            for (int z = (position.getZ() - 24) >> 4; z <= (position.getZ() + 24) >> 4; z++) {
                helper.getLevel().getChunk(x, z);
                if (helper.getLevel().setChunkForced(x, z, true))
                    forcedChunks.add(net.minecraft.world.level.ChunkPos.pack(x, z));
            }
        var service = ServerRuntime.encounters(helper.getLevel().getServer());
        Runnable cleanup = () -> {
            service.lifecycle().leave(player.getUUID());
            for (long packed : forcedChunks) {
                var chunk = net.minecraft.world.level.ChunkPos.unpack(packed);
                helper.getLevel().setChunkForced(chunk.x(), chunk.z(), false);
            }
            forcedChunks.clear();
        };
        helper.runAtTickTime(99, () -> {
            try { helper.fail("player-only encounter did not complete two environment cycles"); }
            finally { cleanup.run(); }
        });
        UUID request = UUID.randomUUID();
        var intent = EncounterProtocol.CombatIntent.start(request);
        var buffer = io.netty.buffer.Unpooled.buffer();
        try {
            EncounterProtocol.CombatIntent.STREAM_CODEC.encode(buffer, intent);
            var decoded = EncounterProtocol.CombatIntent.STREAM_CODEC.decode(buffer);
            helper.assertTrue(decoded.equals(intent) && decoded.expectedVersion() == 0
                && decoded.encounterId() == null && decoded.generation() == null,
                "START factory did not produce a valid sessionless intent");
            CombatIntentHandler.handleIntent(player, decoded);
        } finally { buffer.release(); }
        UUID encounter = service.encounterOf(player.getUUID());
        helper.assertTrue(encounter != null, "START without enemies did not create an encounter");
        var first = service.state(encounter);
        helper.assertTrue(first.phase() == EncounterPhase.CANDIDATE
            && first.members().keySet().equals(Set.of(player.getUUID()))
            && player.getUUID().equals(first.current()), "player-only candidate has incorrect membership or turn");
        CombatIntentHandler.handleIntent(player, intent);
        helper.assertTrue(service.state(encounter).equals(first), "START retry changed the existing session");
        service.combat().endCurrentTurn(encounter, UUID.randomUUID(), first.version());
        helper.assertTrue(service.state(encounter).phase() == EncounterPhase.ENVIRONMENT,
            "player-only end turn skipped the environment");
        helper.startSequence().thenWaitUntil(() -> {
            helper.assertTrue(encounter.equals(service.encounterOf(player.getUUID())),
                "player-only encounter ended during its first environment cycle");
            var next = service.state(encounter);
            helper.assertTrue(next.phase() == EncounterPhase.CANDIDATE && next.round() == first.round() + 1
                && player.getUUID().equals(next.current()), "environment did not return control to the player");
        }).thenExecute(() -> {
            var next = service.state(encounter);
            helper.assertTrue(next.members().get(player.getUUID()).action()
                && next.members().get(player.getUUID()).movementTicks() == first.members().get(player.getUUID()).movementTicks(),
                "player-only next turn did not refresh resources");
            service.combat().endCurrentTurn(encounter, UUID.randomUUID(), next.version());
        }).thenWaitUntil(() -> {
            helper.assertTrue(encounter.equals(service.encounterOf(player.getUUID())),
                "player-only encounter ended during its second environment cycle");
            var next = service.state(encounter);
            helper.assertTrue(next.phase() == EncounterPhase.CANDIDATE && next.round() == first.round() + 2,
                "player/environment loop stopped on the second cycle");
        }).thenExecute(cleanup).thenSucceed();
    }
}

package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.gametest.TestPlayers;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;

/** Selection -> discovery -> request -> native melee. Embedded connection, not real client input. */
public final class GateMeleeChecks {
    static ActionProtocol.SelectionProof select(EncounterRuntime service, net.minecraft.server.level.ServerPlayer player,
                                                 UUID encounter, int slot) {
        var request = new ActionProtocol.SelectSlot(service.generation(), encounter, UUID.randomUUID(),
                service.state(encounter).version(), service.state(encounter).version() + 1,
                ActionIntent.Hand.MAIN_HAND, slot, player.getId());
        var reply = service.actions().selectSlot(player, request);
        if (reply.proof() == null || !reply.equals(service.actions().selectSlot(player, request)))
            throw new IllegalStateException("selection not confirmed or replayed: " + reply);
        return reply.proof();
    }

    static int targetId(net.minecraft.server.level.ServerPlayer player, ActionIntent.Target target) {
        return target.entity() == null ? -1 : player.level().getEntity(target.entity()).getId();
    }

    public static void run(GameTestHelper h) { run(h, false); }
    public static void approach(GameTestHelper h) { run(h, true); }
    private static void run(GameTestHelper h, boolean approach) {
        var level = h.getLevel();
        var base = new BlockPos(approach ? 98001 : 97001, 151, 1);
        Set<Long> forced = new HashSet<>();
        for (int x = (base.getX()-24)>>4; x <= (base.getX()+24)>>4; x++)
            for (int z = -2; z <= 2; z++) {
                level.getChunk(x,z);
                if (level.setChunkForced(x,z,true)) forced.add(net.minecraft.world.level.ChunkPos.pack(x,z));
            }
        level.waitForEntities(net.minecraft.world.level.ChunkPos.containing(base), 1);
        for (var pos : BlockPos.betweenClosed(base.offset(-5,-1,-5),base.offset(5,4,5)))
            level.setBlockAndUpdate(pos,pos.getY()<base.getY()?Blocks.STONE.defaultBlockState():Blocks.AIR.defaultBlockState());
        var player = TestPlayers.survival(h);
        for (int id=0;id<8;id++) player.connection.handleAcceptTeleportPacket(new net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket(id));
        player.setPos(base.getX()+.5,base.getY(),base.getZ()+.5);
        player.connection.resetPosition();
        var mob = EntityType.CREEPER.create(level,EntitySpawnReason.COMMAND);
        mob.setPos(base.getX()+(approach ? 4.5 : 1.5),base.getY(),base.getZ()+.5);
        mob.setNoAi(true); mob.setPersistenceRequired(); level.addFreshEntity(mob);
        var service = ServerRuntime.encounters(level.getServer());
        Runnable cleanup = () -> {
            UUID id = service.encounterOf(player.getUUID()); if (id != null) service.lifecycle().stop(id);
            mob.discard();
            for (long key : forced) { var c = net.minecraft.world.level.ChunkPos.unpack(key); level.setChunkForced(c.x(),c.z(),false); }
            forced.clear();
        };
        h.runAtTickTime(99,cleanup);
        h.runAtTickTime(30, () -> {
            if (approach) {
                mob.setTarget(player);
                approach(h, service, player, mob, base, cleanup);
                return;
            }
            try {
                // The field only admits mobs with an actual hostile lock.
                mob.setTarget(player);
                mob.getRandom().setSeed(731);
                for (Item item : List.of(Items.IRON_AXE, Items.IRON_SWORD, Items.STONE)) {
                    mob.setHealth(mob.getMaxHealth());
                    player.getInventory().setSelectedSlot(0);
                    player.getInventory().setItem(0, ItemStack.EMPTY);
                    player.getInventory().setItem(3, new ItemStack(item));
                    service.lifecycle().requestStart(player,UUID.randomUUID());
                    UUID encounter = service.encounterOf(player.getUUID());
                    h.assertTrue(encounter != null && service.state(encounter).members().containsKey(mob.getUUID()), "fixture target not discovered");
                    for (int n=0;n<service.state(encounter).members().size() && !player.getUUID().equals(service.state(encounter).current());n++)
                        service.combat().endCurrentTurn(encounter,UUID.randomUUID(),service.state(encounter).version());
                    // The GUI first discovers on SELF when selecting a slot, before it has an attack target.
                    var self = new ActionIntent.Target(ActionIntent.TargetKind.SELF,level.dimension().identifier().toString(),null,null,-1,0,0,0);
                    var selectionProof = GateMeleeChecks.select(service, player, encounter, 3);
                    var before = service.state(encounter);
                    var stack = player.getInventory().getItem(3).copy();
                    var forged = new ActionProtocol.SelectionProof(selectionProof.selection(), selectionProof.instance(),
                            selectionProof.hand(), new ActionIntent.ItemReference(0, selectionProof.item().revision()));
                    var denied = service.actions().discover(player, new ActionProtocol.Query(service.generation(), encounter,
                            UUID.randomUUID(), self, before.version(), 1, forged, -1));
                    h.assertTrue(denied.item() == null && player.getInventory().getSelectedSlot() == 3
                            && ItemStack.matches(stack, player.getInventory().getItem(3))
                            && before.equals(service.state(encounter)), "invalid query changed equipment or turn state");
                    var selection = service.actions().discover(player, new ActionProtocol.Query(service.generation(), encounter, UUID.randomUUID(), self,
                            service.state(encounter).version(), 1, selectionProof, GateMeleeChecks.targetId(player, self)));
                    h.assertTrue(selection.item() != null && selection.reason().isEmpty(), "slot confirmation failed: " + selection.reason());
                    h.assertTrue(player.getInventory().getSelectedSlot() == 3 && selection.item().slot() == 3, "selection confirmed the wrong slot");
                    h.assertTrue(selection.abilities().stream().anyMatch(a -> a.id().equals("dndturn:melee")), "SELF discovery omitted weapon action row");
                    h.assertTrue(service.state(encounter).members().get(player.getUUID()).action(), "selection spent action");
                    var target = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY,level.dimension().identifier().toString(),mob.getUUID(),null,-1,0,0,0);
                    var query = new ActionProtocol.Query(service.generation(), encounter, UUID.randomUUID(), target,
                            service.state(encounter).version(), 2, selectionProof, GateMeleeChecks.targetId(player, target));
                    var options = service.actions().discover(player, query);
                    var conflict = service.actions().discover(player, new ActionProtocol.Query(query.generation(), encounter,
                            query.query(), self, query.version(), 2, selectionProof, -1));
                    h.assertTrue(options.equals(service.actions().discover(player, query))
                            && conflict.failure().code() == cc.sighs.dndturn.domain.encounter.operation.ActionFailure.Code.PAYLOAD_CONFLICT
                            && before.equals(service.state(encounter)) && player.getInventory().getSelectedSlot() == 3
                            && ItemStack.matches(stack, player.getInventory().getItem(3)), "query replay changed state or accepted a different target");
                    var offer = options.offers().stream().filter(o -> o.intent().behaviorId().equals("dndturn:melee")).findFirst().orElseThrow();
                    h.assertTrue(offer.reason().isEmpty(),item + " discovery rejected: " + offer.reason());
                    UUID op = UUID.randomUUID();
                    var request = new ActionProtocol.Request(service.generation(),encounter,op,options.version(), offer.intent(), selectionProof, player.getId(), GateMeleeChecks.targetId(player, offer.intent().target()));
                    service.actions().request(player,request);
                    var results = service.lifecycle().results(encounter,0,128).results();
                    var result = results.stream().filter(r -> r.snapshot().operationId().equals(op)).findFirst().orElseThrow();
                    h.assertTrue(result.outcome()==OperationRecord.Outcome.COMPLETED,item+" attack failed: "+results);
                    var trace = results.stream().filter(r -> r.snapshot().kind()==OperationRecord.Kind.ATTACK)
                        .map(OperationRecord.Result::damageTrace).filter(Objects::nonNull).findFirst().orElseThrow();
                    h.assertTrue(item == Items.STONE ? trace.weaponDamage()==0 : trace.weaponDamage()>0,"wrong item damage input");
                    if (trace.hit() && trace.tacticalDamage()>0)
                        h.assertTrue(trace.vanillaAccepted() && trace.healthLoss()>0,"legal hit never reached native damage");

                    h.assertTrue(!service.state(encounter).members().get(player.getUUID()).action(),"attack did not spend action");
                    int count = results.size();
                    service.actions().request(player,request);
                    h.assertTrue(service.lifecycle().results(encounter,0,128).results().size()==count,"retry duplicated attack");
                    h.assertTrue(service.lifecycle().stop(encounter).size() == 2
                            && service.lifecycle().stop(encounter).isEmpty() && service.encounterOf(player.getUUID()) == null,
                            "repeated stop retained or released a member twice");
                }
                // Native damage interception must settle before the callback returns, not at tick end.
                mob.setTarget(null);
                player.setHealth(player.getMaxHealth());
                player.invulnerableTime = 0;
                service.lifecycle().requestStart(player, UUID.randomUUID());
                UUID intrusionEncounter = service.encounterOf(player.getUUID());
                h.assertTrue(service.encounterOf(mob.getUUID()) == null, "intruder already enrolled");
                service.useAttackRandomForGameTest(intrusionEncounter, new Random(1) {
                    @Override public int nextInt(int bound) { return 14; }
                });
                float health = player.getHealth();
                player.hurtServer(level, level.damageSources().mobAttack(mob), 100);
                var intrusion = service.lifecycle().results(intrusionEncounter, 0, 128).results().stream()
                    .filter(r -> r.snapshot().kind() == OperationRecord.Kind.ATTACK
                        && r.snapshot().owner().equals(mob.getUUID())).findFirst().orElseThrow();
                h.assertTrue(intrusion.terminal() && intrusion.actualDamage() > 0
                    && Math.abs(health - player.getHealth() - intrusion.actualDamage()) < .001,
                    "intrusion was deferred or repeated native damage: result=" + intrusion
                        + " healthBefore=" + health + " healthAfter=" + player.getHealth());
                h.assertTrue(service.state(intrusionEncounter).phase() == cc.sighs.dndturn.domain.encounter.EncounterPhase.ACTIVE,
                    "legal intrusion left encounter in candidate phase");
                var intruderState = cc.sighs.dndturn.platform.server.action.ActionTestAccess.authority(service.actions())
                    .exportSnapshot().encounters().stream().filter(e -> e.id().equals(intrusionEncounter))
                    .findFirst().orElseThrow().members().stream().filter(m -> m.id().equals(mob.getUUID()))
                    .findFirst().orElseThrow();
                h.assertTrue(mob.getUUID().equals(service.state(intrusionEncounter).current())
                    ? !intruderState.action() && !intruderState.preserveSpentActionOnNextTurn()
                    : intruderState.preserveSpentActionOnNextTurn(),
                    "intrusion did not reserve next-turn action charge");
                int count = service.lifecycle().results(intrusionEncounter, 0, 128).results().size();
                float after = player.getHealth();
                player.invulnerableTime = 0;
                player.hurtServer(level, level.damageSources().mobAttack(mob), 100);
                h.assertTrue(player.getHealth() == after
                    && service.lifecycle().results(intrusionEncounter, 0, 128).results().size() == count,
                    "repeated native callback settled a second intrusion");
                h.succeed();
            } finally { cleanup.run(); }
        });
    }
    private static void approach(GameTestHelper h, EncounterRuntime service,
            net.minecraft.server.level.ServerPlayer player, net.minecraft.world.entity.Mob target,
            BlockPos base, Runnable cleanup) {
        player.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.IRON_AXE));
        player.connection.resetPosition();
        service.lifecycle().requestStart(player, UUID.randomUUID());
        UUID previousEncounter = service.encounterOf(player.getUUID());
        service.lifecycle().stop(previousEncounter);
        service.lifecycle().requestStart(player,UUID.randomUUID());
        UUID encounter=service.encounterOf(player.getUUID());
        h.assertTrue(service.state(encounter).members().containsKey(target.getUUID()),"approach target not discovered");
        for (int n=0;n<service.state(encounter).members().size() && !player.getUUID().equals(service.state(encounter).current());n++)
            service.combat().endCurrentTurn(encounter,UUID.randomUUID(),service.state(encounter).version());
        var targetValue=new ActionIntent.Target(ActionIntent.TargetKind.ENTITY,player.level().dimension().identifier().toString(),target.getUUID(),null,-1,0,0,0);
        var optionsProof = GateMeleeChecks.select(service, player, encounter, player.getInventory().getSelectedSlot());
        var options = service.actions().discover(player, new ActionProtocol.Query(service.generation(), encounter, UUID.randomUUID(), targetValue,
                service.state(encounter).version(), 1, optionsProof, GateMeleeChecks.targetId(player, targetValue)));
        var offer=options.offers().stream().filter(o->o.intent().behaviorId().equals("dndturn:melee")).findFirst().orElseThrow(() -> new IllegalStateException("melee discovery: " + options));
        var endpoint=new ActionIntent.Point(base.getX()+3.5,base.getY(),base.getZ()+.5);
        var intent=offer.intent().withApproach(new ActionIntent.Approach(UUID.randomUUID(),0,endpoint));
        UUID operation=UUID.randomUUID();
        int movement=service.state(encounter).members().get(player.getUUID()).movementTicks();
        service.actions().request(player,new ActionProtocol.Request(service.generation(),encounter,operation,options.version(), intent, optionsProof, player.getId(), GateMeleeChecks.targetId(player, intent.target())));
        h.assertTrue(service.movement().hasPlayerMoveLease(player.getUUID()),"approach did not acquire movement: "+service.lifecycle().results(encounter,0,128).results());
        service.lifecycle().stop(previousEncounter);
        h.assertTrue(service.movement().hasPlayerMoveLease(player.getUUID()) && service.actions().running(player.getUUID()),
            "old encounter cleanup canceled movement/action in a newer encounter");
        h.assertTrue(service.state(encounter).members().get(player.getUUID()).action(),"approach charged attack before execution");
        var start=player.position();
        class Driver {
            int ticks;
            boolean observedCharge;
            void step() {
                if (service.movement().hasPlayerMoveLease(player.getUUID())) {
                    observedCharge |= service.state(encounter).members().get(player.getUUID()).movementTicks()<movement;
                    player.connection.handlePlayerInput(new net.minecraft.network.protocol.game.ServerboundPlayerInputPacket(
                        new net.minecraft.world.entity.player.Input(true,false,false,false,false,false,false)));
                    player.connection.handleMovePlayer(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.PosRot(
                        Math.min(endpoint.x(),player.getX()+.1),player.getY(),player.getZ(),-90,0,true,false));
                }
                if (++ticks<48) h.runAfterDelay(1,this::step);
            }
        }
        var driver = new Driver();
        h.runAfterDelay(1,driver::step);
        h.runAtTickTime(80,()-> {
            try {
                var results=service.lifecycle().results(encounter,0,128).results();
                var result=results.stream().filter(r->r.snapshot().operationId().equals(operation)).findFirst().orElseThrow();
                h.assertTrue(result.outcome()==OperationRecord.Outcome.COMPLETED,"approach attack failed: "+results);
                h.assertTrue(player.position().distanceToSqr(start)>4,"movement packets did not move player");
                h.assertTrue(driver.observedCharge,"approach did not charge movement while its lease was active");
                h.assertTrue(results.stream().anyMatch(r -> r.snapshot().kind()==OperationRecord.Kind.MOVE
                    && r.actualMovementTicks()>0),"approach has no charged movement receipt: "+results);
                h.assertTrue(!service.movement().hasPlayerMoveLease(player.getUUID()) && !service.actions().running(player.getUUID()),"completed attack retained control");
                h.succeed();
            } finally { cleanup.run(); }
        });
    }
}

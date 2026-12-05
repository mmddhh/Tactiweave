package cc.sighs.tactiweave.platform.server.encounter;

import io.github.fatalitaya.combatnexus.combat.api.transaction.CombatOperation;
import cc.sighs.tactiweave.platform.server.runtime.EncounterRuntime;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.gametest.TestPlayers;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;

/** Selection -> discovery -> request -> native melee. Embedded connection, not real client input. */
public final class GateMeleeChecks {
    public static void run(GameTestHelper h) { run(h, false, false, false); }
    public static void approach(GameTestHelper h) { run(h, true, false, false); }
    public static void cow(GameTestHelper h) { run(h, false, true, false); }
    public static void classical(GameTestHelper h) { run(h, false, false, true); }
    private static void run(GameTestHelper h, boolean approach, boolean cow, boolean classical) {
        var level = h.getLevel();
        var base = new BlockPos(classical ? 106001 : cow ? 99001 : approach ? 98001 : 97001, 151, 1);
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
        var mob = (cow ? EntityType.COW : EntityType.CREEPER).create(level,EntitySpawnReason.COMMAND);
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
                if (cow) {
                    // A passive cow no longer joins the player-centered field by presence alone.
                    mob.getRandom().setSeed(731);
                    service.lifecycle().requestStart(player, UUID.randomUUID());
                    UUID encounter = service.encounterOf(player.getUUID());
                    h.assertTrue(encounter != null && !service.state(encounter).members().containsKey(mob.getUUID()),
                        "passive cow must not join the player-centered field");
                    h.succeed();
                    return;
                }
                // The field only admits mobs with an actual hostile lock.
                mob.setTarget(player);
                mob.getRandom().setSeed(731);
                if (classical) {
                    classicalTurn(h, service, player, mob);
                    h.succeed();
                    return;
                }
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
                    var selection = service.actions().selectAndDiscover(player,new ActionProtocol.Query(
                        service.generation(),encounter,UUID.randomUUID(),self,ActionIntent.Hand.MAIN_HAND,3,1,null));
                    h.assertTrue(selection.item() != null && selection.reason().isEmpty(), "slot confirmation failed: " + selection.reason());
                    h.assertTrue(player.getInventory().getSelectedSlot() == 3 && selection.item().slot() == 3, "selection confirmed the wrong slot");
                    h.assertTrue(selection.abilities().stream().anyMatch(a -> a.id().equals("dndturn:melee")), "SELF discovery omitted weapon action row");
                    h.assertTrue(service.state(encounter).members().get(player.getUUID()).action(), "selection spent action");
                    var target = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY,level.dimension().identifier().toString(),mob.getUUID(),null,-1,0,0,0);
                    var options = service.actions().selectAndDiscover(player,new ActionProtocol.Query(
                        service.generation(),encounter,UUID.randomUUID(),target,ActionIntent.Hand.MAIN_HAND,3,2,selection.item()));
                    var offer = options.offers().stream().filter(o -> o.intent().behaviorId().equals("dndturn:melee")).findFirst().orElseThrow();
                    h.assertTrue(offer.reason().isEmpty(),item + " discovery rejected: " + offer.reason());
                    service.useAttackRandomForGameTest(encounter, new Random() {
                        @Override public int nextInt(int bound) { return Math.min(14, bound - 1); }
                    });
                    var nexus = io.github.fatalitaya.combatnexus.combat.api.CombatAccess.find((io.github.fatalitaya.combatnexus.combat.api.WorldLookup)level).orElseThrow();
                    var shieldId = io.github.fatalitaya.combatnexus.api.id.NexusId.parse("dndturn:melee_fixture");
                    if (item == Items.IRON_AXE) {
                        var source = new io.github.fatalitaya.combatnexus.combat.api.CombatSource(shieldId,Optional.empty(),Optional.empty());
                        var definition = new io.github.fatalitaya.combatnexus.combat.shield.api.ShieldDefinition(100,0,Set.of(),Set.of(),Set.of(),0,0,
                            io.github.fatalitaya.combatnexus.combat.shield.api.ShieldDefinition.Stacking.REPLACE_SAME_SOURCE);
                        h.assertTrue(nexus.shields().grant(nexus.issue(CombatOperation.SHIELD),mob.getUUID(),new io.github.fatalitaya.combatnexus.combat.shield.api.ShieldGrant(source,definition,100,OptionalLong.empty())).applied(),"melee shield grant rejected");
                    }
                    UUID op = UUID.randomUUID();
                    var request = new ActionProtocol.Request(service.generation(),encounter,op,options.version(),offer.intent(),false);
                    service.actions().request(player,request);
                    var results = service.lifecycle().results(encounter,0,128).results();
                    var result = results.stream().filter(r -> r.snapshot().operationId().equals(op)).findFirst().orElseThrow();
                    h.assertTrue(result.outcome()==OperationRecord.Outcome.COMPLETED,item+" attack failed: "+results);
                    var trace = results.stream().filter(r -> r.snapshot().kind()==OperationRecord.Kind.ATTACK)
                        .map(OperationRecord.Result::damageTrace).filter(Objects::nonNull).findFirst().orElseThrow();
                    h.assertTrue(trace.weaponDamage() == item.getDefaultInstance().getOrDefault(net.minecraft.core.component.DataComponents.ATTRIBUTE_MODIFIERS,
                        net.minecraft.world.item.component.ItemAttributeModifiers.EMPTY).compute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE,
                        player.getAttributeBaseValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE), net.minecraft.world.entity.EquipmentSlot.MAINHAND),"wrong item damage input");
                    if (trace.hit() && trace.tacticalDamage()>0)
                        h.assertTrue(trace.vanillaAccepted() && trace.evidence().application() != null
                            && trace.evidence().application().outcome() == OperationRecord.Outcome.COMPLETED
                            && (item == Items.IRON_AXE ? trace.evidence().application().shieldLoss() == trace.tacticalDamage() && trace.healthLoss() == 0
                                : trace.healthLoss() > 0),"legal hit lost its actual application evidence");
                    System.out.println("GATE_MELEE item="+item+" hit="+trace.hit()+" healthLoss="+trace.healthLoss());
                    h.assertTrue(!service.state(encounter).members().get(player.getUUID()).action(),"attack did not spend action");
                    float beforeRetry = mob.getHealth();
                    double shieldBeforeRetry = nexus.shields().snapshot(mob.getUUID()).stream().mapToDouble(v -> v.balance()).sum();
                    int count = results.size();
                    service.actions().request(player,request);
                    h.assertTrue(service.lifecycle().results(encounter,0,128).results().size()==count,"retry duplicated attack");
                    h.assertTrue(mob.getHealth() == beforeRetry
                        && nexus.shields().snapshot(mob.getUUID()).stream().mapToDouble(v -> v.balance()).sum() == shieldBeforeRetry,
                        "retry applied health or shield damage twice");
                    nexus.shields().remove(nexus.issue(CombatOperation.SHIELD),mob.getUUID(),shieldId);
                    service.lifecycle().stop(encounter);
                }
                // Native damage interception must settle before the callback returns, not at tick end.
                mob.setTarget(null);
                player.setHealth(player.getMaxHealth());
                player.setItemSlot(EquipmentSlot.CHEST,new ItemStack(Items.IRON_CHESTPLATE));
                player.invulnerableTime = 0;
                service.lifecycle().requestStart(player, UUID.randomUUID());
                UUID intrusionEncounter = service.encounterOf(player.getUUID());
                h.assertTrue(service.encounterOf(mob.getUUID()) == null, "intruder already enrolled");
                service.useAttackRandomForGameTest(intrusionEncounter, new Random(1) {
                    @Override public int nextInt(int bound) { return 14; }
                });
                float health = player.getHealth();
                player.hurtServer(level, level.damageSources().mobAttack(mob), 4);
                var intrusion = service.lifecycle().results(intrusionEncounter, 0, 128).results().stream()
                    .filter(r -> r.snapshot().kind() == OperationRecord.Kind.ATTACK
                        && r.snapshot().owner().equals(mob.getUUID())).findFirst().orElseThrow();
                h.assertTrue(intrusion.terminal() && intrusion.actualDamage() > 0
                    && Math.abs(health - player.getHealth() - intrusion.actualDamage()) < .001,
                    "intrusion was deferred or repeated native damage: result=" + intrusion
                        + " healthBefore=" + health + " healthAfter=" + player.getHealth());
                h.assertTrue(player.getItemBySlot(EquipmentSlot.CHEST).getDamageValue()>0,"resolved melee lost native player armor durability");
                h.assertTrue(service.state(intrusionEncounter).phase() == cc.sighs.tactiweave.domain.encounter.EncounterPhase.ACTIVE,
                    "legal intrusion left encounter in candidate phase");
                var intruderState = cc.sighs.tactiweave.platform.server.action.ActionTestAccess.authority(service.actions())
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
                player.hurtServer(level, level.damageSources().mobAttack(mob), 4);
                h.assertTrue(player.getHealth() == after
                    && service.lifecycle().results(intrusionEncounter, 0, 128).results().size() == count,
                    "repeated native callback settled a second intrusion");
                h.succeed();
            } finally { cleanup.run(); }
        });
    }
    private static void classicalTurn(GameTestHelper h, EncounterRuntime service, net.minecraft.server.level.ServerPlayer player, LivingEntity mob) {
        var scores = new cc.sighs.tactiweave.domain.character.AbilityScores(15, 15, 14, 10, 8, 8);
        cc.sighs.tactiweave.platform.server.character.PlayerCharacterService.create(player, "fighter", "human", scores);
        player.giveExperiencePoints(6500);
        for (int level = 2; level <= 5; level++)
            cc.sighs.tactiweave.platform.server.character.PlayerCharacterService.levelUp(player,
                service.actorStates().state(player.getUUID()).revision(), level,
                new int[] {300, 600, 1800, 3800}[level - 2]);
        cc.sighs.tactiweave.platform.server.character.CharacterSubclass.apply(player, "dndturn:champion");
        var resources = new cc.sighs.tactiweave.platform.server.character.CharacterResources(player);
        resources.settle(resources.reserve(Map.of("twclassical:second_wind", 1)), true);
        player.setHealth(1);
        player.getInventory().setItem(0, new ItemStack(Items.STONE));
        player.getInventory().setSelectedSlot(0);
        service.lifecycle().requestStart(player, UUID.randomUUID());
        var encounter = service.encounterOf(player.getUUID());
        h.assertTrue(encounter != null, "fighter encounter missing");
        var character = service.actorStates().state(player.getUUID()).persistent().character();
        var sheet = com.google.gson.JsonParser.parseString(cc.sighs.tactiweave.platform.server.character.CharacterSheet.json(player, character)).getAsJsonObject();
        h.assertTrue(sheet.get("hpMax").getAsDouble() > player.getMaxHealth()
            && Math.abs(sheet.get("hp").getAsDouble() / sheet.get("hpMax").getAsDouble()
                - player.getHealth() / player.getMaxHealth()) < 0.00001, "encounter HP conversion changed the native health fraction");
        for (int n = 0; n < 3 && !player.getUUID().equals(service.state(encounter).current()); n++)
            service.combat().endCurrentTurn(encounter, UUID.randomUUID(), service.state(encounter).version());
        var dimension = player.level().dimension().identifier().toString();
        var self = new ActionIntent.Target(ActionIntent.TargetKind.SELF, dimension, null, null, -1, 0, 0, 0);
        var target = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY, dimension, mob.getUUID(), null, -1, 0, 0, 0);
        player.setHealth(1);
        use(h, service, player, encounter, self, "twclassical:second_wind");
        h.assertTrue(player.getHealth() > 1 && resources.pools().get("twclassical:second_wind").expended() == 1
                && service.state(encounter).members().get(player.getUUID()).balance().bonusActions() == 0, "Second Wind cost or healing");
        use(h, service, player, encounter, self, "twclassical:action_surge");
        h.assertTrue(service.state(encounter).members().get(player.getUUID()).balance().actions() == 2, "Action Surge did not add an action");
        use(h, service, player, encounter, target, "dndturn:melee");
        var member = service.state(encounter).members().get(player.getUUID());
        h.assertTrue(member.balance().actions() == 1 && member.balance().stepsLeft() == 1, "attack charged the wrong quota");
        if (!player.getUUID().equals(service.state(encounter).current()))
            service.combat().endCurrentTurn(encounter, UUID.randomUUID(), service.state(encounter).version());
        h.assertTrue(player.getUUID().equals(service.state(encounter).current()), "fighter turn did not resume");
        int remaining = service.state(encounter).members().get(player.getUUID()).balance().actions();
        checkDrawCancellation(h, service, player, encounter, target);
        use(h, service, player, encounter, target, "dndturn:melee");
        member = service.state(encounter).members().get(player.getUUID());
        h.assertTrue(member.balance().actions() == remaining && member.balance().stepsLeft() == 0, "follow-up charged another action");
        cc.sighs.tactiweave.gametest.AbilityPageChecks.verify(h, service, encounter, player, self);
        service.lifecycle().stop(encounter);
        var cleric = TestPlayers.survival(h);
        try {
            cleric.setPos(player.position());
            player.setPos(player.position().add(128, 0, 0));
            cleric.connection.resetPosition();
            cc.sighs.tactiweave.platform.server.character.PlayerCharacterService.create(cleric, "cleric", "human", scores);
            cc.sighs.tactiweave.platform.server.character.CharacterSubclass.apply(cleric, "dndturn:life");
            cleric.level().getServer().getCommands().getDispatcher().execute("tactiweave spells prepare healing_word", cleric.createCommandSourceStack());
            ((net.minecraft.world.entity.Mob)mob).setTarget(cleric);
            service.lifecycle().requestStart(cleric, UUID.randomUUID());
            UUID spellEncounter = service.encounterOf(cleric.getUUID());
            h.assertTrue(spellEncounter != null, "cleric encounter missing");
            for (int n = 0; n < 3 && !cleric.getUUID().equals(service.state(spellEncounter).current()); n++)
                service.combat().endCurrentTurn(spellEncounter, UUID.randomUUID(), service.state(spellEncounter).version());
            mob.setHealth(1);
            cleric.getRandom().setSeed(837);
            var dice = net.minecraft.util.RandomSource.create(837);
            int modifier = service.actorStates().state(cleric.getUUID()).persistent().character()
                .modifier(cc.sighs.tactiweave.domain.character.Ability.WIS);
            float expected = Math.min(mob.getMaxHealth(), 1 + 2 + dice.nextInt(4) + dice.nextInt(4) + modifier + 3);
            use(h, service, cleric, spellEncounter, target, "twclassical:healing_word_1");
            var slot = new cc.sighs.tactiweave.platform.server.character.CharacterResources(cleric).pools().get("twclassical:spell_slot_1");
            h.assertTrue(mob.getHealth() == expected && slot.available() == 1 && service.state(spellEncounter).members()
                    .get(cleric.getUUID()).balance().bonusActions() == 0, "Healing Word lost its target, spell-slot cost or bonus action");
            mob.setHealth(mob.getMaxHealth());
            service.combat().random(spellEncounter).setSeed(0);
            use(h, service, cleric, spellEncounter, target, "twclassical:sacred_flame");
            h.assertTrue(mob.getHealth() < mob.getMaxHealth() && new cc.sighs.tactiweave.platform.server.character.CharacterResources(cleric)
                .pools().get("twclassical:spell_slot_1").available() == 1, "Sacred Flame damage or cantrip cost incorrect");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException error) { throw new IllegalStateException(error); }
        finally {
            UUID active = service.encounterOf(cleric.getUUID());
            if (active != null) service.lifecycle().stop(active);
            cleric.level().getServer().getPlayerList().remove(cleric);
        }
    }
    private static void checkDrawCancellation(GameTestHelper h, EncounterRuntime service,
            net.minecraft.server.level.ServerPlayer player, UUID encounter, ActionIntent.Target target) {
        var inventory = player.getInventory();
        var original = inventory.getItem(0);
        var ammunition = inventory.getItem(1);
        inventory.setItem(0, new ItemStack(Items.BOW));
        inventory.setItem(1, new ItemStack(Items.ARROW, 2));
        try {
            var before = service.state(encounter).members().get(player.getUUID()).balance();
            var options = service.actions().selectAndDiscover(player, new ActionProtocol.Query(service.generation(), encounter,
                UUID.randomUUID(), target, ActionIntent.Hand.MAIN_HAND, 0, System.nanoTime(), null));
            var offer = options.offers().stream().filter(o -> o.intent().behaviorId().equals("dndturn:bow")).findFirst().orElseThrow();
            UUID op = UUID.randomUUID();
            service.actions().request(player, new ActionProtocol.Request(service.generation(), encounter, op, options.version(), offer.intent(), false));
            h.assertTrue(service.actions().running(player.getUUID()) && player.isUsingItem(), "bow did not start charging");
            service.actions().cancel(player.getUUID(), "cancel draw");
            service.actions().cancel(player.getUUID(), "repeat cancellation");
            var after = service.state(encounter).members().get(player.getUUID()).balance();
            h.assertTrue(after.actions() == before.actions() && after.stepsLeft() == before.stepsLeft()
                && java.util.Objects.equals(after.sequence(), before.sequence()) && inventory.countItem(Items.ARROW) == 2,
                "cancelled draw changed turn budget, sequence or ammunition");
        } finally {
            inventory.setItem(0, original);
            inventory.setItem(1, ammunition);
        }
    }

    private static void use(GameTestHelper h, EncounterRuntime service, net.minecraft.server.level.ServerPlayer player,
                            UUID encounter, ActionIntent.Target target, String ability) {
        var options = service.actions().selectAndDiscover(player, new ActionProtocol.Query(service.generation(), encounter,
                UUID.randomUUID(), target, ActionIntent.Hand.MAIN_HAND, 0, System.nanoTime(), null));
        var offer = options.offers().stream().filter(o -> o.intent().behaviorId().equals(ability)).findFirst().orElseThrow(
                () -> new IllegalStateException(ability + " missing: " + options.reason()));
        h.assertTrue(offer.reason().isEmpty(), ability + " discovery rejected: " + offer.reason());
        UUID op = UUID.randomUUID();
        service.actions().request(player, new ActionProtocol.Request(service.generation(), encounter, op, options.version(), offer.intent(), false));
        var result = service.lifecycle().results(encounter, 0, 128).results().stream()
                .filter(r -> r.snapshot().operationId().equals(op) && r.terminal()).findFirst().orElseThrow();
        h.assertTrue(result.outcome() == OperationRecord.Outcome.COMPLETED, ability + " failed: " + result.reason());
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
        var options=service.actions().selectAndDiscover(player,new ActionProtocol.Query(service.generation(),encounter,UUID.randomUUID(),targetValue,ActionIntent.Hand.MAIN_HAND, 0, System.nanoTime(), null));
        var offer=options.offers().stream().filter(o->o.intent().behaviorId().equals("dndturn:melee")).findFirst().orElseThrow(() -> new IllegalStateException("melee discovery: " + options));
        var endpoint=new ActionIntent.Point(base.getX()+3.5,base.getY(),base.getZ()+.5);
        var intent=offer.intent().withApproach(new ActionIntent.Approach(UUID.randomUUID(),0,endpoint));
        UUID operation=UUID.randomUUID();
        int movement=service.state(encounter).members().get(player.getUUID()).movementTicks();
        service.actions().request(player,new ActionProtocol.Request(service.generation(),encounter,operation,options.version(),intent,false));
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

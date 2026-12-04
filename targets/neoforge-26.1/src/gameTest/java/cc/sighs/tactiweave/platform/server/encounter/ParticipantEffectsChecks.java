package cc.sighs.tactiweave.platform.server.encounter;
import cc.sighs.tactiweave.platform.server.runtime.EncounterRuntime;

import cc.sighs.tactiweave.domain.encounter.EncounterPhase;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.gametest.TestPlayers;
import cc.sighs.tactiweave.platform.server.persistence.CombatSavedData;
import cc.sighs.tactiweave.platform.server.persistence.PersistenceTestAccess;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingHealEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.MobEffectEvent;

public final class ParticipantEffectsChecks {
    private static final net.neoforged.neoforge.registries.DeferredRegister<MobEffect> EFFECTS =
        net.neoforged.neoforge.registries.DeferredRegister.create(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT, "effect_extension");
    private static final java.util.function.Supplier<MobEffect> BASIC = EFFECTS.register("basic", () -> new MobEffect(MobEffectCategory.BENEFICIAL, 1) {});
    private static int unknownCalls;
    private static final java.util.function.Supplier<MobEffect> UNKNOWN = EFFECTS.register("special", () -> new MobEffect(MobEffectCategory.BENEFICIAL, 2) {
        @Override public boolean applyEffectTick(net.minecraft.server.level.ServerLevel level, LivingEntity actor, int amplifier) { unknownCalls++; return true; }
        @Override public boolean shouldApplyEffectTickThisTick(int ticks, int amplifier) { return true; }
    });
    public static void register(net.neoforged.bus.api.IEventBus bus) { EFFECTS.register(bus); }

    public static void registry(GameTestHelper helper) {
        var effects = net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT;
        for (var entry : effects.listElements().toList()) {
            var id = entry.key().identifier();
            if (!id.getNamespace().equals("minecraft")) continue;
            var instance = new MobEffectInstance(entry, 260);
            var adapter = cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.resolve(entry.value());
            boolean supported = cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.supported(instance);
            boolean nexus = io.github.fatalitaya.combatnexus.effect.platform.NativeEffectBridge.managed(entry);
            System.out.println("VANILLA_EFFECT_AUDIT " + id + " " + (nexus ? "COMBAT_NEXUS" : "NATIVE") + " " + adapter.id() + " " + supported);
            helper.assertTrue(nexus || supported, "vanilla effect lacks an owner and a callback adapter: " + id);
        }
        helper.succeed();
    }

    private static float exhaustion(ServerPlayer player) {
        var output = net.minecraft.world.level.storage.TagValueOutput.createWithoutContext(net.minecraft.util.ProblemReporter.DISCARDING);
        player.getFoodData().addAdditionalSaveData(output);
        return output.buildResult().getFloat("foodExhaustionLevel").orElseThrow();
    }
    private record Arena(ServerPlayer player,EncounterRuntime service,BlockPos base,Runnable cleanup) {}
    private static Arena arena(GameTestHelper h,int offset) {
        var level=h.getLevel();var base=h.absolutePos(new BlockPos(offset,190,1));var forced=new HashSet<Long>();
        for(int x=(base.getX()-24)>>4;x<=(base.getX()+24)>>4;x++) for(int z=(base.getZ()-24)>>4;z<=(base.getZ()+24)>>4;z++) {
            level.getChunk(x,z);if(level.setChunkForced(x,z,true))forced.add(ChunkPos.pack(x,z));
        }
        level.waitForEntities(net.minecraft.world.level.ChunkPos.containing(base), 1);
        for(var p:BlockPos.betweenClosed(base.offset(-3,-1,-3),base.offset(4,4,3)))
            level.setBlockAndUpdate(p,p.getY()<base.getY()?Blocks.STONE.defaultBlockState():Blocks.AIR.defaultBlockState());
        var player=TestPlayers.survival(h);
        player.setPos(base.getX()+.5,base.getY(),base.getZ()+.5);
        player.getFoodData().setFoodLevel(10);player.getFoodData().setSaturation(0);
        var service=ServerRuntime.encounters(level.getServer());
        Runnable cleanup=()->{var id=service.encounterOf(player.getUUID());if(id!=null)service.lifecycle().stop(id);
            for(long key:forced){var c=ChunkPos.unpack(key);level.setChunkForced(c.x(),c.z(),false);}forced.clear();};
        return new Arena(player,service,base,cleanup);
    }
    private static void ready(GameTestHelper h,Arena a) {
        var id=a.service.encounterOf(a.player.getUUID());
        h.assertTrue(id!=null && a.service.state(id).phase()==EncounterPhase.CANDIDATE
            && a.player.getUUID().equals(a.service.state(id).current()),"waiting for next owner turn");
    }
    private static void end(Arena a) {
        var id=a.service.encounterOf(a.player.getUUID());
        a.service.combat().endTurn(id,a.player,UUID.randomUUID(),a.service.state(id).version());
    }
    public static void darknessClock(GameTestHelper h) {
        var a = arena(h, 129001);
        var player = a.player;
        int[] before = new int[2];
        h.runAtTickTime(299, a.cleanup);
        h.startSequence().thenIdle(30).thenExecute(() -> {
            a.service.lifecycle().requestStart(player, UUID.randomUUID());
            ready(h, a);
            player.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 260));
            before[0] = player.getEffect(MobEffects.DARKNESS).getDuration();
            before[1] = darknessTicks(player);
        }).thenIdle(40).thenExecute(() -> {
            try {
                ready(h, a);
                var nativeView = player.getEffect(MobEffects.DARKNESS);
                int projected = nativeView == null ? 0 : nativeView.getDuration();
                int actual = darknessTicks(player);
                h.assertTrue(actual == before[1] && projected == before[0],
                    "waiting changed darkness: native " + before[0] + " -> " + projected
                        + ", CombatNexus " + before[1] + " -> " + actual);
            } finally { a.cleanup.run(); }
        }).thenSucceed();
    }

    public static void budgetedClock(GameTestHelper h) {
        var arena = arena(h, 128001);
        var player = arena.player;
        var operation = UUID.randomUUID();
        long[] version = {0};
        h.runAtTickTime(119, arena.cleanup);
        h.startSequence().thenIdle(30).thenExecute(() -> {
            // Rebind a clock with a persisted quantum larger than one upstream tick's 2048-request budget.
            cc.sighs.tactiweave.platform.server.effect.vanilla.EffectClockTestAccess.bind(player, 3072);
            arena.service.lifecycle().requestStart(player, UUID.randomUUID());
            ready(h, arena);
            player.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 5000));
            player.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 5000));
            player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(200);
            player.setHealth(10);
            var id = arena.service.encounterOf(player.getUUID());
            version[0] = arena.service.state(id).version();
            var accepted = arena.service.combat().endTurn(id, player, operation, version[0]);
            h.assertTrue(!accepted.terminal() && arena.service.combat().endTurn(id, player, operation, version[0]).equals(accepted),
                    "pending effect turn did not return the original admission");
        }).thenWaitUntil(() -> {
            var id = arena.service.encounterOf(player.getUUID());
            var result = arena.service.combat().endTurn(id, player, operation, version[0]);
            h.assertTrue(result.terminal(), "waiting for the effect clock to finish");
            h.assertTrue(darknessTicks(player) == 3072 && Math.abs(player.getHealth() - 71.44) < .001,
                    "resumed effect round repeated recovery or advanced the wrong duration");
        }).thenExecute(arena.cleanup).thenSucceed();
    }

    private static int darknessTicks(ServerPlayer player) {
        var world = io.github.fatalitaya.combatnexus.combat.api.CombatAccess.find(
            (io.github.fatalitaya.combatnexus.combat.api.WorldLookup)player.level()).orElseThrow();
        return world.effects().snapshot(player.getUUID()).stream()
            .filter(effect -> effect.definition().toString().equals("minecraft:darkness"))
            .mapToInt(effect -> Math.toIntExact(effect.remainingTicks().orElse(-1))).findFirst().orElse(0);
    }

    public static void effects(GameTestHelper h) {
        var a=arena(h,125001);var player=a.player;var service=a.service;
        boolean[] cancelOmenExpiry={false};
        boolean[] cancelExpiry={false},cancelDamage={false},cancelDeath={false},cancelHealing={false};
        Consumer<MobEffectEvent.Expired> expiration=e->{if(e.getEntity()==player && e.getEffectInstance().getEffect().equals(MobEffects.REGENERATION)&&cancelExpiry[0])e.setCanceled(true);
            if(e.getEntity()==player && e.getEffectInstance().is(MobEffects.RAID_OMEN) && cancelOmenExpiry[0])e.setCanceled(true);};
        Consumer<LivingIncomingDamageEvent> damage=e->{if(e.getEntity()==player && e.getSource().is(DamageTypes.WITHER)&&cancelDamage[0])e.setCanceled(true);};
        Consumer<LivingDeathEvent> death=e->{if(e.getEntity()==player && cancelDeath[0]){player.setHealth(1);e.setCanceled(true);}};
        Consumer<LivingHealEvent> healing=e->{if(e.getEntity()==player && cancelHealing[0])e.setCanceled(true);};
        NeoForge.EVENT_BUS.addListener(expiration);NeoForge.EVENT_BUS.addListener(damage);NeoForge.EVENT_BUS.addListener(death);NeoForge.EVENT_BUS.addListener(healing);
        Runnable cleanup=()->{NeoForge.EVENT_BUS.unregister(expiration);NeoForge.EVENT_BUS.unregister(damage);NeoForge.EVENT_BUS.unregister(death);NeoForge.EVENT_BUS.unregister(healing);a.cleanup.run();};
        h.runAtTickTime(599,cleanup);
        int[] bodyTicks={0};
        long[] rejectedOmenCallbacks={0};
        ActionProtocol.Request[] drink={null};
        h.startSequence().thenIdle(30).thenExecute(()->{
            service.lifecycle().requestStart(player,UUID.randomUUID());ready(h,a);
            player.setHealth(10);player.addEffect(new MobEffectInstance(MobEffects.REGENERATION,31));
            unknownCalls=0;
            player.addEffect(new MobEffectInstance(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.wrapAsHolder(BASIC.get()), 91));
            player.addEffect(new MobEffectInstance(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.wrapAsHolder(UNKNOWN.get()), 91));
            player.addEffect(new MobEffectInstance(MobEffects.HUNGER,31));
            try {
                cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.register(new cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.Adapter(
                    "effect_extension:late",1,e->false,Set.of(),cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.Tick.NONE));
                throw new AssertionError("late effect registration accepted");
            } catch (IllegalStateException expected) { }

            player.addEffect(new MobEffectInstance(MobEffects.SPEED,91,0));
            player.addEffect(new MobEffectInstance(MobEffects.SPEED,31,1));bodyTicks[0]=player.tickCount;
        }).thenIdle(37).thenExecute(()->{
            var regeneration = player.getEffect(MobEffects.REGENERATION);
            h.assertTrue(player.getHealth()==10 && regeneration != null && regeneration.getDuration()==60,
                "real waiting consumed effect duration or regenerated health: health=" + player.getHealth() + " duration=" + (regeneration == null ? null : regeneration.getDuration()) + " member=" + service.encounterOf(player.getUUID()));
            h.assertTrue(player.tickCount>bodyTicks[0],"effect pause froze ordinary player body");
            var basic=player.getEffect(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.wrapAsHolder(BASIC.get()));
            var unknown=player.getEffect(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.wrapAsHolder(UNKNOWN.get()));
            h.assertTrue(unknownCalls==0 && basic.getDuration()==120 && unknown.getDuration()==120,"extension effects used wall time");
            var projected=service.vanillaEffects().describe(player,unknown);
            h.assertTrue(projected.support()==cc.sighs.tactiweave.domain.effect.EffectSnapshot.NativeSupport.NEEDS_ADAPTER && projected.remainingRounds()==4,
                "unadapted effect support not projected");
            h.assertTrue(service.vanillaEffects().describe(player,basic).support()==cc.sighs.tactiweave.domain.effect.EffectSnapshot.NativeSupport.MANAGED,
                "non-minecraft basic effect rejected");
            service.persistIfChanged();var saved=player.level().getServer().getDataStorage().computeIfAbsent(CombatSavedData.TYPE).envelope();
            var duration=saved.participantEffects().get(player.getUUID()).effects().get("minecraft:regeneration").getFirst().duration();
            h.assertTrue(duration.rounds()==2 && duration.time().ticks()==30,"checkpoint lost captured effect rounds");
            var isolated=EncounterRuntime.restoreForGameTest(player.level().getServer(),PersistenceTestAccess.saved(player.level().getServer().getDataStorage().computeIfAbsent(CombatSavedData.TYPE).json()));
            h.assertTrue(isolated.vanillaEffects().reconcile(player),"unchanged native effect failed restart reconciliation");
            var originalOwner=saved.participantEffects().get(player.getUUID());
            var mismatched=new HashMap<>(originalOwner.effects());
            var timer=mismatched.get("minecraft:regeneration").getFirst();
            mismatched.put("minecraft:regeneration",List.of(new cc.sighs.tactiweave.platform.server.checkpoint.VanillaEffectSettlementState.Timer(
                timer.instance(),timer.amplifier(),timer.expectedNativeTicks(),timer.duration(),timer.adapter(),timer.semanticVersion()+1)));
            isolated.vanillaEffects().restore(Map.of(player.getUUID(),new cc.sighs.tactiweave.platform.server.checkpoint.VanillaEffectSettlementState.Owner(mismatched,originalOwner.fire())),Map.of());
            h.assertTrue(!isolated.vanillaEffects().reconcile(player) && player.getHealth()==10,"semantic mismatch restored or replayed native effect");
            var id=service.encounterOf(player.getUUID());long version=service.state(id).version();var operation=UUID.randomUUID();
            float exhaustion=exhaustion(player);
            var result=service.combat().endTurn(id,player,operation,version);
            h.assertTrue(Math.abs(exhaustion(player)-exhaustion-.15f)<1e-5,
                "hunger did not consume captured effective ticks");
            h.assertTrue(unknownCalls==0 && unknown.getDuration()==90 && basic.getDuration()==90,"extension round duration or callback isolation lost");
            h.assertTrue(Math.abs(player.getHealth()-10.6)<1e-5 && player.getEffect(MobEffects.REGENERATION).getDuration()==30,"first owner turn did not settle 0.6 and one round");
            h.assertTrue(service.combat().endTurn(id,player,operation,version).equals(result) && Math.abs(player.getHealth()-10.6)<1e-5,"end-turn retry repeated status effects");
        }).thenWaitUntil(()->ready(h,a)).thenIdle(7).thenExecute(()->{
            cancelExpiry[0]=true;end(a);
            h.assertTrue(Math.abs(player.getHealth()-11.2)<1e-5 && player.getEffect(MobEffects.REGENERATION).getDuration()==0,
                "full final-round regeneration or cancellable expiration lost");
            var speed=player.getEffect(MobEffects.SPEED);
            h.assertTrue(speed.getAmplifier()==0 && speed.getDuration()==60,"hidden effect did not age/promote with native attribute refresh");
            cancelExpiry[0]=false;
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.setHealth(1.1f);player.addEffect(new MobEffectInstance(MobEffects.POISON,1));end(a);
            h.assertTrue(Math.abs(player.getHealth()-1)<1e-5 && !player.hasEffect(MobEffects.POISON)
                && !player.hasEffect(MobEffects.REGENERATION),"poison floor, same-turn expiration or canceled-expiry retry failed");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.setHealth(10);player.invulnerableTime=17;player.addEffect(new MobEffectInstance(MobEffects.WITHER,1));cancelDamage[0]=true;
            end(a);cancelDamage[0]=false;
            h.assertTrue(player.getHealth()==10 && player.invulnerableTime==17 && !player.hasEffect(MobEffects.WITHER),"native damage cancellation/ownership lost");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.addEffect(new MobEffectInstance(MobEffects.REGENERATION,1));cancelHealing[0]=true;
            end(a);cancelHealing[0]=false;
            h.assertTrue(player.getHealth()==10 && !player.hasEffect(MobEffects.REGENERATION),"native healing cancellation lost");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.setHealth(player.getMaxHealth()-.1f);player.addEffect(new MobEffectInstance(MobEffects.REGENERATION,1));end(a);
            h.assertTrue(player.getHealth()==player.getMaxHealth(),"fractional regeneration exceeded native maximum health");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.setHealth(10);
            player.getInventory().setSelectedSlot(0);
            var potion=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.POTION);
            potion.set(net.minecraft.core.component.DataComponents.POTION_CONTENTS,new net.minecraft.world.item.alchemy.PotionContents(net.minecraft.world.item.alchemy.Potions.HEALING));
            player.getInventory().setItem(0,potion);
            var id=service.encounterOf(player.getUUID());
            var self=new ActionIntent.Target(ActionIntent.TargetKind.SELF,player.level().dimension().identifier().toString(),null,null,-1,0,0,0);
            var options=service.actions().selectAndDiscover(player,new ActionProtocol.Query(service.generation(),id,UUID.randomUUID(),self,ActionIntent.Hand.MAIN_HAND, 0, System.nanoTime(), null));
            var offer=options.offers().stream().filter(o->o.intent().behaviorId().equals("dndturn:consume")).findFirst().orElseThrow();
            h.assertTrue(offer.reason().isEmpty(),"healing potion unavailable: "+offer.reason());
            drink[0]=new ActionProtocol.Request(service.generation(),id,UUID.randomUUID(),options.version(),offer.intent(),false);
            service.actions().request(player,drink[0]);
        }).thenWaitUntil(()->{
            var id=drink[0].encounter();
            var result=service.lifecycle().results(id,0,256).results().stream().filter(v->v.snapshot().operationId().equals(drink[0].operation())).findFirst().orElse(null);
            h.assertTrue(result!=null,"drinking has not finished");
            h.assertTrue(result.outcome()==cc.sighs.tactiweave.domain.encounter.operation.OperationRecord.Outcome.COMPLETED,"drink failed: "+result);
            h.assertTrue(player.getHealth()==14 && player.getMainHandItem().is(net.minecraft.world.item.Items.GLASS_BOTTLE),"instant healing or bottle consumption lost");
            service.actions().request(player,drink[0]);
            h.assertTrue(player.getHealth()==14 && !service.state(id).members().get(player.getUUID()).action(),"instant retry repeated healing or refunded action");
            var display=service.vanillaEffects().display(player);
            h.assertTrue(display.stream().filter(e->e.instant() && e.id().equals("minecraft:instant_health")).count()==1,
                "instant application/retry lost or duplicated display receipt");
        }).thenExecute(()->{
            end(a);
            h.assertTrue(service.vanillaEffects().display(player).stream().anyMatch(e->e.instant() && e.id().equals("minecraft:instant_health")),
                "owner turn end cleared instant display before environment boundary");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            h.assertTrue(service.vanillaEffects().display(player).stream().noneMatch(e->e.instant()),
                "environment turn completion retained instant display");
            player.setHealth(10); player.invulnerableTime=0;
            var potion=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.POTION);
            potion.set(net.minecraft.core.component.DataComponents.POTION_CONTENTS,new net.minecraft.world.item.alchemy.PotionContents(net.minecraft.world.item.alchemy.Potions.HARMING));
            player.getInventory().setItem(0,potion);
            var id=service.encounterOf(player.getUUID());
            var self=new ActionIntent.Target(ActionIntent.TargetKind.SELF,player.level().dimension().identifier().toString(),null,null,-1,0,0,0);
            var options=service.actions().selectAndDiscover(player,new ActionProtocol.Query(service.generation(),id,UUID.randomUUID(),self,ActionIntent.Hand.MAIN_HAND, 0, System.nanoTime(), null));
            var offer=options.offers().stream().filter(o->o.intent().behaviorId().equals("dndturn:consume")).findFirst().orElseThrow();
            drink[0]=new ActionProtocol.Request(service.generation(),id,UUID.randomUUID(),options.version(),offer.intent(),false);
            service.actions().request(player,drink[0]);
        }).thenWaitUntil(()->{
            var result=service.lifecycle().results(drink[0].encounter(),0,256).results().stream().filter(v->v.snapshot().operationId().equals(drink[0].operation())).findFirst().orElse(null);
            h.assertTrue(result!=null,"harm potion has not finished");
            h.assertTrue(result.outcome()==cc.sighs.tactiweave.domain.encounter.operation.OperationRecord.Outcome.COMPLETED,"harm potion failed: "+result);
            h.assertTrue(player.getHealth()==4,"instant harm did not apply native six damage");
            service.actions().request(player,drink[0]);
            h.assertTrue(player.getHealth()==4,"instant harm retry repeated damage");
        }).thenExecute(()->end(a)).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.setRaidOmenPosition(a.base.offset(100,0,0));
            player.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN,31));
            end(a);
            h.assertTrue(player.getEffect(MobEffects.RAID_OMEN).getDuration()==30,"raid omen fired before its final boundary");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            cancelOmenExpiry[0]=true;
            end(a);
            h.assertTrue(player.getEffect(MobEffects.RAID_OMEN).getDuration()==0,"raid omen expiry cancellation lost");
            service.persistIfChanged();
            var saved=player.level().getServer().getDataStorage().computeIfAbsent(CombatSavedData.TYPE).envelope();
            rejectedOmenCallbacks[0]=saved.turnSettlements().values().stream().flatMap(v->v.observations().stream())
                .filter(v->"REJECTED_POSITION".equals(v.details().get("omen"))).count();
            h.assertTrue(rejectedOmenCallbacks[0]==1,"out-of-field raid creation was not observed exactly once");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            end(a);
            h.assertTrue(player.getEffect(MobEffects.RAID_OMEN).getDuration()==0,"canceled omen restarted its timer");
            service.persistIfChanged();
            var saved=player.level().getServer().getDataStorage().computeIfAbsent(CombatSavedData.TYPE).envelope();
            h.assertTrue(saved.turnSettlements().values().stream().flatMap(v->v.observations().stream())
                .filter(v->"REJECTED_POSITION".equals(v.details().get("omen"))).count()==rejectedOmenCallbacks[0],
                "canceled expiry replayed raid creation callback");
            cancelOmenExpiry[0]=false;
            player.removeEffect(MobEffects.RAID_OMEN); player.clearRaidOmenPosition();
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            // Native raid creation queries POIs over 64 blocks. Only the fixture loads those dependencies.
            for(int x=(a.base.getX()>>4)-5;x<=(a.base.getX()>>4)+5;x++)
                for(int z=(a.base.getZ()>>4)-5;z<=(a.base.getZ()>>4)+5;z++) h.getLevel().getChunk(x,z);
            player.setRaidOmenPosition(a.base);
            player.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN,1));
            end(a);
            var raid=h.getLevel().getRaidAt(a.base);
            h.assertTrue(raid!=null && player.getRaidOmenPosition()==null && !player.hasEffect(MobEffects.RAID_OMEN),
                "final omen boundary did not create and consume native raid");
            raid.stop();
            var poi=h.getLevel().getPoiManager();
            var home=h.getLevel().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.POINT_OF_INTEREST_TYPE)
                .getOrThrow(net.minecraft.world.entity.ai.village.poi.PoiTypes.HOME);
            poi.add(a.base,home);
            h.assertTrue(poi.take(t->t.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.HOME),(t,p)->p.equals(a.base),a.base,1).isPresent(),
                "village fixture failed to occupy home POI");
        }).thenWaitUntil(()->{
            ready(h,a); h.assertTrue(h.getLevel().isVillage(a.base),"waiting for native village POI distance tracker");
        }).thenExecute(()->{
            player.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN,31));
            player.addEffect(new MobEffectInstance(MobEffects.BAD_OMEN,31));
            end(a);
            h.assertTrue(!player.hasEffect(MobEffects.BAD_OMEN) && player.getEffect(MobEffects.RAID_OMEN).getDuration()==600,
                "bad omen conversion refreshed raid omen but settlement aged it again");
            h.getLevel().getPoiManager().remove(a.base);
            player.removeEffect(MobEffects.RAID_OMEN); player.clearRaidOmenPosition();
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.setHealth(.5f);player.addEffect(new MobEffectInstance(MobEffects.WITHER,1));cancelDeath[0]=true;
            end(a);cancelDeath[0]=false;
            h.assertTrue(player.isAlive() && service.isMember(player.getUUID()),"canceled player death removed membership");
        }).thenWaitUntil(()->ready(h,a)).thenExecute(()->{
            player.setHealth(.5f);player.addEffect(new MobEffectInstance(MobEffects.WITHER,1));
            var id=service.encounterOf(player.getUUID());var operation=UUID.randomUUID();long version=service.state(id).version();
            var result=service.combat().endTurn(id,player,operation,version);
            h.assertTrue(!player.isAlive() && !service.isMember(player.getUUID()),"lethal end-turn effect did not clean membership");
            h.assertTrue(service.combat().endTurn(id,player,operation,version).equals(result),"dead participant's boundary retry did not return canonical result");
            cleanup.run();
        }).thenSucceed();
    }
    public static void fire(GameTestHelper h) {
        var a=arena(h,127001);var level=h.getLevel();var service=a.service;
        for (var pos:BlockPos.betweenClosed(a.base.offset(-3,4,-3),a.base.offset(4,4,3)))
            level.setBlockAndUpdate(pos,Blocks.STONE.defaultBlockState()); // Fire timing requires a dry fixture.
        var cow=EntityType.COW.create(level,EntitySpawnReason.COMMAND);cow.setNoAi(true);cow.setPersistenceRequired();
        cow.setPos(a.base.getX()+1.5,a.base.getY(),a.base.getZ()+.5);level.addFreshEntity(cow);
        Runnable cleanup=()->{a.cleanup.run();cow.discard();};h.runAtTickTime(119,cleanup);
        int[] ticks={0};
        float initialHealth=cow.getHealth();
        h.startSequence().thenIdle(30).thenWaitUntil(()->{
            h.assertTrue(level.getEntity(cow.getUUID())==cow
                && level.getEntitiesOfClass(Mob.class,a.player.getBoundingBox().inflate(4)).contains(cow),
                "fire fixture cow is not yet visible in native discovery: "+cow.position()+" player="+a.player.position());
        }).thenExecute(()->{
            cow.setTarget(a.player); // Explicit hostility; neutral animals do not auto-enroll.
            service.lifecycle().requestStart(a.player,UUID.randomUUID());
            var id=service.encounterOf(a.player.getUUID());
            h.assertTrue(id.equals(service.encounterOf(cow.getUUID())),"fire fixture cow missing");
        }).thenWaitUntil(()->{
            var id=service.encounterOf(cow.getUUID());
            h.assertTrue(id!=null,"waiting for fire encounter");
            if (service.state(id).phase()!=EncounterPhase.ACTIVE) {
                if (a.player.getUUID().equals(service.state(id).current()))
                    service.combat().attack(a.player,cow.getUUID(),UUID.randomUUID(),service.state(id).version());
                else if (cow.getUUID().equals(service.state(id).current()))
                    service.combat().endCurrentTurn(id,UUID.randomUUID(),service.state(id).version());
            }
            h.assertTrue(service.state(id).phase()==EncounterPhase.ACTIVE,"waiting for committed hostile activation");
        }).thenWaitUntil(()->{
            var id=service.encounterOf(cow.getUUID());
            h.assertTrue(id!=null,"waiting for fire encounter");
            if (a.player.getUUID().equals(service.state(id).current()))
                service.combat().endCurrentTurn(id,UUID.randomUUID(),service.state(id).version());
            h.assertTrue(cow.getUUID().equals(service.state(id).current()),"waiting for fire owner turn");
        }).thenExecute(()->{
            var id=service.encounterOf(cow.getUUID());
            cow.setHealth(initialHealth); cow.invulnerableTime=0;
            cow.setRemainingFireTicks(31);
            service.combat().endCurrentTurn(id,UUID.randomUUID(),service.state(id).version());
            h.assertTrue(Math.abs(cow.getHealth()-(initialHealth-1.5))<1e-5 && cow.getRemainingFireTicks()==30,"Mob fire did not settle fractional 1.5 on first turn");
            ticks[0]=cow.tickCount;
        }).thenIdle(11).thenExecute(()->{
            h.assertTrue(Math.abs(cow.getHealth()-(initialHealth-1.5))<1e-5 && cow.getRemainingFireTicks()==30 && cow.tickCount>ticks[0],"thinking advanced fire or froze body: health="+cow.getHealth()+" fire="+cow.getRemainingFireTicks()+" ticks="+cow.tickCount+" initial="+ticks[0]+" state="+service.state(service.encounterOf(cow.getUUID())));
            var id=service.encounterOf(cow.getUUID());service.lifecycle().stop(id);
            h.assertTrue(cow.getRemainingFireTicks()==30,"exit lost remaining round conversion");
        }).thenIdle(4).thenExecute(()->{
            h.assertTrue(cow.getRemainingFireTicks()<30 && cow.getRemainingFireTicks()>0,"exit did not resume native fire time");
            cleanup.run();
        }).thenSucceed();
    }
}

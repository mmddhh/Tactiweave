package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.ai.AiPlanner;
import cc.sighs.tactiweave.platform.server.action.ActionTestAccess;
import cc.sighs.tactiweave.platform.server.ai.AiTestAccess;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import cc.sighs.tactiweave.domain.encounter.EncounterPhase;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ChunkPos;

final class MobAbilityChecks {
    private enum Case {
        LEGENDARY(EntityType.WITHER, "dndturn:content_action"),
        GUARDIAN(EntityType.GUARDIAN, "dndturn:content_action"),
        PILLAGER(EntityType.PILLAGER, "dndturn:content_action"),
        CROSSBOW(EntityType.PILLAGER, "dndturn:content_action"),
        EVOKER(EntityType.EVOKER, "dndturn:evoker_summon"),
        POTION(EntityType.WITCH, "twclassical:throw_potion"),
        WITCH(EntityType.WITCH, "twclassical:drink_healing"),
        WARDEN_MELEE(EntityType.WARDEN, "dndturn:content_action"),
        WARDEN_NATURAL(EntityType.WARDEN, "dndturn:content_action"),
        DARKNESS(EntityType.WARDEN, "minecraft:darkness");
        final EntityType<? extends Mob> type;
        final String ability;
        Case(EntityType<? extends Mob> type, String ability) { this.type = type; this.ability = ability; }
    }

    static void register() {
        for (var scenario : Case.values())
            LocalTimeGameTests.TEST_FUNCTIONS.register("mob_ability_" + scenario.name().toLowerCase(java.util.Locale.ROOT),
                () -> h -> run(h, scenario));
    }

    private static void run(GameTestHelper h, Case scenario) {
        var level = h.getLevel();
        var base = new BlockPos(251001 + 1000 * scenario.ordinal(), 185, 1);
        var forced = new java.util.ArrayList<ChunkPos>();
        for (int x = (base.getX()-32)>>4; x <= (base.getX()+32)>>4; x++)
            for (int z = -2; z <= 2; z++) {
                level.getChunk(x,z);
                if (level.setChunkForced(x,z,true)) forced.add(new ChunkPos(x,z));
            }
        level.waitForEntities(ChunkPos.containing(base), 1);
        var service = ServerRuntime.encounters(level.getServer());
        boolean restart = scenario == Case.GUARDIAN && "dndturn:mob_ability_guardian".equals(System.getenv("TACTIWEAVE_RESTART_TEST"));
        var marker = level.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("guardian-aim.properties");
        if (restart && java.nio.file.Files.exists(marker)) {
            var saved = new java.util.Properties();
            try (var in = java.nio.file.Files.newInputStream(marker)) { saved.load(in); }
            catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            var actorId = UUID.fromString(saved.getProperty("actor"));
            var effect = service.actorStates().state(actorId).runtime().effects().values().stream()
                .filter(e -> e.targetBinding() != null).findFirst().orElseThrow();
            h.assertTrue(!service.generation().toString().equals(saved.getProperty("generation"))
                && effect.remaining() == 2 && effect.targetBinding().target().toString().equals(saved.getProperty("target"))
                && effect.targetBinding().action().equals(saved.getProperty("action")), "guardian aim changed across restart");
            for (var pos : forced) level.setChunkForced(pos.x(), pos.z(), false);
            System.out.println("GUARDIAN_RESTART_VERIFIED");
            h.succeed();
            return;
        }
        var player = TestPlayers.survival(h);
        player.setNoGravity(true);
        player.setPos(base.getX()+.5, base.getY(), .5);
        player.connection.resetPosition();
        if (scenario == Case.WARDEN_MELEE || scenario == Case.WARDEN_NATURAL) {
            player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(200);
            player.setHealth(200);
        }
        var mob = scenario.type.create(level, EntitySpawnReason.COMMAND);
        mob.setPos(player.getX() + (scenario == Case.WARDEN_MELEE ? 2 : 5), player.getY(), player.getZ());
        mob.setNoAi(true);
        mob.setNoGravity(true);
        mob.setPersistenceRequired();
        level.addFreshEntity(mob);
        if (scenario == Case.PILLAGER || scenario == Case.CROSSBOW) mob.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
        if (scenario == Case.WITCH) mob.setHealth(4);
        Runnable cleanup = () -> {
            var id = service.encounterOf(player.getUUID());
            if (id != null) service.lifecycle().stop(id);
            mob.discard();
            level.getServer().getPlayerList().remove(player);
            for (var pos : forced) level.setChunkForced(pos.x(), pos.z(), false);
        };
        h.runAtTickTime(299, cleanup);
        if (scenario == Case.WARDEN_NATURAL) {
            h.startSequence().thenIdle(20).thenExecute(() -> {
                if (mob instanceof net.minecraft.world.entity.monster.warden.Warden warden) warden.setAttackTarget(player);
                else mob.setTarget(player);
                service.lifecycle().requestStart(player, UUID.randomUUID());
            }).thenIdle(40).thenExecute(() -> {
                var id = service.encounterOf(mob.getUUID());
                h.assertTrue(id != null, "warden not admitted");
                var st = service.state(id);
                if (player.getUUID().equals(st.current()))
                    service.combat().endTurn(id, player, UUID.randomUUID(), st.version());
            }).thenIdle(90).thenExecute(() -> {
                var id = service.encounterOf(mob.getUUID());
                h.assertTrue(id != null, "encounter ended before the warden attack");
                h.assertTrue(player.getHealth() < 200,
                    "warden did not attack; current=" + service.state(id).current());
            }).thenSucceed();
            return;
        }
        var sequence = h.startSequence().thenIdle(20).thenExecute(() -> {
            if (mob instanceof net.minecraft.world.entity.monster.warden.Warden warden) warden.setAttackTarget(player);
            else mob.setTarget(player);
            service.lifecycle().requestStart(player, UUID.randomUUID());
        }).thenWaitUntil(() -> {
            var id = service.encounterOf(mob.getUUID());
            h.assertTrue(id != null, "mob not admitted");
            var state = service.state(id);
            if (state.phase() != EncounterPhase.ENVIRONMENT && player.getUUID().equals(state.current())) service.combat().endTurn(id, player, UUID.randomUUID(), state.version());
            h.assertTrue(service.state(id).phase() != EncounterPhase.ENVIRONMENT && mob.getUUID().equals(service.state(id).current()), "waiting for mob turn");
        }).thenExecute(() -> {
            var id = service.encounterOf(mob.getUUID());
            var state = service.state(id);
            var actor = service.actorStates().context(mob);
            if (scenario == Case.DARKNESS) {
                var effect = net.minecraft.world.effect.MobEffects.DARKNESS;
                var outsider = TestPlayers.survival(h);
                try {
                    outsider.setPos(player.position());
                    h.assertTrue(!player.hasEffect(effect) && service.encounterOf(outsider.getUUID()) == null,
                        "darkness fixture started with an affected target or admitted spectator");
                    mob.setNoAi(false);
                    service.combat().endCurrentTurn(id, UUID.randomUUID(), state.version());
                    h.assertTrue(player.hasEffect(effect) && !outsider.hasEffect(effect),
                        "warden turn aura did not respect encounter membership");
                } finally { level.getServer().getPlayerList().remove(outsider); }
                return;
            }
            if (scenario == Case.LEGENDARY) {
                var pinned = service.contentCache().find(id);
                var random = new java.util.Random(1);
                var ability = cc.sighs.tactiweave.domain.character.Ability.CON;
                java.util.function.BiPredicate<UUID, Integer> save = (op, dc) ->
                    cc.sighs.tactiweave.platform.server.character.SaveService.roll(mob, ability, dc,
                        "twclassical:test", pinned, random, op).success();
                var first = UUID.randomUUID();
                h.assertTrue(save.test(UUID.randomUUID(), 0), "ordinary successful save failed");
                h.assertTrue(save.test(first, 100) && save.test(first, 100), "repeated save lost resistance");
                h.assertTrue(save.test(UUID.randomUUID(), 100) && save.test(UUID.randomUUID(), 100)
                    && !save.test(UUID.randomUUID(), 100), "boss resistance pool did not cover exactly three failures");
                return;
            }
            var context = AiTestAccess.capture(actor, state, null, ActionTestAccess.authority(service.actions()), service.mobDecisionFacts());
            var decision = AiPlanner.decide(context);
            if (scenario == Case.WARDEN_MELEE) {
                h.assertTrue(decision instanceof AiPlanner.Propose proposal
                    && "slam".equals(proposal.intent().source().dependencies().get("action")),
                    "warden adjacent did not choose slam: " + decision);
            }
            h.assertTrue(decision instanceof AiPlanner.Propose proposal && scenario.ability.equals(proposal.intent().behaviorId()),
                "unexpected decision " + decision);
            var intent = ((AiPlanner.Propose) decision).intent();
            float health = player.getHealth();
            if (scenario == Case.PILLAGER) {
                h.assertTrue(intent.source().kind() == GrantEvidence.Kind.EQUIPMENT, "unbound crossbow");
                mob.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            }
            var operation = UUID.randomUUID();
            service.actions().submit(actor, service.generation(), id, operation, state.version(), intent, false);
            var effects = List.copyOf(service.actorStates().state(actor.id()).runtime().effects().values());
            switch (scenario) {
                case PILLAGER -> h.assertTrue(player.getHealth() == health && service.state(id).members().get(mob.getUUID()).action(),
                    "disarmed attack spent an action or dealt damage");
                case CROSSBOW -> h.assertTrue(level.getEntitiesOfClass(net.minecraft.world.entity.projectile.arrow.AbstractArrow.class,
                    mob.getBoundingBox().inflate(3)).size() == 1 && player.getHealth() == health, "crossbow failed to launch exactly one arrow");
                case POTION -> h.assertTrue(level.getEntitiesOfClass(net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion.class,
                    mob.getBoundingBox().inflate(3)).size() == 1, "witch did not launch one potion");
                case GUARDIAN -> h.assertTrue(player.getHealth() == health && effects.stream().anyMatch(e ->
                    e.targetBinding() != null && player.getUUID().equals(e.targetBinding().target()) && e.remaining() == 2), "beam skipped its windup");
                case EVOKER -> h.assertTrue(effects.stream().anyMatch(e -> e.definition().id().endsWith("summon_recharge")
                    && e.remaining() == 6) && level.getEntitiesOfClass(net.minecraft.world.entity.monster.Vex.class,
                    mob.getBoundingBox().inflate(8)).size() == 4, "summon did not produce four vexes and a cooldown");
                case WITCH -> h.assertTrue(mob.getHealth() > 4 && effects.stream().anyMatch(e -> e.remaining() == 5),
                    "witch failed to heal");
            }
            if (scenario != Case.PILLAGER) {
                h.assertTrue(!service.state(id).members().get(mob.getUUID()).action(), "mob action was free");
                service.actions().submit(actor, service.generation(), id, operation, state.version(), intent, false);
                h.assertTrue(effects.equals(List.copyOf(service.actorStates().state(actor.id()).runtime().effects().values())),
                    "retry changed effect state");
            }
            if (restart) {
                var binding = effects.stream().filter(e -> e.targetBinding() != null).findFirst().orElseThrow().targetBinding();
                var saved = new java.util.Properties();
                saved.setProperty("generation", service.generation().toString());
                saved.setProperty("actor", actor.id().toString());
                saved.setProperty("target", player.getUUID().toString());
                saved.setProperty("action", binding.action());
                service.persistIfChanged();
                level.getServer().tickRateManager().setFrozen(true);
                try (var out = java.nio.file.Files.newOutputStream(marker)) { saved.store(out, "Guardian charge"); }
                catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                System.out.println("GUARDIAN_RESTART_WRITTEN");
            }
        });
        if (scenario == Case.GUARDIAN && !restart) {
            sequence.thenExecute(() -> {
                var id = service.encounterOf(mob.getUUID());
                service.combat().endCurrentTurn(id, UUID.randomUUID(), service.state(id).version());
            }).thenWaitUntil(() -> {
                var id = service.encounterOf(mob.getUUID());
                var state = service.state(id);
                if (state.phase() != EncounterPhase.ENVIRONMENT && player.getUUID().equals(state.current())) service.combat().endTurn(id, player, UUID.randomUUID(), state.version());
                var next = service.state(id);
                h.assertTrue(next.phase() != EncounterPhase.ENVIRONMENT && mob.getUUID().equals(next.current())
                    && next.members().get(mob.getUUID()).action()
                    && service.actorStates().state(mob.getUUID()).runtime().effects().values().stream()
                        .anyMatch(e -> e.targetBinding() != null && e.remaining() == 1), "waiting to release beam");
            }).thenExecute(() -> {
                var id = service.encounterOf(mob.getUUID());
                var state = service.state(id);
                var actor = service.actorStates().context(mob);
                var context = AiTestAccess.capture(actor, state, null, ActionTestAccess.authority(service.actions()), service.mobDecisionFacts());
                var decision = AiPlanner.decide(context);
                h.assertTrue(decision instanceof AiPlanner.Propose, "guardian did not release its beam");
                var intent = ((AiPlanner.Propose) decision).intent();
                h.assertTrue(player.getUUID().equals(intent.target().entity()), "beam target changed");
                var op = UUID.randomUUID();
                service.actions().submit(actor, service.generation(), id, op, state.version(), intent, false);
                var checkpoint = service.abilityCheckpoint(op);
                h.assertTrue(checkpoint != null && !checkpoint.damageSteps().isEmpty()
                    && actor.state().runtime().effects().values().stream().noneMatch(e -> e.targetBinding() != null),
                    "beam release did not resolve its damage step and clear aim: " + service.lifecycle().results(id, 0, 16).results());
            });
        }
        sequence.thenExecute(() -> { if (!restart) cleanup.run(); }).thenSucceed();
    }
}

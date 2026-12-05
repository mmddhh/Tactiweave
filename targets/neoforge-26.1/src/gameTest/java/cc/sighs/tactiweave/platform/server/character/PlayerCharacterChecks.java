package cc.sighs.tactiweave.platform.server.character;

import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.core.BlockPos;
import java.util.function.Consumer;
import java.util.UUID;
import java.util.Set;
import java.util.Map;
import java.util.List;
import cc.sighs.tactiweave.gametest.TestPlayers;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.AbilityScores;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/** Platform seam: creation, encounter conversions and native XP settlement agree. */
public final class PlayerCharacterChecks {
    private PlayerCharacterChecks() {}

    public static void registerPolicy() {
        var id = new cc.sighs.tactiweave.domain.character.CharacterPolicy.Reference("test:alternate_creation");
        CharacterContentLoader.registerPolicy(id, new cc.sighs.tactiweave.domain.character.CharacterPolicy() {
            public ExperienceTable experienceTable(cc.sighs.tactiweave.domain.character.CatalogDefaults defaults) {
                return new ExperienceTable(List.of(0, 50, 250));
            }
            public int carryingCapacity(cc.sighs.tactiweave.domain.character.CharacterState character) { return 75; }
            public cc.sighs.tactiweave.domain.character.CharacterState create(
                    cc.sighs.tactiweave.domain.character.CharacterClass definition,
                    cc.sighs.tactiweave.domain.character.CharacterRace race, ActorStates.Creation selection) {
                if (selection.bought().strength() != 12) throw new IllegalArgumentException("fixture requires strength 12");
                return new cc.sighs.tactiweave.domain.character.CharacterState(
                    new cc.sighs.tactiweave.domain.character.Progression(race.id(), null, definition.id(), null, 1, 0, Set.of()),
                    selection.bought(), new cc.sighs.tactiweave.domain.character.CharacterState.Extension(id, Map.of("training", "veteran")));
            }
            public void validateExtension(cc.sighs.tactiweave.domain.character.CharacterState.Extension extension) {
                if (!Map.of("training", "veteran").equals(extension.values())) throw new IllegalArgumentException("invalid fixture training");
            }
            public int healthBonus(cc.sighs.tactiweave.domain.character.CharacterClass definition,
                                 cc.sighs.tactiweave.domain.character.CharacterState state) {
                validateExtension(state.extension());
                return 25 + state.progression().level();
            }
        }, false);
    }

    public static void run(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.creative(helper);
        var content = ServerRuntime.content(player.level().getServer()).current();
        var resolution = new cc.sighs.tactiweave.platform.server.damage.DamageResolution();
        var encounter = java.util.UUID.randomUUID();
        int[] samples = {0};
        resolution.seed(encounter, new java.util.Random() {
            @Override public int nextInt(int bound) { samples[0]++; return bound - 1; }
        });
        var profile = new cc.sighs.tactiweave.domain.resolution.AttackProfile(3,2,6,1,cc.sighs.tactiweave.domain.mob.DamageType.FIRE);
        var mode = cc.sighs.tactiweave.domain.resolution.CombatRules.RollMode.NORMAL;
        var launched = resolution.resolveAttack(encounter, 10, 0, 0, mode, null, 3, profile);
        var trace = cc.sighs.tactiweave.platform.server.damage.DamageResolution.attackTrace(java.util.UUID.randomUUID(),player.getUUID(),
            mode,launched.roll(),10,launched.input().baseDamage(),0,launched.damage(),false,0,0,null);
        int capturedSamples = samples[0];
        var impact = resolution.resolveAttack(encounter,10,0,4,mode,trace,3,profile);
        helper.assertTrue(impact.input().baseDamage() == 4 + launched.input().baseDamage() && impact.roll().equals(launched.roll()) && samples[0] == capturedSamples,
            "captured ranged damage or attack dice were rolled again at impact");
        player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(24);
        var state = PlayerCharacterService.create(player, "fighter", "human",
            new AbilityScores(15, 15, 14, 10, 8, 8));
        helper.assertTrue(state.created() && state.progression().level() == 1, "level-1 character not created");
        helper.assertTrue(Math.abs(player.getMaxHealth() - 24.0F) < 0.001F, "creation modified native max health");
        var persisted = ServerRuntime.encounters(player.level().getServer()).actorStates()
            .state(player.getUUID()).persistent().character();
        helper.assertTrue(persisted.equals(state), "character state did not reach the actor owner");
        helper.assertTrue(PlayerWeaponRules.profileFor(state, "dndturn:iron_longsword", true, content) != null,
            "registered iron weapon lost its tactical profile");
        helper.assertTrue(PlayerWeaponRules.profileFor(state, "other:iron_longsword", true, content) == null
            && PlayerWeaponRules.profileFor(state, "minecraft:iron_longsword", true, content) == null
            && PlayerWeaponRules.profileFor(state, "iron_longsword", true, content) == null,
            "weapon binding must preserve the full registry identity");
        var armorSlots = new net.minecraft.world.entity.EquipmentSlot[] {
            net.minecraft.world.entity.EquipmentSlot.HEAD, net.minecraft.world.entity.EquipmentSlot.CHEST,
            net.minecraft.world.entity.EquipmentSlot.LEGS, net.minecraft.world.entity.EquipmentSlot.FEET};
        var armorNames = new String[] {"helmet", "chestplate", "leggings", "boots"};
        player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, net.minecraft.world.item.ItemStack.EMPTY);
        player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, net.minecraft.world.item.ItemStack.EMPTY);
        for (int i = 0; i < armorSlots.length; i++) player.setItemSlot(armorSlots[i],
            new net.minecraft.world.item.ItemStack(CharacterEquipment.resolve("dndturn:iron_plate_" + armorNames[i])));
        var changedArmor = new java.util.HashMap<>(content.armor());
        changedArmor.put("dndturn:iron_plate",new cc.sighs.tactiweave.domain.character.EquipmentRules.Armor(
            cc.sighs.tactiweave.domain.character.ArmorCategory.HEAVY,20,15,true));
        var changedWeapons = new java.util.HashMap<>(content.weapons());
        changedWeapons.remove("dndturn:iron_longsword");
        var different = new cc.sighs.tactiweave.domain.character.RulesCatalog("different-equipment",content.classes(),content.races(),content.mobs(),changedWeapons,changedArmor,content.defaults());
        helper.assertTrue(PlayerArmorRules.armorBonus(player,state,content)==18 && PlayerArmorRules.armorBonus(player,state,different)==20,
            "armor execution ignored the supplied immutable catalog");
        helper.assertTrue(PlayerWeaponRules.profileFor(state,"dndturn:iron_longsword",true,content)!=null
            && PlayerWeaponRules.profileFor(state,"dndturn:iron_longsword",true,different)==null,
            "weapon execution read a static/latest definition outside its catalog");
        player.setItemSlot(armorSlots[0], new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_HELMET));
        helper.assertTrue(PlayerArmorRules.armorBonus(player, state, content) == 13,
            "equal-valued armor from a different set must not complete the set");
        for (var slot : armorSlots) player.setItemSlot(slot, net.minecraft.world.item.ItemStack.EMPTY);

        var pinnedClass = new cc.sighs.tactiweave.domain.character.CharacterClass(state.progression().classId(),
            "Pinned fighter", 10, Set.of(), Set.of(), 3, List.of(), Map.of());
        var pinnedClasses = new java.util.HashMap<>(content.classes());
        pinnedClasses.put(pinnedClass.id(), pinnedClass);
        var pinnedCatalog = new cc.sighs.tactiweave.domain.character.RulesCatalog("pinned-saves", pinnedClasses,
            content.races(), content.mobs(), content.weapons(), content.armor(), content.defaults());
        var participant = new ParticipantContent(player.getUUID(), "dndturn:player", state, "minecraft:player", pinnedCatalog.revision());
        var pinned = new EncounterContent(java.util.UUID.randomUUID().toString(), pinnedCatalog,
            java.util.Map.of(player.getUUID(), participant));
        boolean rejectedBinding = false;
        try {
            var mismatched = new ParticipantContent(player.getUUID(), "dndturn:player", state, "minecraft:player", content.revision());
            new EncounterContent(pinned.encounterId(), pinnedCatalog, java.util.Map.of(player.getUUID(), mismatched));
        } catch (IllegalArgumentException expected) { rejectedBinding = true; }
        helper.assertTrue(rejectedBinding, "restored participant accepted class semantics from another catalog");
        int beforeReload = SaveService.bonus(player, cc.sighs.tactiweave.domain.character.Ability.CON, pinned);
        helper.assertTrue(beforeReload == state.modifier(cc.sighs.tactiweave.domain.character.Ability.CON),
            "saving throw ignored pinned class and used the current proficient class");
        ServerRuntime.content(player.level().getServer()).reload();
        helper.assertTrue(SaveService.bonus(player, cc.sighs.tactiweave.domain.character.Ability.CON, pinned) == beforeReload,
            "saving throw changed after content reload");
        player.setHealth(3);
        var reward = UUID.randomUUID();
        NativeExperience.reward(player, reward, 1);
        helper.assertTrue(!NativeExperience.reward(player, reward, 1),
            "repeated reward did not return its recorded character state");
        boolean conflict = false;
        try { NativeExperience.reward(player, reward, 2); }
        catch (IllegalStateException expected) { conflict = true; }
        helper.assertTrue(conflict, "reward accepted a conflicting amount");
        helper.assertTrue(NativeExperience.balance(player) == 1 && player.getHealth() == 3,
            "non-level XP healed an injured player");
        try {
            upgrade(player);
            helper.fail("insufficient XP accepted");
        } catch (IllegalStateException expected) { helper.assertTrue(NativeExperience.balance(player) == 1, "failed upgrade charged XP"); }
        player.giveExperiencePoints(312);
        var original = ServerRuntime.encounters(player.level().getServer()).actorStates().state(player.getUUID());
        var paid = new NativeExperience.Debit(original.revision(), 300);
        var operation = PlayerCharacterService.levelOperation(player, 2);
        NativeExperience.confirmDebit(player, operation, paid);
        PlayerCharacterService.restoreFeatures(player);
        var levelled = PlayerCharacterService.levelUp(player, original.revision(), 2, 300);
        helper.assertTrue(NativeExperience.balance(player) == 13, "reward retry changed the balance");
        helper.assertTrue(player.getHealth() == 3, "level-up maximum health refresh healed an injured player");
        helper.assertTrue(levelled.level() == 2, "XP threshold did not raise the level");
        helper.assertTrue(Math.abs(player.getMaxHealth() - 24.0F) < 0.001F, "upgrade modified native max health");
        var resources = new CharacterResources(player);
        String wind = "twclassical:second_wind", surge = "twclassical:action_surge";
        var before = resources.pools();
        boolean insufficient = false;
        try { resources.reserve(Map.of(wind, 1, surge, 2)); }
        catch (IllegalArgumentException | IllegalStateException rejected) { insufficient = true; }
        helper.assertTrue(insufficient && resources.pools().equals(before) && resources.reservations().isEmpty(),
                "one unaffordable component left a partial hold");
        UUID held = resources.reserve(Map.of(wind, 2, surge, 1));
        helper.assertTrue(resources.pools().get(wind).available() == 0 && resources.pools().get(surge).available() == 0,
                "reserved resources remained available");
        resources.settle(held, false);
        helper.assertTrue(resources.pools().equals(before), "cancelled feature lost resources");
        held = resources.reserve(Map.of(wind, 2, surge, 1));
        resources.settle(held, true);
        resources.settle(held, true);
        UUID rest = UUID.randomUUID();
        resources.recover(rest, Map.of(wind, 1, surge, 1), Map.of());
        resources.recover(rest, Map.of(wind, 1, surge, 1), Map.of());
        helper.assertTrue(resources.pools().get(wind).available() == 1 && resources.pools().get(surge).available() == 1,
                "short rest recovery amount or idempotency changed");
        resources.recover(UUID.randomUUID(), Map.of(wind, 2), Map.of());
        helper.assertTrue(resources.pools().equals(before), "long rest failed to restore spent resources");
        var pact = content.defaults().classes().get("dndturn:warlock").pools().get("twclassical:pact_slot");
        helper.assertTrue(pact.ranks().get(8) == 5 && pact.capacity().get(8) == 2 && pact.recovery(false, 9, 2) == 2,
                "Pact Magic slot rank, capacity or short-rest recovery differs from the class table");
        var fighter = content.defaults().classes().get("dndturn:fighter");
        helper.assertTrue(fighter.attacks().get(3) == 1 && fighter.attacks().get(4) == 2
                && fighter.attacks().get(10) == 3 && fighter.attacks().get(19) == 4, "fighter Extra Attack progression");
        checkClassicalRestAndPreparation(helper, player, resources);
        player.giveExperiencePoints(2400);
        upgrade(player);
        upgrade(player);
        var actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        long revision = actors.state(player.getUUID()).revision();
        String choice = "{\"mode\":\"plus2\",\"abilities\":[\"con\"],\"revision\":\"%d\"}";
        boolean stale = false;
        try { CharacterAsi.apply(player, choice.formatted(revision - 1)); }
        catch (IllegalStateException expected) { stale = true; }
        helper.assertTrue(stale && revision == actors.state(player.getUUID()).revision(), "stale ASI page changed character");
        player.setHealth(3);
        float maximum = player.getMaxHealth();
        CharacterAsi.apply(player, choice.formatted(revision));
        helper.assertTrue(player.getHealth() == 3 && player.getMaxHealth() == maximum,
                "ASI modified native health outside an encounter");
        checkCreationDelivery(helper);
        checkStartingShot(helper, "ranger", "0", "iron_longbow", "iron_arrow");
        checkStartingShot(helper, "rogue", "0", "iron_shortbow", "iron_arrow");
        checkStartingShot(helper, "wizard", "1", "iron_light_crossbow", "iron_bolt");
        interruptedKit(helper);
        worldClassGrowth(helper);
        helper.succeed();
    }
    private static void checkClassicalRestAndPreparation(GameTestHelper helper, ServerPlayer fighter, CharacterResources resources) {
        var level = helper.getLevel();
        String wind = "twclassical:second_wind", dice = "twclassical:hit_dice";
        var hold = resources.reserve(Map.of(wind, 2));
        resources.settle(hold, true);
        fighter.setHealth(1);
        var data = fighter.getPersistentData();
        var persisted = data.getCompoundOrEmpty(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG);
        data.put(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG, persisted);
        var rest = new net.minecraft.nbt.CompoundTag();
        persisted.put("twclassical:rest", rest);
        rest.putString("dimension", level.dimension().identifier().toString());
        rest.putLong("tick", level.getGameTime() - 1);
        rest.putInt("elapsed", 999);
        var commands = level.getServer().getCommands().getDispatcher();
        try {
            commands.execute("tactiweave rest dice 1", fighter.createCommandSourceStack());
            NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.event.tick.PlayerTickEvent.Post(fighter));
            helper.assertTrue(resources.pools().get(wind).available() == 1 && resources.pools().get(dice).available() == 1
                    && fighter.getHealth() > 1, "rest tick failed to recover a use and spend the selected Hit Die");
            rest.putLong("tick", level.getGameTime() - 1);
            rest.putInt("elapsed", 7999);
            NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.event.tick.PlayerTickEvent.Post(fighter));
            helper.assertTrue(resources.pools().get(wind).available() == 2 && resources.pools().get(dice).available() == 2
                    && fighter.getHealth() == fighter.getMaxHealth(), "eight-hour rest did not restore the character");
            var cleric = TestPlayers.creative(helper);
            PlayerCharacterService.create(cleric, "cleric", "human", new AbilityScores(15, 15, 14, 10, 8, 8));
            var actors = ServerRuntime.encounters(level.getServer()).actorStates();
            helper.assertTrue(commands.execute("tactiweave background acolyte", cleric.createCommandSourceStack()) == 1
                && commands.execute("tactiweave background soldier", cleric.createCommandSourceStack()) == 0, "background was replaceable");
            cleric.getRandom().setSeed(43);
            var clericState = actors.state(cleric.getUUID()).persistent().character();
            int check = 1 + net.minecraft.util.RandomSource.create(43).nextInt(20)
                + clericState.modifier(Ability.INT) + clericState.proficiencyBonus();
            helper.assertTrue(commands.execute("tactiweave check religion", cleric.createCommandSourceStack()) == check,
                "background proficiency missing from skill check");
            var armorSlots = List.of(net.minecraft.world.entity.EquipmentSlot.HEAD, net.minecraft.world.entity.EquipmentSlot.CHEST,
                net.minecraft.world.entity.EquipmentSlot.LEGS, net.minecraft.world.entity.EquipmentSlot.FEET);
            var names = List.of("helmet", "chestplate", "leggings", "boots");
            for (int i = 0; i < armorSlots.size(); i++) cleric.setItemSlot(armorSlots.get(i),
                new ItemStack(CharacterEquipment.resolve("dndturn:iron_plate_" + names.get(i))));
            var rolls = net.minecraft.util.RandomSource.create(43);
            int stealth = Math.min(1 + rolls.nextInt(20), 1 + rolls.nextInt(20)) + clericState.modifier(Ability.DEX);
            cleric.getRandom().setSeed(43);
            helper.assertTrue(commands.execute("tactiweave check stealth", cleric.createCommandSourceStack()) == stealth,
                "complete plate set did not impose disadvantage on Stealth");
            commands.execute("tactiweave spells prepare healing_word", cleric.createCommandSourceStack());
            helper.assertTrue(actors.snapshots().captureActor(actors.context(cleric)).abilities().stream()
                    .anyMatch(a -> a.id().equals("twclassical:healing_word_1")), "prepared spell missing from actor bindings");
            commands.execute("tactiweave spells unprepare healing_word", cleric.createCommandSourceStack());
            helper.assertTrue(actors.snapshots().captureActor(actors.context(cleric)).abilities().stream()
                    .noneMatch(a -> a.id().equals("twclassical:healing_word_1")), "unprepared spell remained bound");
            var sheet = com.google.gson.JsonParser.parseString(CharacterSheet.json(cleric,
                actors.state(cleric.getUUID()).persistent().character())).getAsJsonObject();
            var options = sheet.getAsJsonArray("preparation");
            helper.assertTrue(options.size() == 1, "level one cleric should see one preparation option");
            CharacterSheet.prepare(cleric, options.get(0).getAsJsonObject().get("action").getAsString());
            helper.assertTrue(actors.snapshots().captureActor(actors.context(cleric)).abilities().stream()
                .anyMatch(a -> a.id().equals("twclassical:healing_word_1")), "sheet selection did not prepare Healing Word");
            var milestone = level.getServer().getAdvancements().get(net.minecraft.resources.Identifier.withDefaultNamespace("adventure/kill_a_mob"));
            boolean denied = false;
            try { commands.execute("tactiweave character xp add 300", cleric.createCommandSourceStack()); }
            catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { denied = true; }
            helper.assertTrue(denied && NativeExperience.balance(cleric) == 0,
                "non-admin experience command was accepted");
            for (String criterion : milestone.value().criteria().keySet()) cleric.getAdvancements().award(milestone, criterion);
            helper.assertTrue(commands.execute("tactiweave milestones", cleric.createCommandSourceStack()) == 300
                && commands.execute("tactiweave milestones", cleric.createCommandSourceStack()) == 0
                && NativeExperience.balance(cleric) >= 300 && actors.state(cleric.getUUID()).persistent().character().progression().level() == 1,
                "milestone claim must grant experience exactly once");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) { throw new IllegalStateException(e); }
    }
    private static cc.sighs.tactiweave.domain.character.CharacterState upgrade(ServerPlayer player) {
        var actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        var state = actors.state(player.getUUID());
        var character = state.persistent().character();
        var sheet = com.google.gson.JsonParser.parseString(CharacterSheet.json(player, character)).getAsJsonObject();
        int level = character.progression().level() + 1;
        int cost = sheet.get("upgradeCost").getAsInt();
        PlayerCharacterService.levelUp(player, state.revision(), level, cost);
        PlayerCharacterService.levelUp(player, state.revision(), level, cost);
        return ServerRuntime.encounters(player.level().getServer()).actorStates().state(player.getUUID()).persistent().character();
    }

    private static void worldClassGrowth(GameTestHelper helper) {
        var player = TestPlayers.creative(helper);
        var server = player.level().getServer();
        var catalogs = ServerRuntime.content(server);
        var directory = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
            .resolve("dndturn-content/classes");
        String definition = """
            {"id":"test:fighter","name":"Fixture","hit_die":8,"saves":["con"],
             "policy":"test:alternate_creation",
             "asi_levels":[2],"subclass_level":1,"equipment":{"base":[]}}
            """;
        try {
            java.nio.file.Files.createDirectories(directory);
            var file = java.nio.file.Files.createTempFile(directory, "dndturn-fixture-", ".json");
            try {
                java.nio.file.Files.writeString(file, definition);
                var accepted = catalogs.reload();
                PlayerCharacterService.create(player, "test:fighter", "human", new AbilityScores(12,12,12,12,12,12));
                helper.assertTrue(player.getMaxHealth() == 20, "creation modified native HP");
                player.giveExperiencePoints(50);
                var levelled = upgrade(player);
                var sheet = com.google.gson.JsonParser.parseString(CharacterSheet.json(player, levelled)).getAsJsonObject();
                helper.assertTrue(levelled.progression().level() == 2 && sheet.get("upgradeCost").getAsInt() == 200
                    && sheet.get("weightCapacity").getAsInt() == 75, "alternate growth or page policy was bypassed");
                helper.assertTrue(levelled.progression().pendingAsi() == 1
                    && levelled.progression().classId().equals("test:fighter"), "world class lost its own ASI schedule");
                java.nio.file.Files.writeString(file, definition.replace("\"base\":[]",
                    "\"base\":[{\"item\":\"test:missing\",\"count\":1}]"));
                boolean rejected = false;
                try { catalogs.reload(); } catch (IllegalArgumentException expected) { rejected = true; }
                helper.assertTrue(rejected && catalogs.current() == accepted, "invalid kit replaced the live catalog");
            } finally {
                java.nio.file.Files.deleteIfExists(file);
                catalogs.reload();
            }
        } catch (java.io.IOException error) {
            throw new IllegalStateException("world class fixture", error);
        }
    }

    private static void checkStartingShot(GameTestHelper helper, String role, String kit, String weaponId, String ammoId) {
        var player = TestPlayers.survival(helper);
        try {
            var level = player.level();
            var pos = helper.absolutePos(new BlockPos(2, 2, 2));
            player.setPos(pos.getCenter());
            var selection = new ActorStates.Creation(ServerRuntime.content(level.getServer()).current().revision(),
                "dndturn:" + role, "dndturn:elf", "dndturn:high_elf", null,
                new AbilityScores(15,15,14,10,8,8), List.of(Ability.CON, Ability.INT), kit);
            var outcome = PlayerCharacterService.submit(player, UUID.randomUUID(), selection);
            helper.assertTrue(!outcome.unknown(), "starting kit delivery unknown");
            var inventory = player.getInventory();
            var weapon = CharacterEquipment.resolve("dndturn:" + weaponId);
            var ammo = CharacterEquipment.resolve("dndturn:" + ammoId);
            for (int slot = 0; slot < 9; slot++)
                if (inventory.getItem(slot).is(weapon)) inventory.setSelectedSlot(slot);
            var stack = player.getMainHandItem();
            helper.assertTrue(stack.is(weapon) && player.getProjectile(stack).is(ammo), "starting ammunition not selected");
            var hand = net.minecraft.world.InteractionHand.MAIN_HAND;
            player.gameMode.useItem(player, level, stack, hand);
            helper.assertTrue(player.isUsingItem(), "starting weapon failed to draw");
            for (int tick = 0; tick < 30; tick++)
                cc.sighs.tactiweave.platform.server.control.ActiveBodyControl.tickUse(player);
            player.releaseUsingItem();
            if (weapon instanceof net.minecraft.world.item.CrossbowItem) player.gameMode.useItem(player, level, stack, hand);
            var shots = level.getEntitiesOfClass(net.minecraft.world.entity.projectile.arrow.AbstractArrow.class,
                player.getBoundingBox().inflate(4), arrow -> arrow.getOwner() == player);
            helper.assertTrue(inventory.countItem(ammo) == 19 && shots.size() == 1
                && shots.getFirst().getPickupItemStackOrigin().is(ammo), "starting shot lost its projectile or ammunition identity");
            shots.getFirst().discard();
        } finally {
            player.level().getServer().getPlayerList().remove(player);
        }
    }

    private static void checkCreationDelivery(GameTestHelper helper) {
        var player = TestPlayers.survival(helper);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        player.teleportTo(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        var server = player.level().getServer();
        var arrows = CharacterEquipment.resolve("dndturn:iron_arrow");
        var selection = new ActorStates.Creation(
            ServerRuntime.content(server).current().revision(), "dndturn:ranger", "dndturn:elf",
            "dndturn:high_elf", null, new AbilityScores(15,15,14,10,8,8),
            List.of(Ability.CON, Ability.INT), "0");
        var inventory = player.getInventory();
        for (int i = 0; i < 36; i++) inventory.setItem(i, new ItemStack(Items.STONE, 64));
        inventory.setItem(0, new ItemStack(arrows, 61));
        var box = player.getBoundingBox().inflate(3);
        var existingDrops = Set.copyOf(player.level().getEntitiesOfClass(ItemEntity.class, box));
        var operation = UUID.randomUUID();
        try {
            var invalid = new ActorStates.Creation(selection.revision(),
                selection.characterClass(), selection.race(), selection.subrace(), null, selection.bought(), selection.targets(), "missing");
            try {
                PlayerCharacterService.submit(player, operation, invalid);
                helper.fail("invalid kit created character");
            } catch (IllegalArgumentException expected) {
                helper.assertTrue(!ServerRuntime.encounters(server).actorStates().state(player.getUUID()).persistent().character().created()
                    && inventory.getItem(0).getCount() == 61, "rejected kit changed player");
            }
            var result = PlayerCharacterService.submit(player, operation, selection);
            var drops = player.level().getEntitiesOfClass(ItemEntity.class,
                player.getBoundingBox().inflate(3), e -> e.getItem().is(arrows));
            helper.assertTrue(!result.unknown() && result.grants().stream().anyMatch(g -> g.inventory() == 3 && g.dropped() == 17
                && drops.stream().anyMatch(e -> e.getUUID().equals(g.dropEntity()))) && inventory.getItem(0).getCount() == 64
                && drops.size() == 1 && drops.getFirst().getItem().getCount() == 17, "partial inventory grant: " + result + " inventory=" + inventory.getItem(0) + " drops=" + drops.size());
            ServerRuntime.content(server).reload();
            helper.assertTrue(PlayerCharacterService.submit(player, operation, selection).equals(result)
                && drops.getFirst().getItem().getCount() == 17, "retry lost original delivery");
            try {
                PlayerCharacterService.submit(player, UUID.randomUUID(), selection);
                helper.fail("expired catalog was accepted");
            } catch (IllegalStateException expected) { helper.assertTrue(expected.getMessage().contains("catalog changed"), "wrong stale reason"); }
            var changed = new ActorStates.Creation(selection.revision(),
                selection.characterClass(), selection.race(), selection.subrace(), null, selection.bought(), selection.targets(), "1");
            try {
                PlayerCharacterService.submit(player, operation, changed);
                helper.fail("same operation accepted another kit");
            } catch (IllegalStateException expected) { helper.assertTrue(expected.getMessage().contains("payload mismatch"), "wrong retry refusal"); }
        } finally {
            player.level().getEntitiesOfClass(ItemEntity.class,
                box, e -> !existingDrops.contains(e)).forEach(Entity::discard);
            server.getPlayerList().remove(player);
        }
        var reconnected = TestPlayers.survival(helper, player.getUUID());
        try {
            var result = PlayerCharacterService.submit(reconnected, operation, selection);
            helper.assertTrue(!result.unknown() && result.grants().stream().anyMatch(g -> g.dropped() == 17)
                && ServerRuntime.encounters(server).actorStates().state(reconnected.getUUID()).persistent().character().created(),
                "reconnected creator lost the authoritative receipt");
        } finally { server.getPlayerList().remove(reconnected); }
    }
    private static void interruptedKit(GameTestHelper helper) {
        var player = TestPlayers.survival(helper);
        var level = player.level();
        var pos = helper.absolutePos(new BlockPos(2, 3, 2));
        player.teleportTo(pos.getX(), pos.getY(), pos.getZ());
        for (int i = 0; i < 36; i++) player.getInventory().setItem(i,
            new ItemStack(Items.STONE, 64));
        var selection = new ActorStates.Creation(ServerRuntime.content(level.getServer()).current().revision(),
            "dndturn:barbarian", "dndturn:dwarf", "dndturn:hill_dwarf", null, new AbilityScores(15,15,14,10,8,8),
            List.of(Ability.DEX, Ability.INT), "0");
        var operation = UUID.randomUUID();
        int[] attempts = {0};
        Consumer<ItemTossEvent> cancel = event -> {
            if (event.getPlayer() == player && ++attempts[0] == 2) event.setCanceled(true);
        };
        NeoForge.EVENT_BUS.addListener(cancel);
        try {
            var receipt = PlayerCharacterService.submit(player, operation, selection);
            helper.assertTrue(receipt.unknown() && receipt.grants().size() == 2
                && receipt.grants().getFirst().dropped() == 1 && level.getEntity(receipt.grants().getFirst().dropEntity()) != null
                && receipt.grants().getLast().dropped() == 0,
                "post-commit cancellation lost health, confirmed drop or unknown result");
            helper.assertTrue(PlayerCharacterService.submit(player, operation, selection).equals(receipt) && attempts[0] == 2,
                "interrupted kit replayed on retry");
            level.getEntity(receipt.grants().getFirst().dropEntity()).discard();
        } finally {
            NeoForge.EVENT_BUS.unregister(cancel);
            level.getServer().getPlayerList().remove(player);
        }
    }

}

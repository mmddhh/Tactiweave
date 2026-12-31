package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/** Platform seam: creator content, actor persistence and native max-health binding agree. */
public final class PlayerCharacterChecks {
    private PlayerCharacterChecks() {}

    public static void run(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        var actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        var content = actors.catalog().current();
        helper.assertTrue(content.classes().containsKey("dndturn:fighter")
            && content.races().containsKey("dndturn:human"), "default character content missing");
        var projection = com.google.gson.JsonParser.parseString(CharacterOptions.projection(content)).getAsJsonObject();
        helper.assertTrue(content.revision().equals(projection.get("revision").getAsString())
                && projection.getAsJsonArray("classes").size() == content.creation().classes().size()
                && projection.getAsJsonArray("races").size() == content.creation().races().size(),
                "creation projection differs from active content");
        var choice = content.creation().commandChoice("fighter", "human", new AbilityScores(15,14,15,10,8,8));
        var forgedKit = new cc.sighs.dndturn.domain.character.CharacterCreation.Choice(choice.classId(), choice.raceId(),
                choice.subrace(), choice.subclass(), choice.bought(), choice.picks(), 999);
        var forgedPoints = new cc.sighs.dndturn.domain.character.CharacterCreation.Choice(choice.classId(), choice.raceId(),
                choice.subrace(), choice.subclass(), new AbilityScores(15,15,15,15,15,15), choice.picks(), 0);
        var stale = actors.options().page(player, cc.sighs.dndturn.platform.network.CharacterProtocol.Create.class);
        var offered = actors.options().page(player, cc.sighs.dndturn.platform.network.CharacterProtocol.Create.class);
        for (var invalid : java.util.List.of(forgedKit, forgedPoints, choice)) {
            var request = new cc.sighs.dndturn.platform.network.CharacterProtocol.Submit(
                    invalid == choice ? stale : offered, java.util.UUID.randomUUID(),
                    new cc.sighs.dndturn.platform.network.CharacterProtocol.Create(invalid));
            var reply = actors.options().submit(player, request);
            helper.assertTrue(reply.result().equals(invalid == choice ? "STALE_SELECTION" : "INVALID_CHOICE")
                    && reply.equals(actors.options().submit(player, request)) && player.getInventory().isEmpty(),
                    "invalid or stale character request changed the player");
        }
        actors.options().forget(player.getUUID());
        var state = PlayerCharacterService.create(player, "fighter", "human",
            new AbilityScores(15, 14, 15, 10, 8, 8));
        helper.assertTrue(state.created() && state.progression().level() == 1, "level-1 character not created");
        helper.assertTrue(state.abilities().constitution() == 16 && state.abilities().strength() == 16 && state.abilities().intelligence() == 11,
            "racial ability boosts were not applied");
        helper.assertTrue(Math.abs(player.getMaxHealth() - 13.0F) < 0.001F, "class hit-die max health not applied");
        var persisted = actors
            .state(player.getUUID()).persistent().character();
        helper.assertTrue(persisted.equals(state), "character state did not reach the actor owner");
        var levelled = PlayerCharacterService.addExperience(player, 300);
        helper.assertTrue(levelled.progression().level() == 2, "XP threshold did not raise the level");
        helper.assertTrue(Math.abs(player.getMaxHealth() - 22.0F) < 0.001F, "level-up max health expectation mismatch");
        // Isolate the catalog from other GameTests while exercising the real loader and member capture.
        var catalog = new CharacterContentService(player.level().getServer());
        var bindings = new EncounterContentCache(catalog);
        var primary = java.util.UUID.randomUUID();
        var other = java.util.UUID.randomUUID();
        var second = helper.makeMockServerPlayerInLevel();
        bindings.capture(primary, second, actors);
        var pinned = catalog.current();
        var reloaded = catalog.reload();
        bindings.capture(other, player, actors);
        var sources = java.util.Set.of(primary, other);
        var merged = bindings.prepareMerge(primary, sources, java.util.Set.of(player.getUUID(), second.getUUID()));
        bindings.commitMerge(primary, sources, merged);
        helper.assertTrue(pinned != reloaded && merged.content() == pinned && bindings.find(other) == null
                && merged.require(player.getUUID()).characterClass() == reloaded.requireClass("dndturn:fighter")
                && actors.catalog().current() == content, "merge rebound an existing participant or shared server content");
        helper.succeed();
    }
}

package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.domain.character.CharacterCreation;
import cc.sighs.dndturn.domain.character.CharacterState;
import cc.sighs.dndturn.domain.character.DndLeveling;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

/** Server-side player character creation. UI/network callers must still validate through this path. */
public final class PlayerCharacterService {
    private PlayerCharacterService() {}

    public static CharacterState create(ServerPlayer player, String classId, String raceId,
                                        AbilityScores scores) {
        return create(player, ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().current().creation().commandChoice(classId, raceId, scores), UUID.randomUUID());
    }

    public static CharacterState create(ServerPlayer player, CharacterCreation.Choice choice, UUID operation) {
        if (player == null || player.isDeadOrDying()) throw new IllegalArgumentException("player unavailable");
        if (inEncounter(player)) throw new IllegalStateException("character cannot be created during an encounter");
        if (ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().lastFailure() != null && !ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().lastFailure().isBlank())
            throw new IllegalStateException("character content unavailable");
        var content = ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().current();
        var characterClass = content.requireClass("dndturn:" + choice.classId());
        var race = content.requireRace("dndturn:" + choice.raceId());
        var equipment = CharacterEquipment.prepare(choice, content.creation());
        var receipt = CharacterEquipment.reserve(operation, choice.kit(), equipment);
        var state = CharacterCreation.create(characterClass, race, choice, content.creation().bonuses(choice), receipt);
        var actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        var current = actors.state(player.getUUID());
        if (current.persistent().character().created()) throw new IllegalStateException("character already created");
        int hp = CharacterCreation.maxHp(characterClass, state);
        if (player.getAttribute(Attributes.MAX_HEALTH) == null) throw new IllegalStateException("max health unavailable");
        actors.command(new LiveActorContext(player), new ActorStates.Command(operation, player.getUUID(),
                current.revision(), List.of(new ActorStates.Character(state)), null));
        applyMaxHealth(player, hp);
        var observations = new java.util.ArrayList<>(receipt.equipment());
        try {
            CharacterEquipment.grant(player, operation, equipment, observations);
        } finally {
            // Append the observations even after a partial grant. An interrupted write leaves UNKNOWN.
            var latest = actors.state(player.getUUID());
            var created = latest.persistent().character();
            if (!created.creation().operation().equals(operation)) throw new IllegalStateException("character changed");
            var settled = new CharacterState(created.progression(), created.abilities(),
                    new CharacterState.Creation(operation, choice.kit(), observations));
            actors.command(new LiveActorContext(player), new ActorStates.Command(UUID.randomUUID(), player.getUUID(),
                    latest.revision(), List.of(new ActorStates.Character(settled)), operation));
        }
        return actors.state(player.getUUID()).persistent().character();
    }

    /** Adds XP and applies all reached levels/ASI slots. Refuses inside an encounter so content stays pinned. */
    public static CharacterState addExperience(ServerPlayer player, int amount) {
        if (player == null || player.isDeadOrDying()) throw new IllegalArgumentException("player unavailable");
        if (amount <= 0) throw new IllegalArgumentException("experience amount");
        if (inEncounter(player)) throw new IllegalStateException("experience cannot change during an encounter");
        ActorStateAuthority actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        var current = actors.state(player.getUUID());
        var character = current.persistent().character();
        if (!character.created()) throw new IllegalStateException("character has not been created");
        var characterClass = ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().current().requireClass(character.progression().classId());
        var progression = character.progression();
        int oldLevel = progression.level();
        int experience = DndLeveling.addExperience(progression.experience(), amount);
        int newLevel = DndLeveling.levelForExperience(experience);
        progression = progression.withExperience(experience).withLevel(newLevel);
        for (int level = oldLevel + 1; level <= newLevel; level++)
            if (ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().current().creation().profession(progression.classId().substring("dndturn:".length())).asi().contains(level)) progression = progression.grantAsiLevel(level);
        var next = character.withProgression(progression);
        var command = new ActorStates.Command(UUID.randomUUID(), player.getUUID(), current.revision(),
            List.of(new ActorStates.Character(next)), null);
        actors.command(new LiveActorContext(player), command);
        applyMaxHealth(player, CharacterCreation.maxHp(characterClass, next));
        return next;
    }

    public static void refreshMaxHealth(ServerPlayer player, CharacterState character) {
        var characterClass = ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().current().requireClass(character.progression().classId());
        applyMaxHealth(player, CharacterCreation.maxHp(characterClass, character));
    }

    private static boolean inEncounter(ServerPlayer player) {
        return ServerRuntime.encounters(player.level().getServer()).encounterOf(player.getUUID()) != null;
    }

    private static void applyMaxHealth(ServerPlayer player, int maxHp) {
        AttributeInstance attribute = player.getAttribute(Attributes.MAX_HEALTH);
        if (attribute == null) throw new IllegalStateException("player lacks max health attribute");
        attribute.setBaseValue(maxHp);
        player.setHealth(Math.min(maxHp, player.getMaxHealth()));
    }
}

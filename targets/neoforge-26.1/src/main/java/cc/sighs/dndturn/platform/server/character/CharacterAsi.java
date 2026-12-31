package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.domain.character.CharacterState;
import cc.sighs.dndturn.platform.network.CharacterProtocol;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Server-owned ASI page data and the +2 / +1+1 choice application. */
public final class CharacterAsi {
    private CharacterAsi() {}

    public static void open(ServerPlayer player) {
        var service = ServerRuntime.encounters(player.level().getServer());
        var current = service.actorStates().state(player.getUUID());
        CharacterState character = current.persistent().character();
        if (!character.created()) throw new IllegalStateException("character has not been created");
        if (character.progression().pendingAsi() <= 0) throw new IllegalStateException("no pending ASI");
        JsonObject root = new JsonObject();
        JsonObject abilities = new JsonObject();
        for (Ability ability : Ability.values()) abilities.addProperty(key(ability), character.abilities().score(ability));
        root.add("abilities", abilities);
        root.addProperty("pending", character.progression().pendingAsi());
        PacketDistributor.sendToPlayer(player, new CharacterProtocol.AsiOpen(ServerRuntime.encounters(player.level().getServer()).actorStates().options().page(player, CharacterProtocol.Improve.class), root.toString()));
    }

    public static void apply(ServerPlayer player, UUID operation, List<Ability> abilities) {
        var service = ServerRuntime.encounters(player.level().getServer());
        var current = service.actorStates().state(player.getUUID());
        CharacterState character = current.persistent().character();
        if (!character.created()) throw new IllegalStateException("character has not been created");
        if (character.progression().pendingAsi() <= 0) throw new IllegalStateException("no pending ASI");
        Set<Ability> picked = Set.copyOf(abilities);
        if (picked.size() != abilities.size() || picked.isEmpty() || picked.size() > 2)
            throw new IllegalArgumentException("invalid ASI selection");
        AbilityScores scores = character.abilities();
        int increase = 2 / picked.size();
        for (Ability ability : picked) {
            if (scores.score(ability) + increase > 20) throw new IllegalArgumentException("ability cap");
            scores = scores.plus(ability, increase);
        }
        var progression = character.progression().spendAsi(1);
        var next = character.withProgression(progression).withAbilities(scores);
        var command = new ActorStates.Command(operation, player.getUUID(), current.revision(),
            List.of(new ActorStates.Character(next)), null);
        service.actorStates().command(new LiveActorContext(player), command);
        PlayerCharacterService.refreshMaxHealth(player, next);
    }

    private static String key(Ability ability) {
        return ability.name().toLowerCase(java.util.Locale.ROOT);
    }
}

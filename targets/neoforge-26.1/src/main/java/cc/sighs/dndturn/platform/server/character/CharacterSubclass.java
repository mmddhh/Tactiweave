package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.character.CharacterState;
import cc.sighs.dndturn.platform.network.CharacterProtocol;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Subclass selection uses the same content revision as the creation page. */
public final class CharacterSubclass {
    private CharacterSubclass() {}

    public static void open(ServerPlayer player) {
        CharacterState character = character(player);
        var progression = character.progression();
        var entry = ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().current().creation().classes().get(bare(progression.classId()));
        if (entry == null || progression.subclassId() != null || progression.level() < entry.level())
            throw new IllegalStateException("subclass is not selectable");
        JsonArray options = new JsonArray();
        for (String id : entry.ids()) {
            JsonObject option = new JsonObject();
            option.addProperty("id", "dndturn:" + id);
            option.addProperty("name", "subclass.dndclasses." + id + ".name");
            options.add(option);
        }
        JsonObject root = new JsonObject();
        root.add("options", options);
        PacketDistributor.sendToPlayer(player, new CharacterProtocol.SubclassOpen(ServerRuntime.encounters(player.level().getServer()).actorStates().options().page(player, CharacterProtocol.Specialize.class), root.toString()));
    }

    public static void apply(ServerPlayer player, UUID operation, String choice) {
        CharacterState character = character(player);
        var progression = character.progression();
        var entry = ServerRuntime.encounters(player.level().getServer()).actorStates().catalog().current().creation().classes().get(bare(progression.classId()));
        if (entry == null) throw new IllegalStateException("class has no subclass list");
        if (progression.level() < entry.level()) throw new IllegalStateException("subclass level not reached");
        if (progression.subclassId() != null) throw new IllegalStateException("subclass already selected");
        if (entry.ids().stream().noneMatch(id -> choice.equals("dndturn:" + id)))
            throw new IllegalArgumentException("invalid subclass");
        var next = character.withProgression(progression.withSubclass(choice));
        var service = ServerRuntime.encounters(player.level().getServer());
        var current = service.actorStates().state(player.getUUID());
        service.actorStates().command(new LiveActorContext(player),
            new ActorStates.Command(operation, player.getUUID(), current.revision(),
                List.of(new ActorStates.Character(next)), null));
    }

    private static CharacterState character(ServerPlayer player) {
        var service = ServerRuntime.encounters(player.level().getServer());
        CharacterState character = service.actorStates().state(player.getUUID()).persistent().character();
        if (!character.created()) throw new IllegalStateException("character has not been created");
        return character;
    }

    private static String bare(String id) {
        if (id == null) return "";
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(colon + 1);
    }
}

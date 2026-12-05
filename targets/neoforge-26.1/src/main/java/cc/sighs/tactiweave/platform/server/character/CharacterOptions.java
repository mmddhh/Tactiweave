package cc.sighs.tactiweave.platform.server.character;

import com.google.gson.JsonObject;
import com.google.gson.Gson;
import cc.sighs.tactiweave.domain.character.RulesCatalog;
import cc.sighs.tactiweave.domain.character.CharacterClass;
import cc.sighs.tactiweave.platform.network.CharacterProtocol;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.Comparator;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/** Sends the bounded creation catalogue; the server still validates the submitted choice. */
public final class CharacterOptions {
    private static final Gson GSON = new Gson();

    private CharacterOptions() {}

    static CharacterProtocol.Open project(RulesCatalog catalog, UUID pageId, UUID replaces) {
        var page = new JsonObject();
        page.addProperty("page", pageId.toString());
        if (replaces != null) page.addProperty("replaces", replaces.toString());
        page.addProperty("revision", catalog.revision());
        page.addProperty("mode", "create");
        var classes = catalog.classes().values().stream().sorted(Comparator.comparing(value -> value.id()))
            .map(value -> new CharacterProtocol.ClassOption(value.id(), value.name(), value.hitDie())).toList();
        page.add("classes", GSON.toJsonTree(classes));
        page.add("races", GSON.toJsonTree(catalog.races().values().stream()
            .sorted(Comparator.comparing(value -> value.id())).map(race -> {
                var value = GSON.toJsonTree(race).getAsJsonObject();
                var slots = new JsonObject();
                race.subraces().forEach((id, option) -> slots.add(id, GSON.toJsonTree(option.slots())));
                value.add("subraces", slots);
                return value;
            }).toList()));
        return new CharacterProtocol.Open(page.toString());
    }

    public static CharacterProtocol.Detail detail(CharacterClass definition, UUID page) {
        var value = GSON.toJsonTree(definition).getAsJsonObject();
        value.remove("options");
        value.add("subclasses", GSON.toJsonTree(definition.subclasses()));
        value.addProperty("page", page.toString());
        return new CharacterProtocol.Detail(value.toString());
    }

    public static void openAt(ServerPlayer player, net.minecraft.world.level.block.entity.BlockEntity station) {
        var content = ServerRuntime.content(player.level().getServer());
        content.useStation(player, station);
        if (content.canUseStation(player)) refresh(player, null);
    }

    static void send(ServerPlayer player) {
        refresh(player, null);
    }

    public static void refresh(ServerPlayer player, UUID replaces) {
        var content = ServerRuntime.content(player.level().getServer());
        var catalog = content.current();
        var status = status(player);
        if (status.problem() != null) { player.sendSystemMessage(status.problem()); return; }
        if (status.created()) { CharacterSheet.send(player); return; }
        CharacterProtocol.Open page;
        try { page = project(catalog, UUID.randomUUID(), replaces); }
        catch (IllegalArgumentException projectionFailure) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal(projectionFailure.getMessage()));
            return;
        }
        PacketDistributor.sendToPlayer(player, page);
    }
    public static void sendDetail(ServerPlayer player, CharacterClass definition, UUID page) {
        CharacterProtocol.Detail view;
        try { view = detail(definition, page); }
        catch (IllegalArgumentException projectionFailure) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal(projectionFailure.getMessage()));
            return;
        }
        PacketDistributor.sendToPlayer(player, view);
    }

    private static boolean hasCreationOptions(RulesCatalog catalog) {
        return !catalog.classes().isEmpty() && !catalog.races().isEmpty();
    }
    record Status(boolean created, net.minecraft.network.chat.Component problem) {}

    static Status status(ServerPlayer player) {
        var server = player.level().getServer();
        var runtime = ServerRuntime.encounters(server);
        var content = ServerRuntime.content(server);
        String unavailable = runtime.actorStates().unavailable(player.getUUID());
        if (unavailable != null) return new Status(false, net.minecraft.network.chat.Component.literal(unavailable));
        var character = runtime.actorStates().state(player.getUUID()).persistent().character();
        UUID encounter = runtime.encounterOf(player.getUUID());
        var binding = encounter == null ? null : runtime.contentCache().find(encounter);
        if (encounter != null && binding == null)
            return new Status(character.created(), net.minecraft.network.chat.Component.literal("Encounter content unavailable"));
        var catalog = binding == null ? content.current() : binding.contentFor(player.getUUID());
        if (character.created()) {
            var p = character.progression();
            if (!catalog.classes().containsKey(p.classId()) || !catalog.races().containsKey(p.raceId()))
                return new Status(true, net.minecraft.network.chat.Component.literal("Missing character content: " + p.classId() + " / " + p.raceId()));
        } else if (!hasCreationOptions(content.current())) {
            var error = content.lastFailure();
            return new Status(false, error.isEmpty() ? net.minecraft.network.chat.Component.translatable("message.tactiweave.no_character_content")
                : net.minecraft.network.chat.Component.literal(error));
        }
        return new Status(character.created(), null);
    }

    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        actors.characterRecoveryProblem(player.getUUID(), null);
        try {
            PlayerCharacterService.restoreFeatures(player);
        } catch (RuntimeException failure) {
            String problem = "Character recovery failed: " + failure.getMessage();
            actors.characterRecoveryProblem(player.getUUID(), problem);
            com.mojang.logging.LogUtils.getLogger().error("Character recovery failed for {}", player.getUUID(), failure);
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal(problem));
        }
    }
}

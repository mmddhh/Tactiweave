package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.platform.network.CharacterProtocol;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Sends the bounded creation catalogue; the server still validates the submitted choice. */
public final class CharacterOptions {
    private static final Set<UUID> offered = new HashSet<>();

    private CharacterOptions() {}


    public static void send(ServerPlayer player) {
        offered.add(player.getUUID());
        PacketDistributor.sendToPlayer(player, new CharacterProtocol.Open(page(player, CharacterProtocol.Create.class)));
    }

    /** New players get the creation screen once; players who already created keep their existing sheet. */
    public static void offer(MinecraftServer server) {
        if (server.getClass().getName().startsWith("net.minecraft.gametest")) return;
        var service = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.existingEncounter(server);
        if (service == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (service.actorStates().state(player.getUUID()).persistent().character().created()) continue;
            if (offered.add(player.getUUID())) send(player);
        }
    }

    public static void forget(UUID player) {
        offered.remove(player);
        selections.remove(player);
    }

    public static void clear() { offered.clear(); selections.clear(); receipts.clear(); }

    private record Selection(CharacterProtocol.Page page, Class<? extends CharacterProtocol.Intent> kind) {}
    private record Receipt(UUID actor, CharacterProtocol.Submit request, CharacterProtocol.Reply reply) {}
    private static final java.util.Map<UUID, Selection> selections = new java.util.HashMap<>();
    private static final java.util.LinkedHashMap<UUID, Receipt> receipts = new java.util.LinkedHashMap<>();

    static CharacterProtocol.Page page(ServerPlayer player, Class<? extends CharacterProtocol.Intent> kind) {
        var runtime = ServerRuntime.encounters(player.level().getServer());
        var page = new CharacterProtocol.Page(runtime.generation(), runtime.actorStates().state(player.getUUID()).revision(),
                CharacterContentService.current().revision(), UUID.randomUUID());
        selections.put(player.getUUID(), new Selection(page, kind));
        return page;
    }

    public static CharacterProtocol.Reply submit(ServerPlayer player, CharacterProtocol.Submit request) {
        UUID id = player.getUUID();
        var runtime = ServerRuntime.encounters(player.level().getServer());
        var page = request.page();
        var previous = receipts.get(request.operationId());
        if (previous != null && previous.actor.equals(id) && previous.request.equals(request)) return previous.reply;
        var selection = selections.get(id);
        var before = runtime.actorStates().state(id);
        String result;
        if (previous != null) result = "OPERATION_CONFLICT";
        else if (!runtime.matchesGeneration(page.generation())) result = "STALE_GENERATION";
        else if (selection == null || !selection.page.equals(page) || !selection.kind.isInstance(request.intent()))
            result = "STALE_SELECTION";
        else if (before.revision() != page.expectedActorRevision()) result = "STALE_ACTOR";
        else if (!page.contentRevision().equals(CharacterContentService.current().revision())) result = "STALE_CONTENT";
        else if (!player.isAlive() || runtime.encounterOf(id) != null) result = "PLAYER_UNAVAILABLE";
        else {
            try {
                switch (request.intent()) {
                    case CharacterProtocol.Create(var choice) -> PlayerCharacterService.create(player, choice, request.operationId());
                    case CharacterProtocol.Improve(var abilities) -> CharacterAsi.apply(player, request.operationId(), abilities);
                    case CharacterProtocol.Specialize(var subclass) -> CharacterSubclass.apply(player, request.operationId(), subclass);
                }
                result = "COMPLETED";
            } catch (RuntimeException failure) {
                result = runtime.actorStates().state(id).revision() != before.revision() ? "PARTIAL"
                        : failure instanceof IllegalArgumentException ? "INVALID_CHOICE" : "UNAVAILABLE";
                com.mojang.logging.LogUtils.getLogger().warn("Character request {} {}", request.operationId(), result, failure);
            }
        }
        var after = runtime.actorStates().state(id);
        var character = after.persistent().character();
        var reply = new CharacterProtocol.Reply(page, request.operationId(), result, after.revision(),
                character.created() ? CharacterSheet.json(player, character) : "");
        if (previous == null) {
            receipts.put(request.operationId(), new Receipt(id, request, reply));
            if (receipts.size() > 4096) receipts.pollFirstEntry();
        }
        if (result.equals("COMPLETED") || result.equals("PARTIAL")) selections.remove(id, selection);
        return reply;
    }
}

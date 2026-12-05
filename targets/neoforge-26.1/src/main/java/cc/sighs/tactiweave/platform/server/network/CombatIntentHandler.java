package cc.sighs.tactiweave.platform.server.network;

import net.neoforged.neoforge.network.PacketDistributor;
import java.util.UUID;
import java.util.Objects;
import java.util.ArrayList;
import com.google.gson.JsonObject;
import com.google.gson.Gson;
import cc.sighs.tactiweave.platform.server.character.PlayerCharacterService;
import cc.sighs.tactiweave.platform.server.character.CharacterOptions;
import cc.sighs.tactiweave.domain.fact.FactKey;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.encounter.StartDisposition;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.character.AbilityScores;
import cc.sighs.tactiweave.platform.diagnostics.DebugDiagnostics;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.network.CharacterProtocol;
import cc.sighs.tactiweave.platform.network.InspectionProtocol;
import cc.sighs.tactiweave.platform.server.runtime.EncounterRuntime;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import static cc.sighs.tactiweave.platform.network.EncounterProtocol.*;
import static cc.sighs.tactiweave.platform.server.network.EncounterSender.*;

/** Server-side intent authorization; protocol values and outbound sends never create services. */
public final class CombatIntentHandler {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("dndturn-character");
    private CombatIntentHandler() {}
    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(InspectionProtocol.Query.TYPE, InspectionProtocol.Query.CODEC, (payload, context) ->
            enqueue(context, player -> net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                ServerRuntime.encounters(player.level().getServer()).inspections().query(player, payload))));
        registrar.playToServer(CharacterProtocol.DetailRequest.TYPE, CharacterProtocol.DetailRequest.CODEC, (payload, context) ->
            enqueueCharacter(context, player -> {
                var catalog = ServerRuntime.content(player.level().getServer()).current();
                var definition = catalog.classes().get(payload.classId());
                if (!catalog.revision().equals(payload.revision()) || definition == null) {
                    CharacterOptions.refresh(player, payload.page());
                    return;
                }
                CharacterOptions.sendDetail(player, definition, payload.page());
            }));
        registrar.playToServer(CharacterProtocol.CreateJson.TYPE, CharacterProtocol.CreateJson.CODEC, (payload, context) ->
            enqueueCharacter(context, player -> {
                var result = new JsonObject();
                try {
                    var root = com.google.gson.JsonParser.parseString(payload.json()).getAsJsonObject();
                    var operation = UUID.fromString(root.get("operation").getAsString());
                    result.addProperty("operation", operation.toString());
                    result.addProperty("page", UUID.fromString(root.get("page").getAsString()).toString());
                    if (!root.keySet().equals(java.util.Set.of("operation", "page", "revision", "race", "subrace",
                            "class", "subclass", "targets", "abilities", "kit")))
                        throw new IllegalArgumentException("invalid character creation fields");
                    var targets = new ArrayList<Ability>();
                    for (var target : root.getAsJsonArray("targets")) {
                        if (targets.size() == 6) throw new IllegalArgumentException("too many allocation targets");
                        targets.add(Ability.byId(target.getAsString()));
                    }
                    var abilities = root.getAsJsonObject("abilities");
                    if (!abilities.keySet().equals(java.util.Set.of("str", "dex", "con", "int", "wis", "cha")))
                        throw new IllegalArgumentException("invalid ability fields");
                    var scores = new AbilityScores(abilities.get("str").getAsBigDecimal().intValueExact(), abilities.get("dex").getAsBigDecimal().intValueExact(), abilities.get("con").getAsBigDecimal().intValueExact(), abilities.get("int").getAsBigDecimal().intValueExact(), abilities.get("wis").getAsBigDecimal().intValueExact(), abilities.get("cha").getAsBigDecimal().intValueExact());
                    var selection = new ActorStates.Creation(root.get("revision").getAsString(),
                        contentId(root.get("class").getAsString()), contentId(root.get("race").getAsString()),
                        contentId(root.get("subrace").getAsString()), optionalContentId(root, "subclass"), scores, targets,
                        root.get("kit").getAsString());
                    var outcome = PlayerCharacterService.submit(player, operation, selection);
                    result.addProperty("success", true);
                    result.addProperty("message", outcome.unknown() ? "Character created; equipment delivery needs reconciliation" : "Character created");
                    result.add("delivery", new Gson().toJsonTree(outcome));
                } catch (RuntimeException failure) {
                    result.addProperty("success", false);
                    result.addProperty("refresh", "catalog changed".equals(failure.getMessage()));
                    result.addProperty("message", Objects.toString(failure.getMessage(), "invalid creation request"));
                }
                PacketDistributor.sendToPlayer(player, new CharacterProtocol.CreationResult(result.toString()));
                if (result.has("refresh") && result.get("refresh").getAsBoolean())
                    CharacterOptions.refresh(player, UUID.fromString(result.get("page").getAsString()));
            }));
        registrar.playToServer(CharacterProtocol.AsiChoice.TYPE, CharacterProtocol.AsiChoice.CODEC, (payload, context) ->
            enqueueCharacter(context, player -> {
                try {
                    cc.sighs.tactiweave.platform.server.character.CharacterAsi.apply(player, payload.json());
                } catch (RuntimeException failure) {
                    net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                        new CharacterProtocol.Reply(false, failure.getMessage()));
                }
            }));
        registrar.playToServer(CharacterProtocol.SheetAction.TYPE, CharacterProtocol.SheetAction.CODEC, (payload, context) ->
            enqueueCharacter(context, player -> {
                try {
                    if ("asi".equals(payload.action())) {
                        cc.sighs.tactiweave.platform.server.character.CharacterAsi.open(player);
                    } else if (!"subclass".equals(payload.action())) {
                        cc.sighs.tactiweave.platform.server.character.CharacterSheet.prepare(player, payload.action());
                    } else {
                        cc.sighs.tactiweave.platform.server.character.CharacterSubclass.open(player);
                    }
                } catch (RuntimeException failure) {
                    net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                        new CharacterProtocol.Reply(false, failure.getMessage()));
                }
            }));
        registrar.playToServer(CharacterProtocol.SubclassChoice.TYPE, CharacterProtocol.SubclassChoice.CODEC, (payload, context) ->
            enqueueCharacter(context, player -> {
                try {
                    cc.sighs.tactiweave.platform.server.character.CharacterSubclass.apply(player, payload.id());
                } catch (RuntimeException failure) {
                    net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                        new CharacterProtocol.Reply(false, failure.getMessage()));
                }
            }));
        registrar.playToServer(ActionProtocol.Query.TYPE, ActionProtocol.Query.CODEC, (payload, context) ->
            enqueue(context, player -> net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                ServerRuntime.encounters(player.level().getServer()).actions().selectAndDiscover(player, payload))));
        registrar.playToServer(ActionProtocol.Request.TYPE, ActionProtocol.Request.CODEC, (payload, context) ->
            enqueueInput(context, player -> ServerRuntime.encounters(player.level().getServer()).actions().request(player, payload)));
        registrar.playToServer(ConsentReply.TYPE, ConsentReply.STREAM_CODEC, (payload, context) -> enqueueInput(context, player -> {
            EncounterRuntime service = ServerRuntime.encounters(player.level().getServer());
            try { service.lifecycle().respondToConsent(player, payload); }
            catch (RuntimeException failure) {
                service.lifecycle().resyncConsent(player, payload.requestId());
                player.sendOverlayMessage(Component.literal("Tactiweave: " + failure.getMessage()));
            }
        }));
        registrar.playToServer(CombatIntent.TYPE, CombatIntent.STREAM_CODEC,
            (payload, context) -> enqueueInput(context, player -> handleIntent(player, payload)));
    }

    private static void enqueueCharacter(net.neoforged.neoforge.network.handling.IPayloadContext context,
                                         java.util.function.Consumer<ServerPlayer> command) {
        enqueueInput(context, player -> {
            if (ServerRuntime.content(player.level().getServer()).canUseStation(player)) command.accept(player);
            else PacketDistributor.sendToPlayer(player, new CharacterProtocol.Reply(false, "Character station out of reach"));
        });
    }

    private static void enqueueInput(net.neoforged.neoforge.network.handling.IPayloadContext context,
                                     java.util.function.Consumer<ServerPlayer> command) {
        enqueue(context, player -> {
            player.resetLastActionTime();
            command.accept(player);
        });
    }

    private static void enqueue(net.neoforged.neoforge.network.handling.IPayloadContext context,
                                java.util.function.Consumer<ServerPlayer> command) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        var connection = context.connection();
        if (player.connection.getConnection() != connection) return;
        context.enqueueWork(() -> {
            if (context.player() != player || player.isRemoved() || !connection.isConnected()
                || player.connection.getConnection() != connection
                || player.level().getServer().getPlayerList().getPlayer(player.getUUID()) != player) return;
            command.accept(player);
        });
    }

    private static String contentId(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("character id is empty");
        return FactKey.requireId(value);
    }

    private static String optionalContentId(com.google.gson.JsonObject root, String key) {
        return root.get(key).isJsonNull() ? null : contentId(root.get(key).getAsString());
    }

    public static void handleIntent(ServerPlayer player, CombatIntent intent) {        DebugDiagnostics.log("CONTROL_REQUEST", () -> "actor=" + player.getUUID() + " request=" + intent);
        EncounterRuntime service = ServerRuntime.encounters(player.level().getServer());
        try {
            if (intent.kind() == IntentKind.START) {
                if (intent.targetId() != null || intent.encounterId() != null || intent.expectedVersion() != 0
                    || intent.generation() != null && !service.matchesGeneration(intent.generation()))
                    throw new IllegalStateException("invalid START payload or epoch");
                var start = service.lifecycle().requestStart(player, intent.operationId());
                if (start.status() != StartDisposition.STARTED) {
                    sendIntentStatus(player, new IntentStatus(service.generation(), null,
                        intent.operationId(), intent.kind(), start.status() == StartDisposition.WAITING,
                        start.reason(), false, -1, 0, 0, start.status()));
                    return;
                }
                var state = start.state();
                sendIntentStatus(player, new IntentStatus(service.generation(), state.id(),
                    intent.operationId(), intent.kind(), true, "started"));
                return;
            }
            if (intent.generation() == null || !service.matchesGeneration(intent.generation())
                || intent.encounterId() == null)
                throw new IllegalStateException("combat session is no longer active");
            if (intent.kind() == IntentKind.EXIT) {
                if (intent.targetId() != null)
                    throw new IllegalStateException("EXIT does not accept a target");
                if (service.lifecycle().completedExitRetry(player, intent.encounterId(),
                    intent.operationId(), intent.expectedVersion())) {
                    sendIntentStatus(player, new IntentStatus(service.generation(), intent.encounterId(),
                        intent.operationId(), intent.kind(), true, "combat exited", true,
                        OperationRecord.Outcome.COMPLETED.code(), 0, 0));
                    return;
                }
            }
            service.lifecycle().rejectExitIdReuse(intent.operationId());
            OperationRecord.Kind retryKind = switch (intent.kind()) {
                case END_TURN -> OperationRecord.Kind.END_TURN;
                case DASH -> OperationRecord.Kind.DASH;
                case DODGE -> OperationRecord.Kind.DODGE;
                case DISENGAGE -> OperationRecord.Kind.DISENGAGE;
                default -> null;
            };
            if (retryKind != null) {
                var completed = service.lifecycle().completedRetry(player, intent.encounterId(), intent.operationId(),
                    retryKind, intent.expectedVersion(), intent.targetId());
                if (completed != null) {
                    service.lifecycle().resyncMember(player, intent.encounterId());
                    sendIntentStatus(player, new IntentStatus(service.generation(), intent.encounterId(),
                        intent.operationId(), intent.kind(), true,
                        completed.reason(), true, completed.outcome().code(),
                        completed.actualMovementTicks(), completed.actualDamage()));
                    return;
                }
            }
            if (!intent.encounterId().equals(service.encounterOf(player.getUUID())))
                throw new IllegalStateException("combat session is no longer active");
            switch (intent.kind()) {
                case EXIT -> {
                    service.lifecycle().exitEncounter(player, intent.encounterId(), intent.operationId(),
                        intent.expectedVersion());
                }
                case END_TURN -> service.combat().endTurn(intent.encounterId(), player, intent.operationId(),
                    intent.expectedVersion());
                case DASH -> {
                    if (intent.targetId() != null) throw new IllegalStateException("DASH does not accept a target");
                    service.combat().dash(player, intent.operationId(), intent.expectedVersion());
                }
                case DODGE, DISENGAGE -> {
                    if (intent.targetId() != null) throw new IllegalStateException(intent.kind() + " does not accept a target");
                    OperationRecord.Kind kind = intent.kind() == IntentKind.DODGE
                        ? OperationRecord.Kind.DODGE : OperationRecord.Kind.DISENGAGE;
                    service.combat().defensiveAction(player, intent.operationId(),
                        intent.expectedVersion(), kind);
                }
                default -> throw new IllegalStateException("unsupported combat intent");
            }
            sendIntentStatus(player, new IntentStatus(service.generation(), intent.encounterId(),
                intent.operationId(), intent.kind(), true, "accepted"));
        } catch (RuntimeException error) {
            service.lifecycle().resyncMember(player, intent.encounterId());
            sendIntentStatus(player, IntentStatus.rejected(service.generation(), intent.encounterId(),
                intent.operationId(), intent.kind(), error));
            player.sendOverlayMessage(Component.literal("Tactiweave: " + error.getMessage()));
        }
    }

}

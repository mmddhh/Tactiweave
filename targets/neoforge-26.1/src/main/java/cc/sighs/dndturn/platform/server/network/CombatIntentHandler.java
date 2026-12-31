package cc.sighs.dndturn.platform.server.network;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import static cc.sighs.dndturn.platform.network.EncounterProtocol.*;

/** Server-side intent authorization; protocol values and outbound sends never create services. */
public final class CombatIntentHandler {

    private CombatIntentHandler() {}

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("dndturn");
        InspectionRequests.register(registrar);
        CharacterRequests.register(registrar);
        ActionRequests.register(registrar);
        ConsentRequests.register(registrar);
        registrar.playToServer(CombatIntent.TYPE, CombatIntent.STREAM_CODEC,
            (payload, context) -> enqueueInput(context, player -> TacticalCommands.handleIntent(player, payload)));
    }

    static void enqueueInput(net.neoforged.neoforge.network.handling.IPayloadContext context,
                                     java.util.function.Consumer<ServerPlayer> command) {
        enqueue(context, player -> {
            player.resetLastActionTime();
            command.accept(player);
        });
    }

    static void enqueue(net.neoforged.neoforge.network.handling.IPayloadContext context,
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
}

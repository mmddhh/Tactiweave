package cc.sighs.dndturn.platform.server.network;

import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import net.minecraft.network.chat.Component;
import static cc.sighs.dndturn.platform.network.EncounterProtocol.*;

import static cc.sighs.dndturn.platform.server.network.CombatIntentHandler.enqueueInput;

final class ConsentRequests {
    private ConsentRequests() {}

    static void register(net.neoforged.neoforge.network.registration.PayloadRegistrar registrar) {
        registrar.playToServer(ConsentReply.TYPE, ConsentReply.STREAM_CODEC, (payload, context) -> enqueueInput(context, player -> {
            EncounterRuntime service = ServerRuntime.encounters(player.level().getServer());
            try { service.lifecycle().respondToConsent(player, payload); }
            catch (RuntimeException failure) {
                service.lifecycle().resyncConsent(player, payload.requestId());
                player.sendOverlayMessage(Component.literal("DNDTurn: " + failure.getMessage()));
            }
        }));
    }
}

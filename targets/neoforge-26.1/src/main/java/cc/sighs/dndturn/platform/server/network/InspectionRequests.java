package cc.sighs.dndturn.platform.server.network;

import cc.sighs.dndturn.platform.network.InspectionProtocol;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;

import static cc.sighs.dndturn.platform.server.network.CombatIntentHandler.enqueue;

final class InspectionRequests {
    private InspectionRequests() {}

    static void register(net.neoforged.neoforge.network.registration.PayloadRegistrar registrar) {
        registrar.playToServer(InspectionProtocol.Query.TYPE, InspectionProtocol.Query.CODEC, (payload, context) ->
            enqueue(context, player -> net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                ServerRuntime.encounters(player.level().getServer()).inspections().query(player, payload))));
    }
}

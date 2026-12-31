package cc.sighs.dndturn.platform.server.network;

import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;

import static cc.sighs.dndturn.platform.server.network.CombatIntentHandler.enqueue;
import static cc.sighs.dndturn.platform.server.network.CombatIntentHandler.enqueueInput;

final class ActionRequests {
    private ActionRequests() {}

    static void register(net.neoforged.neoforge.network.registration.PayloadRegistrar registrar) {
        registrar.playToServer(ActionProtocol.SelectSlot.TYPE, ActionProtocol.SelectSlot.CODEC, (payload, context) ->
            enqueueInput(context, player -> net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                ServerRuntime.encounters(player.level().getServer()).actions().selectSlot(player, payload))));
        registrar.playToServer(ActionProtocol.Cancel.TYPE, ActionProtocol.Cancel.CODEC, (payload, context) ->
            enqueueInput(context, player -> ServerRuntime.encounters(player.level().getServer()).actions().cancel(player, payload)));
        registrar.playToServer(ActionProtocol.Query.TYPE, ActionProtocol.Query.CODEC, (payload, context) ->
            enqueue(context, player -> net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                ServerRuntime.encounters(player.level().getServer()).actions().discover(player, payload))));
        registrar.playToServer(ActionProtocol.Request.TYPE, ActionProtocol.Request.CODEC, (payload, context) ->
            enqueueInput(context, player -> ServerRuntime.encounters(player.level().getServer()).actions().request(player, payload)));
    }
}

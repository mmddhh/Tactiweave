package cc.sighs.dndturn.platform.server.network;

import cc.sighs.dndturn.platform.network.CharacterProtocol;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import net.minecraft.network.chat.Component;

import static cc.sighs.dndturn.platform.server.network.CombatIntentHandler.enqueueInput;

final class CharacterRequests {
    private CharacterRequests() {}

    static void register(net.neoforged.neoforge.network.registration.PayloadRegistrar registrar) {
        registrar.playToServer(CharacterProtocol.RequestUi.TYPE, CharacterProtocol.RequestUi.CODEC, (payload, context) ->
            enqueueInput(context, player -> {
                var service = ServerRuntime.encounters(player.level().getServer());
                if (service.actorStates().state(player.getUUID()).persistent().character().created()) {
                    cc.sighs.dndturn.platform.server.character.CharacterSheet.send(player);
                } else {
                    ServerRuntime.encounters(player.level().getServer()).actorStates().options().send(player);
                }
            }));
        registrar.playToServer(CharacterProtocol.Submit.TYPE, CharacterProtocol.Submit.CODEC, (payload, context) ->
            enqueueInput(context, player -> net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                ServerRuntime.encounters(player.level().getServer()).actorStates().options().submit(player, payload))));
        registrar.playToServer(CharacterProtocol.SheetAction.TYPE, CharacterProtocol.SheetAction.CODEC, (payload, context) ->
            enqueueInput(context, player -> {
                try {
                    if ("asi".equals(payload.action())) {
                        cc.sighs.dndturn.platform.server.character.CharacterAsi.open(player);
                    } else {
                        cc.sighs.dndturn.platform.server.character.CharacterSubclass.open(player);
                    }
                } catch (RuntimeException failure) {
                    player.sendOverlayMessage(Component.literal("Character choice unavailable"));
                }
            }));
    }
}

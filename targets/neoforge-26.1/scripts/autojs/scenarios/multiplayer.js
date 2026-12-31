function consent() {
    return Java.loadClass("cc.sighs.dndturn.platform.client.input.ClientControl").consent();
}
function respond(agree) {
    var window = consent();
    if (!window || !window.active() || window.members().size() !== 2) throw Error("missing two-player vote");
    var Reply = Java.loadClass("cc.sighs.dndturn.platform.network.EncounterProtocol$ConsentReply");
    var operation = UUID.randomUUID();
    packets.sendToServer(new Reply(window.generation(), window.requestId(), operation, mc.player.getUUID(),
            window.revision(), agree));
    return {operation:String(operation), request:String(window.requestId()), agree:agree};
}

function sendTurn(request, kind) {
    var intent = Java.loadClass("cc.sighs.dndturn.platform.network.EncounterProtocol$CombatIntent");
    var kinds = Java.loadClass("cc.sighs.dndturn.platform.network.EncounterProtocol$IntentKind");
    var state = view.encounter();
    if (!request) request = {operation:String(UUID.randomUUID()), version:Number(state.version())};
    packets.sendToServer(new intent(UUID.fromString(request.operation), state.generation(), state.encounterId(),
            request.version, kinds.valueOf(kind), null));
    return request;
}
function status() {
    var result = view.latestStatus();
    return !result ? null : {id:String(result.operationId()), kind:String(result.kind()), replay:result.replay(),
        accepted:result.accepted(), reason:String(result.reason()), code:String(result.code())};
}

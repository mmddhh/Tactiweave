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

function march(x) {
    var action = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent");
    var target = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent$Target");
    var kinds = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent$TargetKind");
    var capability = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent$Capability");
    var grant = Java.loadClass("cc.sighs.dndturn.domain.ability.GrantEvidence");
    var cell = Java.loadClass("cc.sighs.dndturn.domain.spatial.GridCell");
    var point = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent$Point");
    var approach = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent$Approach");
    var plan = Java.loadClass("cc.sighs.dndturn.platform.client.action.ClientTacticalPlan");
    var goal = new target(kinds.GROUND, String(mc.level.dimension().identifier()), null,
            new cell(x,-58,0), -1,0,0,0);
    var intent = new action("dndturn:move",1,capability.MOVE,goal,grant.basic());
    var aim = new approach(UUID.randomUUID(), 0, new point(x+.5,-58,.5));
    return String(plan.submitPreview(intent.withApproach(aim), -1));
}
function roster() {
    var result = projection(), state = view.encounter();
    result.order = [];
    result.focused = mc.isWindowActive();
    result.plan = String(Java.loadClass("cc.sighs.dndturn.platform.client.action.ClientTacticalPlan").phase());
    result.x = mc.player.getX();
    if (!state) return result;
    result.moving = state.moving();
    result.phase = String(state.phase());
    var it = state.members().iterator();
    while (it.hasNext()) {
        var member = it.next();
        result.order.push({id:String(member.id()), kind:String(member.kind()), initiative:member.initiative(),
            movement:member.movementTicks(), action:member.action(), bonus:member.bonus(), reaction:member.reaction()});
    }
    return result;
}

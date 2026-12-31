var UUID = Java.loadClass("java.util.UUID");
var server = AutoJS.server(), level = server.overworld();
var runtime = Java.loadClass("cc.sighs.dndturn.platform.server.runtime.ServerRuntime").existingEncounter(server);
var player = server.getPlayerList().getPlayers().get(0);
function character() {
    var state = runtime.actorStates().state(player.getUUID()).persistent().character();
    var items = [];
    var stacks = AutoJS.inventory(player);
    for (var i = 0; i < stacks.length; i++) {
        if (!stacks[i].isEmpty()) items.push(String(AutoJS.id(stacks[i].getItem())));
    }
    var delivery = [];
    if (state.created()) {
        var equipment = state.creation().equipment();
        for (var j=0; j<equipment.size(); j++) {
            var observed = equipment.get(j);
            delivery.push({id:String(observed.item()), count:observed.count(), result:String(observed.result()),
                    inserted:observed.inserted(), dropped:observed.dropped()});
        }
    }
    return {created:state.created(), hp:player.getMaxHealth(), items:items, delivery:delivery,
            operation:state.created() ? String(state.creation().operation()) : null};
}

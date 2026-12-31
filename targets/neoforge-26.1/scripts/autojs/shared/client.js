var mc = Java.loadClass("net.minecraft.client.Minecraft").getInstance();
var view = Java.loadClass("cc.sighs.dndturn.platform.client.state.ClientCombatState");
var packets = Java.loadClass("net.neoforged.neoforge.client.network.ClientPacketDistributor");
var UUID = Java.loadClass("java.util.UUID");
function startCombat() {
    if (!mc.player || mc.screen) throw Error("client is not in the world: " + mc.screen);
    var operation = UUID.randomUUID();
    packets.sendToServer(Java.loadClass("cc.sighs.dndturn.platform.network.EncounterProtocol$CombatIntent").start(operation));
    return String(operation);
}
function endTurn() {
    if (!mc.player || mc.screen) throw Error("turn input blocked: " + mc.screen);
    Java.loadClass("cc.sighs.dndturn.platform.client.input.CombatControls").requestFromUi(
        Java.loadClass("cc.sighs.dndturn.platform.network.EncounterProtocol$IntentKind").END_TURN);
    return true;
}
function projection() {
    var state = view.encounter();
    return {screen: String(mc.screen), player: String(mc.player.getUUID()), health: mc.player.getHealth(),
            encounter: state ? String(state.encounterId()) : null,
            current: state ? String(state.current()) : null, round: state ? Number(state.round()) : 0,
            active: !!state && state.active(), members: state ? state.members().size() : 0};
}

function faceAndEnd(away) {
    var rotation = Java.loadClass("net.minecraft.network.protocol.game.ServerboundMovePlayerPacket$Rot");
    var yaw = away ? 90 : -90;
    mc.player.setYRot(yaw);
    mc.player.setXRot(0);
    mc.player.connection.send(new rotation(yaw, 0, mc.player.onGround(), false));
    endTurn();
    // Hold the pointer still across the server-side decision. Pause screens keep dedicated servers running.
    mc.setScreen(new (Java.loadClass("net.minecraft.client.gui.screens.PauseScreen"))(false));
    return true;
}

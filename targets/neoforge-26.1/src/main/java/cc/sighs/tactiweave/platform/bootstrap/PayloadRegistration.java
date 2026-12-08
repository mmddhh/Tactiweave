package cc.sighs.tactiweave.platform.bootstrap;
import cc.sighs.tactiweave.platform.network.*;
import cc.sighs.tactiweave.platform.server.network.CombatIntentHandler;
import static cc.sighs.tactiweave.platform.network.EncounterProtocol.*;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
public final class PayloadRegistration {
 private PayloadRegistration() {}
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(cc.sighs.tactiweave.platform.ModIdentity.MOD_ID);
        CombatIntentHandler.register(registrar);
        registrar.playToClient(InspectionProtocol.Reply.TYPE, InspectionProtocol.Reply.CODEC);
        registrar.playToClient(CharacterProtocol.Detail.TYPE, CharacterProtocol.Detail.CODEC);
        registrar.playToClient(CharacterProtocol.CreationResult.TYPE, CharacterProtocol.CreationResult.CODEC);
        registrar.playToClient(CharacterProtocol.Open.TYPE, CharacterProtocol.Open.CODEC);
        registrar.playToClient(CharacterProtocol.Sheet.TYPE, CharacterProtocol.Sheet.CODEC);
        registrar.playToClient(CharacterProtocol.AsiOpen.TYPE, CharacterProtocol.AsiOpen.CODEC);
        registrar.playToClient(CharacterProtocol.SubclassOpen.TYPE, CharacterProtocol.SubclassOpen.CODEC);
        registrar.playToClient(CharacterProtocol.Reply.TYPE, CharacterProtocol.Reply.CODEC);
        registrar.playToClient(ActionProtocol.Options.TYPE, ActionProtocol.Options.CODEC);
        registrar.playToClient(ActionProtocol.Projection.TYPE, ActionProtocol.Projection.CODEC);
        registrar.playToClient(AttackFeedback.TYPE, AttackFeedback.CODEC);
        registrar.playToClient(BodyState.TYPE, BodyState.STREAM_CODEC);
        registrar.playToClient(EntitySimulation.TYPE, EntitySimulation.STREAM_CODEC);
        registrar.playToClient(TacticalSwing.TYPE, TacticalSwing.STREAM_CODEC);
        registrar.playToClient(EncounterState.TYPE, EncounterState.STREAM_CODEC);
        registrar.playToClient(IntentStatus.TYPE, IntentStatus.STREAM_CODEC);
        registrar.playToClient(ConsentState.TYPE, ConsentState.STREAM_CODEC);
    }
}

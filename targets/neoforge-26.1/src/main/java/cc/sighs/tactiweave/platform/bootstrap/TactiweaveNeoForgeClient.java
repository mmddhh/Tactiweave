package cc.sighs.tactiweave.platform.bootstrap;

import cc.sighs.tactiweave.platform.network.CharacterProtocol;
import cc.sighs.tactiweave.platform.client.ui.CharacterCreationScreen;
import cc.sighs.tactiweave.platform.client.action.ClientTacticalPlan;
import cc.sighs.tactiweave.platform.client.input.CombatControls;
import cc.sighs.tactiweave.platform.client.presentation.ClientPresentation;
import cc.sighs.tactiweave.platform.client.presentation.PresentationAdapters;
import cc.sighs.tactiweave.platform.client.render.ActionPreviewRenderer;
import cc.sighs.tactiweave.platform.client.render.AttackFeedbackRenderer;
import cc.sighs.tactiweave.platform.network.AttackFeedback;
import cc.sighs.tactiweave.platform.client.simulation.ClientEntitySimulation;
import cc.sighs.tactiweave.platform.client.state.ClientInspection;
import cc.sighs.tactiweave.platform.client.ui.TacticalOverlay;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.network.EncounterProtocol;
import cc.sighs.tactiweave.platform.network.InspectionProtocol;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = TactiweaveNeoForge.MOD_ID, dist = Dist.CLIENT)
public final class TactiweaveNeoForgeClient {
    public TactiweaveNeoForgeClient(IEventBus modBus) {
        modBus.addListener(TactiweaveNeoForgeClient::registerPayloads);
        modBus.addListener((net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event) ->
            event.enqueueWork(PresentationAdapters::freeze));
        modBus.addListener(CombatControls::registerKeys);
        modBus.addListener(CombatControls::registerHud);
        modBus.addListener(cc.sighs.tactiweave.platform.client.ui.OverlayUi::registerReload);
        modBus.addListener(ClientPresentation::register);
        NeoForge.EVENT_BUS.addListener(cc.sighs.tactiweave.platform.client.ClientSession::onClientTick);
        NeoForge.EVENT_BUS.addListener(ActionPreviewRenderer::extract);
        NeoForge.EVENT_BUS.addListener(AttackFeedbackRenderer::extract);
        NeoForge.EVENT_BUS.addListener(ClientPresentation::tick);
        NeoForge.EVENT_BUS.addListener(ClientPresentation::leave);
        NeoForge.EVENT_BUS.addListener(CombatControls::onClientTick);
        NeoForge.EVENT_BUS.addListener(CombatControls::onKeyInput);
        NeoForge.EVENT_BUS.addListener(TacticalOverlay::hideVanillaHotbar);
    }

    private static void registerPayloads(RegisterClientPayloadHandlersEvent event) {
        event.register(InspectionProtocol.Reply.TYPE, ClientInspection::receive);
        event.register(CharacterProtocol.Detail.TYPE,
            CharacterCreationScreen::receiveDetail);
        event.register(CharacterProtocol.CreationResult.TYPE,
            CharacterCreationScreen::receiveResult);
        event.register(cc.sighs.tactiweave.platform.network.CharacterProtocol.Open.TYPE,
            cc.sighs.tactiweave.platform.client.ui.CharacterCreationScreen::receiveOpen);
        event.register(cc.sighs.tactiweave.platform.network.CharacterProtocol.Sheet.TYPE,
            cc.sighs.tactiweave.platform.client.ui.CharacterSheetScreen::receiveSheet);
        event.register(cc.sighs.tactiweave.platform.network.CharacterProtocol.AsiOpen.TYPE,
            cc.sighs.tactiweave.platform.client.ui.CharacterAsiScreen::receiveOpen);
        event.register(cc.sighs.tactiweave.platform.network.CharacterProtocol.SubclassOpen.TYPE,
            cc.sighs.tactiweave.platform.client.ui.CharacterSubclassScreen::receiveOpen);
        event.register(cc.sighs.tactiweave.platform.network.CharacterProtocol.Reply.TYPE,
            cc.sighs.tactiweave.platform.client.ui.CharacterCreationScreen::receiveReply);
        event.register(ActionProtocol.Options.TYPE, ClientTacticalPlan::receiveOptions);
        event.register(ActionProtocol.Projection.TYPE, ClientTacticalPlan::receive);
        event.register(AttackFeedback.TYPE, AttackFeedbackRenderer::receive);
        event.register(EncounterProtocol.BodyState.TYPE, cc.sighs.tactiweave.platform.client.ClientSession::receive);
        event.register(EncounterProtocol.EntitySimulation.TYPE, ClientEntitySimulation::receive);
        event.register(EncounterProtocol.TacticalSwing.TYPE, ClientPresentation::receiveSwing);
        event.register(EncounterProtocol.EncounterState.TYPE, cc.sighs.tactiweave.platform.client.ClientSession::receiveEncounter);
        event.register(EncounterProtocol.IntentStatus.TYPE, cc.sighs.tactiweave.platform.client.ClientSession::receiveIntentStatus);
        event.register(EncounterProtocol.ConsentState.TYPE, cc.sighs.tactiweave.platform.client.ClientSession::receiveConsent);
    }
}

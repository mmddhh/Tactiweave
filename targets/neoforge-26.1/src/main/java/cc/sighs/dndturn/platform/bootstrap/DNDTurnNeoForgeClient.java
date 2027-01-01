package cc.sighs.dndturn.platform.bootstrap;

import cc.sighs.dndturn.platform.client.action.ClientTacticalPlan;
import cc.sighs.dndturn.platform.client.input.CombatControls;
import cc.sighs.dndturn.platform.client.presentation.ClientPresentation;
import cc.sighs.dndturn.platform.client.presentation.PresentationAdapters;
import cc.sighs.dndturn.platform.client.render.ActionPreviewRenderer;
import cc.sighs.dndturn.platform.client.simulation.ClientEntitySimulation;
import cc.sighs.dndturn.platform.client.state.ClientInspection;
import cc.sighs.dndturn.platform.client.ui.TacticalOverlay;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import cc.sighs.dndturn.platform.network.InspectionProtocol;
import cc.sighs.dndturn.platform.network.JournalProtocol;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = DNDTurnNeoForge.MOD_ID, dist = Dist.CLIENT)
public final class DNDTurnNeoForgeClient {
    public DNDTurnNeoForgeClient(IEventBus modBus) {
        modBus.addListener(DNDTurnNeoForgeClient::registerPayloads);
        modBus.addListener((net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event) ->
            event.enqueueWork(PresentationAdapters::freeze));
        modBus.addListener(CombatControls::registerKeys);
        modBus.addListener(CombatControls::registerHud);
        modBus.addListener(cc.sighs.dndturn.platform.client.ui.OverlayUi::registerReload);
        modBus.addListener(ClientPresentation::register);
        NeoForge.EVENT_BUS.addListener(cc.sighs.dndturn.platform.client.ClientSession::onClientTick);
        NeoForge.EVENT_BUS.addListener(ActionPreviewRenderer::extract);
        NeoForge.EVENT_BUS.addListener(ClientPresentation::tick);
        NeoForge.EVENT_BUS.addListener(ClientPresentation::leave);
        NeoForge.EVENT_BUS.addListener(CombatControls::onClientTick);
        NeoForge.EVENT_BUS.addListener(CombatControls::onKeyInput);
        NeoForge.EVENT_BUS.addListener(TacticalOverlay::hideVanillaHotbar);
    }

    private static void registerPayloads(RegisterClientPayloadHandlersEvent event) {
        event.register(InspectionProtocol.Reply.TYPE, ClientInspection::receive);
        event.register(cc.sighs.dndturn.platform.network.CharacterProtocol.Open.TYPE,
            cc.sighs.dndturn.platform.client.ui.CharacterCreationScreen::receiveOpen);
        event.register(cc.sighs.dndturn.platform.network.CharacterProtocol.Sheet.TYPE,
            cc.sighs.dndturn.platform.client.ui.CharacterSheetScreen::receiveSheet);
        event.register(cc.sighs.dndturn.platform.network.CharacterProtocol.AsiOpen.TYPE,
            cc.sighs.dndturn.platform.client.ui.CharacterAsiScreen::receiveOpen);
        event.register(cc.sighs.dndturn.platform.network.CharacterProtocol.SubclassOpen.TYPE,
            cc.sighs.dndturn.platform.client.ui.CharacterSubclassScreen::receiveOpen);
        event.register(cc.sighs.dndturn.platform.network.CharacterProtocol.Reply.TYPE,
            cc.sighs.dndturn.platform.client.ui.CharacterChoiceScreen::receiveReply);
        event.register(ActionProtocol.SelectionResult.TYPE, ClientTacticalPlan::receiveSelection);
        event.register(ActionProtocol.Options.TYPE, ClientTacticalPlan::receiveOptions);
        event.register(ActionProtocol.Projection.TYPE, ClientTacticalPlan::receive);
        event.register(EncounterProtocol.BodyState.TYPE, cc.sighs.dndturn.platform.client.ClientSession::receive);
        event.register(EncounterProtocol.EntitySimulation.TYPE, ClientEntitySimulation::receive);
        event.register(EncounterProtocol.TacticalSwing.TYPE, ClientPresentation::receiveSwing);
        event.register(EncounterProtocol.EncounterState.TYPE, cc.sighs.dndturn.platform.client.ClientSession::receiveEncounter);
        event.register(JournalProtocol.Batch.TYPE, cc.sighs.dndturn.platform.client.ClientSession::receiveJournal);
        event.register(EncounterProtocol.IntentStatus.TYPE, cc.sighs.dndturn.platform.client.ClientSession::receiveIntentStatus);
        event.register(EncounterProtocol.ConsentState.TYPE, cc.sighs.dndturn.platform.client.ClientSession::receiveConsent);
    }
}

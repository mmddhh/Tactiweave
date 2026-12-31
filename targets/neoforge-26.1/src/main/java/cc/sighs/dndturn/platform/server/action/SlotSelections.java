package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.observation.ItemStackFingerprint;
import cc.sighs.dndturn.platform.server.control.VanillaInputPolicy;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator.*;

final class SlotSelections {
    private final ActionExecutionCoordinator coordinator;
    private final Map<UUID, ActionProtocol.SelectionResult> current = new HashMap<>();
    private final LinkedHashMap<UUID, Receipt> receipts = new LinkedHashMap<>();

    private record Receipt(UUID player, ActionProtocol.SelectionResult result) {}

    SlotSelections(ActionExecutionCoordinator coordinator) { this.coordinator = coordinator; }

    ActionProtocol.SelectionResult select(ServerPlayer player, ActionProtocol.SelectSlot request) {
        if (!coordinator.server.isSameThread()) throw new IllegalStateException("server thread required");
        var actor = player.getUUID();
        var previous = receipts.get(request.selection());
        if (previous != null) {
            if (previous.player().equals(actor) && previous.result().request().equals(request)) return previous.result();
            return new ActionProtocol.SelectionResult(request, null, "selection id conflict",
                    new ActionFailure.Details(ActionFailure.Code.PAYLOAD_CONFLICT, ActionFailure.Retry.REFRESH_AND_REPROPOSE));
        }
        ActionProtocol.SelectionResult result;
        try {
            coordinator.requireOpen();
            if (!coordinator.generation.equals(request.generation()) || player.getId() != request.actorId())
                throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "expired session");
            coordinator.admission.requireAbilityWork(actor, request.encounter(), AbilityWorkBudget.Work.QUERY);
            coordinator.requireReleasedControl(actor);
            if (!request.encounter().equals(coordinator.engine.encounterOf(actor))
                    || !coordinator.admission.mayOrganizeInventory(player) || coordinator.running(actor))
                throw new IllegalStateException("not an interactive member turn");
            if (coordinator.engine.stateView(request.encounter()).version() != request.version())
                throw ActionFailure.staleEncounter();
            var instance = coordinator.actorStates.context(player).instance();
            var last = current.get(actor);
            if (last != null && last.request().encounter().equals(request.encounter())
                    && instance.equals(last.proof().instance()) && request.revision() <= last.request().revision())
                throw ActionFailure.source("stale selection");
            var stack = request.hand() == ActionIntent.Hand.MAIN_HAND
                    ? player.getInventory().getItem(request.slot()) : player.getOffhandItem();
            var item = new ActionIntent.ItemReference(request.slot(), ItemStackFingerprint.revision(player, stack));
            var proof = new ActionProtocol.SelectionProof(request.selection(), instance, request.hand(), item);
            if (request.hand() == ActionIntent.Hand.MAIN_HAND) player.getInventory().setSelectedSlot(request.slot());
            result = new ActionProtocol.SelectionResult(request, proof, "", ActionFailure.Details.NONE);
            current.put(actor, result);
            VanillaInputPolicy.correctInventory(player);
        } catch (RuntimeException failure) {
            result = new ActionProtocol.SelectionResult(request, null, Objects.toString(failure.getMessage(), "selection failed"),
                    ActionFailure.classify(failure));
        }
        receipts.put(request.selection(), new Receipt(actor, result));
        if (receipts.size() > 4096) receipts.pollFirstEntry();
        return result;
    }

    void verify(ServerPlayer player, UUID encounter, ActionProtocol.SelectionProof proof, ActionIntent.Target target, int targetId) {
        if (target.entity() != null) {
            var entity = player.level().getEntity(target.entity());
            if (entity == null || entity.getId() != targetId) throw ActionFailure.source("target instance changed");
        }
        if (proof == null) return; // Pure movement has no equipment source.
        var confirmation = current.get(player.getUUID());
        if (confirmation == null || !confirmation.request().encounter().equals(encounter)
                || !confirmation.proof().equals(proof) || !proof.instance().equals(coordinator.actorStates.context(player).instance())
                || proof.hand() == ActionIntent.Hand.MAIN_HAND && player.getInventory().getSelectedSlot() != proof.item().slot()
                || !proof.item().revision().equals(ItemStackFingerprint.revision(player,
                    player.getItemInHand(InteractionHand.valueOf(proof.hand().name())))))
            throw ActionFailure.source("selection or item changed");
    }

    void expire() {
        current.entrySet().removeIf(e -> !e.getValue().request().encounter().equals(coordinator.engine.encounterOf(e.getKey())));
    }

    void clear() { current.clear(); receipts.clear(); }
}

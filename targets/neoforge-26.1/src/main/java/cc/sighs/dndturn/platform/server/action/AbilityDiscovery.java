package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;

import cc.sighs.dndturn.domain.ability.AbilityDefinition;
import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.resolution.RuleResolver;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.observation.ItemStackFingerprint;
import cc.sighs.dndturn.platform.server.actor.ActorEquipment;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator.*;

final class AbilityDiscovery {
    private final ActionExecutionCoordinator coordinator;

    AbilityDiscovery(ActionExecutionCoordinator owner) { this.coordinator = owner; }

    private ActionProtocol.Options discoveryFailure(ActionProtocol.Query query, RuntimeException failure) {
        DebugDiagnostics.log("QUERY_REJECTED", () -> "query=" + query.query() + " encounter=" + query.encounter()
            + " selection=" + query.revision() + " slot=" + query.slot() + " hand=" + query.hand()
            + " failure=" + ActionFailure.classify(failure) + " exception=" + DebugDiagnostics.failure(failure));
        return new ActionProtocol.Options(coordinator.generation, query.encounter(), query.query(), 0, List.of(),
            failure.getMessage() == null ? "discovery unavailable" : failure.getMessage(), query.revision(), null, "", List.of(), "", query.proof().selection(), ActionFailure.classify(failure));
    }

    private record Reply(UUID actor, ActionProtocol.Query query, ActionProtocol.Options options) {}
    private final LinkedHashMap<UUID, Reply> replies = new LinkedHashMap<>();

    ActionProtocol.Options discover(ServerPlayer player, ActionProtocol.Query query) {
        if (!coordinator.server.isSameThread()) throw new IllegalStateException("server thread required");
        var prior = replies.get(query.query());
        if (prior != null) {
            if (prior.actor().equals(player.getUUID()) && prior.query().equals(query)) return prior.options();
            return discoveryFailure(query, new ActionFailure(ActionFailure.Code.PAYLOAD_CONFLICT,
                    ActionFailure.Retry.REFRESH_AND_REPROPOSE, "query id conflict"));
        }
        var response = evaluate(player, query);
        replies.put(query.query(), new Reply(player.getUUID(), query, response));
        if (replies.size() > 256) replies.pollFirstEntry();
        return response;
    }

    void clear() { replies.clear(); }

    private ActionProtocol.Options evaluate(ServerPlayer player, ActionProtocol.Query query) {
        if (!coordinator.server.isSameThread()) throw new IllegalStateException("server thread required");
        var offers = new ArrayList<ActionProtocol.Offer>();
        var abilities = new ArrayList<ActionProtocol.Ability>();
        long version = 0;
        try {
            if (!coordinator.generation.equals(query.generation())) throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "expired session");
            coordinator.requireReleasedControl(player.getUUID());
            if (!query.encounter().equals(coordinator.engine.encounterOf(player.getUUID()))
                || !coordinator.admission.mayOrganizeInventory(player)) throw new IllegalStateException("not an interactive member turn");
            if (coordinator.running(player.getUUID())) throw new IllegalStateException("cannot change selection while plan is running");
            coordinator.admission.requireAbilityWork(player.getUUID(), query.encounter(), AbilityWorkBudget.Work.QUERY);
            coordinator.slotSelections.verify(player, query.encounter(), query.proof(), query.target(), query.targetId());
            var selectedStack = player.getItemInHand(InteractionHand.valueOf(query.hand().name()));
            var state = coordinator.engine.stateView(query.encounter()); version = state.version();
            if (version != query.version()) throw ActionFailure.staleEncounter();
            var selected = query.target();
            var actor = coordinator.actorStates.context(player);
            var actorSnapshot = coordinator.actorStates.snapshots().capture(actor, state);
            try (var queryService = new cc.sighs.dndturn.platform.server.query.AbilityQueryService(coordinator.actorStates.snapshots())) {
                for (var binding : actorSnapshot.abilities()) {
                    if (binding.definition().activation() != AbilityDefinition.Activation.MANUAL) continue;
                    var adapter = binding.definition();
                    var source = binding.source();
                    if (source.hand() != null && source.hand() != query.hand()) continue;
                    abilities.add(new ActionProtocol.Ability(adapter.id(), adapter.label(), adapter.kind(), adapter.targets(), adapter.version(), source));
                    ActionIntent.Target target = selected;
                    if (adapter.targets().contains(ActionIntent.TargetKind.SELF))
                        target = new ActionIntent.Target(ActionIntent.TargetKind.SELF, selected.dimension(), null, null, -1, 0, 0, 0);
                    else if (selected.kind() == ActionIntent.TargetKind.BLOCK && adapter.targets().contains(ActionIntent.TargetKind.GROUND)) {
                        BlockPos adjacent = ActionExecutionCoordinator.pos(selected.cell()).relative(Direction.values()[selected.face()]);
                        target = new ActionIntent.Target(ActionIntent.TargetKind.GROUND, selected.dimension(), null, ActionExecutionCoordinator.cell(adjacent), -1, 0, 0, 0);
                    }
                    if (!adapter.targets().contains(target.kind())) continue;
                    var intent = new ActionIntent(adapter.id(), adapter.version(), adapter.kind(), target, source);
                    String reason = "";
                    ActionFailure.Details failure = ActionFailure.Details.NONE;
                    boolean approach = false;
                    try {
                        if (!intent.target().dimension().equals(player.level().dimension().identifier().toString()))
                            throw new IllegalStateException("target dimension changed");
                        if (source.kind() == GrantEvidence.Kind.EQUIPMENT)
                            ActorEquipment.validate(actor, source, source.item().revision());
                        var resolution = queryService.evaluate(actor, actorSnapshot, state, intent);
                        cc.sighs.dndturn.platform.server.ability.AbilityQueries.requireAccepted(resolution);
                        var targetPosition = ActionExecutionCoordinator.targetCell(player, intent);
                        if (targetPosition != null && !player.level().hasChunkAt(ActionExecutionCoordinator.pos(targetPosition)))
                            throw new IllegalStateException("target outside loaded encounter");
                        if (resolution.status() == RuleResolver.Status.REQUIRES_APPROACH) {
                            approach = true;
                            if (state.members().get(player.getUUID()).movementTicks() == 0) reason = "movement budget exhausted";
                            else coordinator.planAdmission.path(player, intent, state, ActionExecutionCoordinator.targetCell(player,intent));
                        }
                    } catch (RuntimeException rejected) { reason = rejected.getMessage() == null ? "behavior unavailable" : rejected.getMessage(); failure = ActionFailure.classify(rejected); }
                    if (!reason.isEmpty() && failure.code() == ActionFailure.Code.NONE) failure = ActionFailure.Details.REJECTED;
                    offers.add(new ActionProtocol.Offer(adapter.label(), intent, reason, approach, failure));
                    if (DebugDiagnostics.enabled()) {
                        var diagnosticOffer = offers.getLast();
                        DebugDiagnostics.log("PLAYER_OFFER", () -> "actor=" + player.getUUID() + " query=" + query.query()
                            + " " + DebugDiagnostics.intent(diagnosticOffer.intent())
                            + " approachRequired=" + diagnosticOffer.approach()
                            + " failure=" + diagnosticOffer.failure() + " reason=" + diagnosticOffer.reason());
                    }
                }
            }
            var response = new ActionProtocol.Options(coordinator.generation, query.encounter(), query.query(), version, offers, "", query.revision(),
                new ActionIntent.ItemReference(query.slot(), ItemStackFingerprint.revision(player, player.getItemInHand(InteractionHand.valueOf(query.hand().name())))),
                defaultBehavior(player.getItemInHand(InteractionHand.valueOf(query.hand().name())),abilities),
                List.copyOf(abilities), selectedStack.getHoverName().getString(), query.proof().selection(), ActionFailure.Details.NONE);
            return response;
        } catch (RuntimeException failure) {
            return discoveryFailure(query, failure);
        }
    }

    private static String defaultBehavior(net.minecraft.world.item.ItemStack stack,List<ActionProtocol.Ability> abilities) {
        if (stack.isEmpty()) return "dndturn:intrinsic_melee";
        if (stack.getItem() instanceof net.minecraft.world.item.BlockItem) return "dndturn:place";
        if (stack.getItem() instanceof net.minecraft.world.item.BowItem) return "dndturn:bow";
        if (stack.getItem() instanceof net.minecraft.world.item.CrossbowItem) return "dndturn:crossbow";
        if (stack.getItem() instanceof net.minecraft.world.item.SnowballItem) return "dndturn:snowball";
        if (stack.has(net.minecraft.core.component.DataComponents.CONSUMABLE)) return "dndturn:consume";
        for (var ability:abilities) if (Set.of("dndturn:equip","dndturn:brush","dndturn:spawn_item","dndturn:bucket","dndturn:bottle",
            "dndturn:fishing_rod","dndturn:reel","dndturn:egg","dndturn:experience_bottle","dndturn:splash_potion").contains(ability.id())) return ability.id();
        return "dndturn:melee";
    }
}

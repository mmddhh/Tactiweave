package cc.sighs.dndturn.platform.client.action;

import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.platform.client.state.ClientCombatState;
import cc.sighs.dndturn.platform.client.state.ClientJournal;
import cc.sighs.dndturn.platform.network.ActionProtocol;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import cc.sighs.dndturn.platform.network.JournalProtocol;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class ActionPlanTest {
    @AfterEach
    void reset() {
        ClientTacticalPlan.reset();
        ClientCombatState.reset();
    }

    @Test
    void journalRetainsObservedLossAndRejectsDuplicateOrStaleReceipts() {
        var generation = UUID.randomUUID();
        var encounter = UUID.randomUUID();
        var actor = UUID.randomUUID();
        var viewer = UUID.randomUUID();
        var hit = new JournalProtocol.Hit(CombatRules.RollMode.ADVANTAGE, 3, 16, 16, 19, 12, true, false,
            5, 2, DamageTrace.Stage.VANILLA_ACCEPTED, new DamagePacket.Save(13, 2, 12, true),
            List.of(new JournalProtocol.Segment(DamageType.COLD, 10, 5, false, true, false)), 0, 0);
        var entry = new JournalProtocol.Entry(UUID.randomUUID(), actor, viewer, OperationRecord.Kind.DAMAGE,
            "dndturn:content_action", OperationRecord.Outcome.COMPLETED, "", ActionFailure.Code.NONE,
            ActionFailure.Retry.NONE, 0, 3, hit, "bite");
        var batch = new JournalProtocol.Batch(generation, encounter, 2, 7, List.of(entry));
        var buffer = io.netty.buffer.Unpooled.buffer();
        try {
            JournalProtocol.Batch.CODEC.encode(buffer, batch);
            org.junit.jupiter.api.Assertions.assertEquals(batch, JournalProtocol.Batch.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
        var roster = List.of(new EncounterProtocol.MemberNotice(actor, "Wolf", 10, 0, false, false, 20, true, true, true));
        ClientCombatState.applyEncounterState(new EncounterProtocol.EncounterState(generation, encounter, 2,
            true, 5, 1, 1, actor, 0, 20, true, true, true, 0, false, null, roster, 9, true));
        ClientJournal.accept(new JournalProtocol.Batch(generation, encounter, 1, 7, List.of(entry)), viewer);
        ClientJournal.accept(new JournalProtocol.Batch(generation, encounter, 2, 10, List.of(entry)), viewer);
        assertTrue(ClientJournal.lines().isEmpty(), "accepted a prior session or unpublished history");
        ClientJournal.accept(batch, viewer);
        ClientJournal.accept(batch, viewer);
        ClientJournal.accept(new JournalProtocol.Batch(generation, encounter, 2, 9, List.of(entry)), viewer);
        assertTrue(ClientJournal.lines().size() == 1, "duplicate page or operation produced a second hit");
        var line = ClientJournal.lines().getFirst();
        assertTrue(line.summary().contains("Wolf") && line.summary().contains("−3")
            && line.detail().contains("吸收损失 2"), "tactical damage replaced the observed losses");
        ClientCombatState.applyEncounterState(new EncounterProtocol.EncounterState(generation, encounter, 2,
            false, 6, 3, 0, null, 0, 0, false, false, false, 0, false, null));
        ClientJournal.accept(batch, viewer);
        assertTrue(ClientJournal.lines().isEmpty(), "late receipt revived a closed journal");
    }

    @Test
    void checkItemUse() {
        var source = cc.sighs.dndturn.domain.ability.GrantEvidence.equipment(ActionIntent.Hand.MAIN_HAND,
            new ActionIntent.ItemReference(0, "confirmed-item"));
        var tool = new ActionProtocol.Ability("dndturn:tool", "tool", ActionIntent.Capability.USE_ITEM,
            java.util.Set.of(ActionIntent.TargetKind.BLOCK), 1, source);
        var nativeUse = new ActionProtocol.Ability("dndturn:native_use", "use", ActionIntent.Capability.USE_ITEM,
            java.util.Set.of(ActionIntent.TargetKind.SELF), 1, source);
        var entityUse = new ActionProtocol.Ability("dndturn:entity_item", "entity", ActionIntent.Capability.USE_ITEM,
            java.util.Set.of(ActionIntent.TargetKind.ENTITY), 1, source);
        var generic = java.util.List.of(nativeUse, entityUse, tool);
        assertTrue(ItemUseSelection.resolve(generic, ActionIntent.TargetKind.BLOCK) == tool,
            "cursor block lost its useOn binding to self use");
        assertTrue(ItemUseSelection.resolve(generic, ActionIntent.TargetKind.ENTITY) == entityUse,
            "cursor entity lost its interaction binding");
        assertTrue(ItemUseSelection.resolve(generic, ActionIntent.TargetKind.SELF) == nativeUse,
            "untargeted native use unavailable");
        for (String id : java.util.List.of("place", "bucket")) {
            var dedicated = new ActionProtocol.Ability("dndturn:" + id, id,
                id.equals("place") ? ActionIntent.Capability.PLACE : ActionIntent.Capability.USE_ITEM,
                java.util.Set.of(ActionIntent.TargetKind.BLOCK), 1, source);
            var choices = java.util.List.of(tool, nativeUse, entityUse, dedicated);
            assertTrue(ItemUseSelection.resolve(choices, ActionIntent.TargetKind.BLOCK) == dedicated,
                "generic entry bypassed dedicated lifecycle: " + id);
            assertTrue(ItemUseSelection.resolve(choices, ActionIntent.TargetKind.SELF) == null,
                "missing cursor target fell back to untargeted use: " + id);
            assertTrue(ItemUseSelection.resolve(choices, ActionIntent.TargetKind.ENTITY) == entityUse,
                "item lost native entity interaction: " + id);
        }
        var consume = new ActionProtocol.Ability("dndturn:consume", "consume", ActionIntent.Capability.USE_ITEM,
            java.util.Set.of(ActionIntent.TargetKind.SELF), 1, source);
        assertTrue(ItemUseSelection.resolve(java.util.List.of(tool, consume), ActionIntent.TargetKind.BLOCK) == tool,
            "consumable lost native useOn semantics");
        assertTrue(ItemUseSelection.resolve(java.util.List.of(tool, consume), ActionIntent.TargetKind.SELF) == consume,
            "consumable self use lost its confirmed source");
        var block = new ActionProtocol.Ability("dndturn:block", "block", ActionIntent.Capability.USE_BLOCK,
            java.util.Set.of(ActionIntent.TargetKind.BLOCK), 1, cc.sighs.dndturn.domain.ability.GrantEvidence.basic());
        assertTrue(!ItemUseSelection.includes(block), "free block interaction merged into paid item use");
        TacticalSelection.useItem = true;
        ClientTacticalPlan.cancel();
        assertTrue(!TacticalSelection.useItem, "cancel retained item dispatch mode");
        TacticalSelection.useItem = true;
        ClientTacticalPlan.reset();
        assertTrue(!TacticalSelection.useItem, "new session inherited item dispatch mode");
    }

    @Test
    void checkExitReplies() throws Exception {
        var controls = cc.sighs.dndturn.platform.client.input.CombatControls.class;
        var operation = controls.getDeclaredField("exitOperationId"); operation.setAccessible(true);
        var retry = controls.getDeclaredField("exitRetryPending"); retry.setAccessible(true);
        var id = java.util.UUID.randomUUID();
        var stale = new cc.sighs.dndturn.platform.network.EncounterProtocol.IntentStatus(
            java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), id,
            cc.sighs.dndturn.platform.network.EncounterProtocol.IntentKind.EXIT, false, "stale", false,
            -1, 0, 0, cc.sighs.dndturn.domain.encounter.StartDisposition.NONE,
            cc.sighs.dndturn.domain.encounter.operation.ActionFailure.Code.STALE_ENCOUNTER,
            cc.sighs.dndturn.domain.encounter.operation.ActionFailure.Retry.REFRESH_AND_REPROPOSE);
        cc.sighs.dndturn.platform.client.input.CombatControls.reset();
        cc.sighs.dndturn.platform.client.input.CombatControls.onIntentStatus(stale);
        assertTrue(!retry.getBoolean(null), "late EXIT reply revived a reset request");
        var replacement = java.util.UUID.randomUUID(); operation.set(null, replacement);
        cc.sighs.dndturn.platform.client.input.CombatControls.onIntentStatus(stale);
        assertTrue(replacement.equals(operation.get(null)) && !retry.getBoolean(null), "old EXIT reply overwrote a newer request");
        operation.set(null, id);
        cc.sighs.dndturn.platform.client.input.CombatControls.onIntentStatus(stale);
        assertTrue(retry.getBoolean(null) && operation.get(null) == null, "current stale EXIT did not retain refresh retry");
        cc.sighs.dndturn.platform.client.input.CombatControls.reset();
    }

    @Test
    void checkSelectionLifecycle() {
        var intrinsic = attackAbility("dndturn:intrinsic_melee");
        var melee = attackAbility("dndturn:melee");
        var bow = attackAbility("dndturn:bow");
        var candidates = java.util.List.of(intrinsic, melee, bow);
        assertTrue("dndturn:intrinsic_melee".equals(TacticalSelection.attackForSelection(false, false, bow.id(), candidates)),
            "unselected held item replaced empty-hand attack");
        assertTrue("dndturn:intrinsic_melee".equals(TacticalSelection.attackForSelection(true, true, melee.id(), candidates)),
            "empty selected slot lost empty-hand attack");
        assertTrue(bow.id().equals(TacticalSelection.attackForSelection(true, false, bow.id(), candidates)),
            "selected ranged item used an unrelated attack");
        assertTrue(melee.id().equals(TacticalSelection.attackForSelection(true, false, "dndturn:place", java.util.List.of(intrinsic, melee))),
            "selected ordinary item fell back to intrinsic attack");
        assertTrue(TacticalSelection.attackForSelection(true, false, "unsupported", java.util.List.of(intrinsic)) == null,
            "unsupported item silently fell back to empty hand");
        ClientTacticalPlan.reset();
        assertTrue(ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.IDLE, "entry armed a default action");
        assertTrue(!ClientTacticalPlan.previewClick(null), "idle left-click entered the preview path");
        ClientTacticalPlan.worldClick(false, java.util.UUID.randomUUID(), null);
        ClientTacticalPlan.worldClick(false, null, null);
        assertTrue(ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.IDLE && ClientTacticalPlan.inspected() == null,
            "idle left-click inspected or moved");
        TacticalSelection.itemSelected = true;
        TacticalSelection.slot = 3;
        TacticalSelection.behavior = "dndturn:melee";
        TacticalSelection.preferredCost = ActionIntent.Capability.ATTACK;
        TacticalRequests.queryId = java.util.UUID.randomUUID();
        ClientTacticalPlan.submitAfterQuery = true;
        ClientTacticalPlan.phase = ClientTacticalPlan.Phase.QUERYING;
        ClientTacticalPlan.suspendSelection();
        assertTrue(ClientTacticalPlan.selectedSlot(3) && "dndturn:melee".equals(TacticalSelection.behavior),
            "turn boundary lost item or ability choice");
        assertTrue(TacticalRequests.queryId == null && !ClientTacticalPlan.submitAfterQuery,
            "turn boundary retained a pending submission");
        assertTrue(!ClientTacticalPlan.previewClick(null), "suspended choice executed before confirmation");
        ClientTacticalPlan.reset();
        assertTrue(!ClientTacticalPlan.selectedSlot(3) && TacticalSelection.behavior == null,
            "new encounter inherited previous selection");
    }

    @Test
    void checkDiscoveryLifecycle() {
        var actor = java.util.UUID.randomUUID();
        ClientTacticalPlan.reset();
        TacticalSelection.itemSelected = true;
        TacticalSelection.slot = 3;
        ClientTacticalPlan.arming = true;
        ClientTacticalPlan.phase = ClientTacticalPlan.Phase.TARGETING;
        TacticalRequests.beginQuery(actor, 7, false);
        assertTrue(!TacticalTurn.observeTurn(actor, 7), "first tick invalidated a query from the same turn");
        var pending = new ActionProtocol.SelectSlot(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
                java.util.UUID.randomUUID(), 1, ClientTacticalPlan.revision, ActionIntent.Hand.MAIN_HAND, 3, 1);
        TacticalRequests.pending = pending;
        assertTrue(TacticalRequests.matches(pending), "current selection lost");
        ClientTacticalPlan.suspendSelection();
        assertTrue(!TacticalRequests.matches(pending), "late slot reply revived canceled selection");
        TacticalRequests.beginQuery(actor, 7, false);
        ClientTacticalPlan.arming = true;
        var melee = attackAbility("dndturn:melee");
        var reply = options(java.util.List.of(melee), "", true);
        TacticalRequests.applyOptions(reply, false);
        assertTrue(ClientTacticalPlan.abilities().equals(java.util.List.of(melee)), "weapon confirmation lost the dynamic action row");
        assertTrue(ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.TARGETING, "weapon confirmation did not arm targeting");
        assertTrue(TacticalRequests.queryId == null, "accepted reply was not consumed");
        ClientTacticalPlan.cancel();
        TacticalRequests.applyOptions(reply, false);
        assertTrue(ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.IDLE, "duplicate reply revived canceled targeting");
        ClientTacticalPlan.suspendSelection();
        assertTrue(TacticalSelection.hasSelection() && ClientTacticalPlan.selectedSlot(3), "item-only choice will not refresh next turn");
        assertTrue(ClientTacticalPlan.abilities().isEmpty(), "turn boundary retained confirmed authority");

        ClientTacticalPlan.phase = ClientTacticalPlan.Phase.CONTEXT_MENU;
        TacticalRequests.beginQuery(actor, 8, false);
        var rejected = options(java.util.List.of(), "selected item changed; select it again", false);
        TacticalRequests.applyOptions(rejected, false);
        assertTrue(ClientTacticalPlan.phase() == ClientTacticalPlan.Phase.CONTEXT_MENU, "rejected discovery closed the menu");
        assertTrue(ClientTacticalPlan.contextStatus().equals(rejected.reason()), "menu lost discovery rejection evidence");
        assertTrue(ClientTacticalPlan.abilities().isEmpty() && ClientTacticalPlan.offers().isEmpty(), "rejection retained executable choices");
        ClientTacticalPlan.cancel();
        TacticalRequests.beginQuery(actor, 8, false);
        ClientTacticalPlan.arming = true;
        ClientTacticalPlan.phase = ClientTacticalPlan.Phase.TARGETING;
        var replacement = options(java.util.List.of(melee), "", true);
        TacticalRequests.applyOptions(rejected, false);
        assertTrue(ClientTacticalPlan.arming, "late rejected reply overwrote a new selection");
        TacticalRequests.applyOptions(replacement, false);
        assertTrue(ClientTacticalPlan.abilities().contains(melee), "new explicit selection failed to recover the row");
        assertTrue(TacticalTurn.observeTurn(actor, 9), "actual turn change was ignored");
        ClientTacticalPlan.reset();
    }

    private static ActionProtocol.Options options(
            java.util.List<ActionProtocol.Ability> abilities, String reason, boolean confirmed) {
        return new ActionProtocol.Options(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
            TacticalRequests.queryId, 1, java.util.List.of(), reason, ClientTacticalPlan.revision,
            confirmed ? new ActionIntent.ItemReference(3, "test-item") : null,
            "dndturn:melee", abilities, "测试武器", java.util.UUID.randomUUID(),
            confirmed ? cc.sighs.dndturn.domain.encounter.operation.ActionFailure.Details.NONE
                    : cc.sighs.dndturn.domain.encounter.operation.ActionFailure.Details.REJECTED);
    }

    private static ActionProtocol.Ability attackAbility(String id) {
        return new ActionProtocol.Ability(id, "攻击",
            ActionIntent.Capability.ATTACK,
            java.util.Set.of(ActionIntent.TargetKind.ENTITY), 1, null);
    }
}

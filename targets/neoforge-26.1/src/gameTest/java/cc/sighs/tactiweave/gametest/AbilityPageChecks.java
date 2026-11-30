package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.domain.ability.*;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.actor.ActorPersistentState;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.EncounterRuntime;
import java.util.*;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

public final class AbilityPageChecks {
    private static final String PREFIX = "test:page/";
    static void register() {
        for (int i = 0; i < 65; i++) {
            String id = PREFIX + i;
            var definition = new AbilityDefinition(id, 1, id, ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.MANUAL, ActionCost.FREE,
                RuleFacts.AVAILABILITY, id, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION, AbilityDefinition.Learning.IMMEDIATE);
            var fixture = new MinecraftAbilityAdapter(definition) {
                public boolean supportsPersistentSource() { return true; }
                public boolean discoversNativeSources() { return false; }
                public GrantEvidence source(LiveActorContext a, ActionIntent.Hand hand) { return null; }
                public String unavailable(LiveActorContext a, ActionIntent i, StateView s) { return null; }
                public boolean canExecute(LiveActorContext a, ActionIntent i, Vec3 feet) { return true; }
                public void start(ActionExecutionCoordinator c, LiveActorContext a, ActionExecutionCoordinator.Execution e) { throw new AssertionError("query executed fixture"); }
                public void tick(ActionExecutionCoordinator c, LiveActorContext a, ActionExecutionCoordinator.Execution e) { throw new AssertionError("query executed fixture"); }
            };
            AbilityExecutors.register(definition, fixture, fixture);
        }
    }
    public static void verify(GameTestHelper h, EncounterRuntime runtime, UUID encounter, ServerPlayer player, ActionIntent.Target self) {
        var actors = runtime.actorStates();
        long revision = actors.state(player.getUUID()).revision();
        var grants = new ArrayList<ActorStates.Change>();
        for (int i = 0; i < 65; i++) grants.add(new ActorStates.Learn(new ActorPersistentState.Learned(UUID.randomUUID(),
            PREFIX + i, 1, "test:page_source", false, revision + 1)));
        actors.command(actors.context(player), new ActorStates.Command(UUID.randomUUID(), player.getUUID(), revision, grants));
        ActionProtocol.Page page = null;
        var seen = new HashSet<String>();
        for (int i = 0; i < 12; i++) {
            var query = new ActionProtocol.Query(runtime.generation(), encounter, UUID.randomUUID(), self, ActionIntent.Hand.MAIN_HAND,
                player.getInventory().getSelectedSlot(), System.nanoTime(), null, page, null);
            var reply = runtime.actions().discover(player, query);
            h.assertTrue(reply.page() != null && reply.abilities().size() <= ActionProtocol.PAGE_SIZE, "invalid discovery page: " + reply.reason());
            for (var binding : reply.abilities()) if (binding.id().startsWith(PREFIX))
                h.assertTrue(seen.add(binding.id()), "grant repeated across pages");
            if (!reply.more()) break;
            page = new ActionProtocol.Page(reply.page().offset() + ActionProtocol.PAGE_SIZE, reply.version(), reply.page().actorVersion());
        }
        h.assertTrue(seen.size() == 65, "page traversal omitted grants");
    }
}

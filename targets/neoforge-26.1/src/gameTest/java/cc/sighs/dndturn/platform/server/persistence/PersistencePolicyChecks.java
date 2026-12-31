package cc.sighs.dndturn.platform.server.persistence;

import cc.sighs.dndturn.domain.actor.ActorActivations;
import cc.sighs.dndturn.domain.actor.ActorPersistentState;
import cc.sighs.dndturn.domain.actor.ActorRuntimeState;
import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.effect.EffectDefinition;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTestHelper;

/** Current-only format policy; rejection must not rewrite the original value body. */
public final class PersistencePolicyChecks {
    private PersistencePolicyChecks() {}
    public static void verify(GameTestHelper helper, CombatSavedData current) {
        verifyActor(helper);
        verifyArchive(helper);
        String original = current.json();
        helper.assertTrue(PersistenceTestAccess.saved(original).envelope().equals(current.envelope()), "current format changed on read");
        var decorated = JsonParser.parseString(original).getAsJsonObject();
        helper.assertTrue(!decorated.has("schemaVersion") && !decorated.getAsJsonObject("rules").has("schemaVersion"),
            "format version still written");
        decorated.addProperty("schemaVersion", 999);
        decorated.getAsJsonObject("rules").addProperty("schemaVersion", -1);
        var obsolete = PersistenceTestAccess.saved(decorated.toString());
        boolean obsoleteRejected = false;
        try { obsolete.envelope(); } catch (IllegalArgumentException expected) { obsoleteRejected = true; }
        helper.assertTrue(obsoleteRejected && obsolete.json().equals(decorated.toString()),
            "unexpected checkpoint fields accepted or original rewritten");
        for (String field : new String[] {"rules", "cumulativeServerTicks", "abilities"}) {
            var root = JsonParser.parseString(original).getAsJsonObject();
            root.remove(field);
            String unsupported = root.toString();
            var data = PersistenceTestAccess.saved(unsupported);
            boolean rejected = false;
            try { data.envelope(); } catch (IllegalArgumentException expected) { rejected = true; }
            helper.assertTrue(rejected && unsupported.equals(data.json()), "missing field accepted or raw evidence rewritten");
        }
        for (String field : new String[] {"discoveryHorizontal", "discoveryVertical", "escapeDistance", "tacticalKnockbackEnabled"}) {
            var root = JsonParser.parseString(original).getAsJsonObject();
            var settings = JsonParser.parseString("{\"discoveryHorizontal\":16,\"discoveryVertical\":8,"
                + "\"regionRadius\":35,\"maxSampledChunks\":64,\"maxAnchors\":64,"
                + "\"tacticalKnockbackEnabled\":false,\"escapeDistance\":16}").getAsJsonObject();
            settings.remove(field);
            root.getAsJsonObject("capturedSettings").add("00000000-0000-0000-0000-000000000001", settings);
            String unsupported = root.toString();
            var data = PersistenceTestAccess.saved(unsupported);
            boolean rejected = false;
            try { data.envelope(); }
            catch (IllegalArgumentException expected) {
                rejected = expected.getMessage().contains(field);
            }
            helper.assertTrue(rejected && unsupported.equals(data.json()),
                "missing captured setting silently defaulted or raw evidence rewritten: " + field);
        }
    }
    private static void verifyActor(GameTestHelper helper) {
        var current = new ActorSavedData();
        current.update(new ActorStates());
        helper.assertTrue(new ActorSavedData(current.json()).restore().snapshot().isEmpty(),
            "current actor checkpoint failed roundtrip");
        for (String field : new String[] {"actors", "receipts", "faults", "deliveries", "invocations", "simulationArchive"}) {
            var root = JsonParser.parseString(current.json()).getAsJsonObject();
            root.remove(field);
            String raw = root.toString();
            var missing = new ActorSavedData(raw);
            boolean rejected = false;
            try { missing.restore(); } catch (IllegalArgumentException expected) { rejected = true; }
            helper.assertTrue(rejected && missing.json().equals(raw), "actor field defaulted or original rewritten: " + field);
        }
        var root = JsonParser.parseString(current.json()).getAsJsonObject();
        root.add("capacityRecoveries", new com.google.gson.JsonObject());
        var obsolete = new ActorSavedData(root.toString());
        boolean rejected = false;
        try { obsolete.restore(); } catch (IllegalArgumentException expected) { rejected = true; }
        helper.assertTrue(rejected && obsolete.json().equals(root.toString()), "obsolete actor repair metadata accepted");
    }

    private static void verifyArchive(GameTestHelper h) {
        UUID actor = UUID.randomUUID(); var owner = new ActorStates();
        owner.restore(Map.of(actor, new ActorStates.State(1, ActorPersistentState.empty(), ActorRuntimeState.empty(),
                Map.of(EffectDefinition.Clock.SIMULATION_STEP,16384L))), List.of());
        var events = new ArrayList<ActorStates.ReactionDelivery>();
        for (int n=1;n<=16384;n++) {
            UUID id = UUID.nameUUIDFromBytes((actor + ":SIMULATION_STEP:" + n).getBytes(StandardCharsets.UTF_8));
            events.add(new ActorStates.ReactionDelivery(id,actor,List.of(new ActorActivations.Event(id,null,actor,null,null,
                    EffectDefinition.Clock.SIMULATION_STEP,n)),ActorStates.DeliveryStatus.COMPLETED));
        }
        owner.restoreDeliveries(events); owner.fault(actor,"ACTIVATION_FAILED:IllegalStateException");
        var data = new ActorSavedData(); data.update(owner); var restored = data.restore();
        h.assertTrue(restored.compactSimulationHistory()==16384,"completed clock history not compacted");
        data.update(restored); restored = data.restore();
        var first = events.getFirst();
        h.assertTrue(restored.registerReactions(first.root(),actor,first.events()).status()==ActorStates.DeliveryStatus.COMPLETED,
                "archived event replayed after codec roundtrip");
        h.assertTrue("ACTIVATION_FAILED:IllegalStateException".equals(restored.faultReason(actor)),"compaction cleared fault");
    }
}

package cc.sighs.tactiweave.platform.server.persistence;

import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTestHelper;

/** Current-only format policy; rejection must not rewrite the original value body. */
public final class PersistencePolicyChecks {
    private PersistencePolicyChecks() {}
    public static void verify(GameTestHelper helper, CombatSavedData current) {
        verifyActor(helper);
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
    public static void verifyObservation(GameTestHelper helper, ActorSavedData current,
                                         cc.sighs.tactiweave.domain.encounter.operation.TriggeredExecutionRecord expected) {
        var live = PersistenceTestAccess.live(helper.getLevel().getServer());
        var directory = PersistenceTestAccess.directory(helper);
        var copy = new ActorRecordStore(directory);
        try {
            var source = new ActorRecordStore(live);
            for (var actor : source.discover()) copy.commit(actor, source.read(actor));
            var actual = new ActorSavedData(current.json()).restore(directory).invocation(expected.operation()).observation();
            helper.assertTrue(!actual.details().isEmpty() && actual.equals(expected.observation()), "native observation changed on recovery");
            for (var actor : copy.discover()) {
                var sections = copy.read(actor);
                for (var section : sections.entrySet()) {
                    if (!section.getValue().has("invocations")) continue;
                    for (var item : section.getValue().getAsJsonArray("invocations")) {
                        var invocation = item.getAsJsonObject();
                        if (!invocation.get("operation").getAsString().equals(expected.operation().toString())) continue;
                        var detail = invocation.getAsJsonObject("observation").getAsJsonArray("details").get(0).getAsJsonObject();
                        detail.addProperty("version", 1);
                        copy.commit(actor, java.util.Map.of(section.getKey(), section.getValue()));
                        var saved = new ActorSavedData(current.json());
                        saved.restore(directory);
                        helper.assertTrue(saved.unavailable(actor) != null && copy.read(actor).equals(sections),
                                "invalid observation accepted or rewritten");
                        return;
                    }
                }
            }
            helper.fail("checkpoint lacks expected invocation");
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    private static void verifyActor(GameTestHelper helper) {
        var directory = PersistenceTestAccess.directory(helper);
        var current = new ActorSavedData("{\"actors\":[]}");
        helper.assertTrue(new ActorSavedData(current.json()).restore(directory).snapshot().isEmpty(),
            "current actor checkpoint failed roundtrip");
        for (String field : new String[] {"actors"}) {
            var root = JsonParser.parseString(current.json()).getAsJsonObject();
            root.remove(field);
            String raw = root.toString();
            var missing = new ActorSavedData(raw);
            boolean rejected = false;
            try { missing.restore(directory); } catch (IllegalArgumentException expected) { rejected = true; }
            helper.assertTrue(rejected && missing.json().equals(raw), "actor field defaulted or original rewritten: " + field);
        }
        var root = JsonParser.parseString(current.json()).getAsJsonObject();
        root.add("capacityRecoveries", new com.google.gson.JsonObject());
        var obsolete = new ActorSavedData(root.toString());
        boolean rejected = false;
        try { obsolete.restore(directory); } catch (IllegalArgumentException expected) { rejected = true; }
        helper.assertTrue(rejected && obsolete.json().equals(root.toString()), "obsolete actor repair metadata accepted");
    }

}

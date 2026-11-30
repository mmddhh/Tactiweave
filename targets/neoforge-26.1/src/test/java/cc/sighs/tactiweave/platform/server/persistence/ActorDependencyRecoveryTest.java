package cc.sighs.tactiweave.platform.server.persistence;

import cc.sighs.tactiweave.domain.actor.ActorPersistentState;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActorDependencyRecoveryTest {
    @Test void preservesMissingGrantAndSharedCauseWhenIndependentActorChanges() {
        var owner = new ActorStates();
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var independent = UUID.randomUUID();
        var cause = UUID.randomUUID();
        var learned = new ActorPersistentState.Learned(UUID.randomUUID(), "missing:spell", 1, "missing:list", true, 1);
        owner.apply(new ActorStates.Command(UUID.randomUUID(), a, 0, List.of(new ActorStates.Learn(learned)), cause));
        owner.apply(new ActorStates.Command(UUID.randomUUID(), b, 0, List.of(), cause));
        owner.apply(new ActorStates.Command(UUID.randomUUID(), independent, 0, List.of()));
        var saved = new ActorSavedData();
        saved.update(owner);
        var original = JsonParser.parseString(saved.json()).getAsJsonObject().getAsJsonObject("actors");
        var restored = saved.restore();
        assertTrue(saved.unavailable(a).contains("missing:spell"));
        assertEquals(saved.unavailable(a), saved.unavailable(b));
        assertNull(saved.unavailable(independent));
        restored.apply(new ActorStates.Command(UUID.randomUUID(), independent, 1, List.of()));
        saved.update(restored);
        var persisted = JsonParser.parseString(saved.json()).getAsJsonObject().getAsJsonObject("actors");
        assertEquals(original.get(a.toString()), persisted.get(a.toString()));
        assertEquals(original.get(b.toString()), persisted.get(b.toString()));
        assertEquals(2, new ActorSavedData(saved.json()).restore().state(independent).revision());
    }
}

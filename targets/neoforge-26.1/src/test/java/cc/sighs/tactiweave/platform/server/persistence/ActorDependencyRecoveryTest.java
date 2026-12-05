package cc.sighs.tactiweave.platform.server.persistence;

import cc.sighs.tactiweave.domain.actor.ActorPersistentState;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActorDependencyRecoveryTest {
    @Test void preservesMissingGrantAndSharedCauseWhenIndependentActorChanges(@TempDir Path directory) throws Exception {
        var saved = new ActorSavedData();
        var owner = saved.restore(directory);
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var independent = UUID.randomUUID();
        var cause = UUID.randomUUID();
        var learned = new ActorPersistentState.Learned(UUID.randomUUID(), "missing:spell", "missing:list", true, 1);
        owner.apply(new ActorStates.Command(UUID.randomUUID(), a, 0, List.of(new ActorStates.Learn(learned)), cause));
        owner.apply(new ActorStates.Command(UUID.randomUUID(), b, 0, List.of(), cause));
        owner.apply(new ActorStates.Command(UUID.randomUUID(), independent, 0, List.of()));
        saved.update(owner);
        var records = new ActorRecordStore(directory);
        var originalA = records.read(a);
        var originalB = records.read(b);
        var restored = saved.restore(directory);
        assertTrue(saved.unavailable(a).contains("missing:spell"));
        assertEquals(saved.unavailable(a), saved.unavailable(b));
        assertNull(saved.unavailable(independent));
        restored.apply(new ActorStates.Command(UUID.randomUUID(), independent, 1, List.of()));
        saved.update(restored);
        assertEquals(originalA, records.read(a));
        assertEquals(originalB, records.read(b));
        assertEquals(2, new ActorSavedData(saved.json()).restore(directory).state(independent).revision());
    }
}

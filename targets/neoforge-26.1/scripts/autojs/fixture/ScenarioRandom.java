package cc.sighs.dndturn.autojs;

import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime;
import java.util.Random;
import java.util.UUID;

/** Only loaded by the opt-in local server. Leave the production RNG and permission APIs private. */
public final class ScenarioRandom {
    private ScenarioRandom() {}

    public static void seed(EncounterRuntime runtime, UUID encounter, long seed) throws ReflectiveOperationException {
        var engine = EncounterRuntime.class.getDeclaredField("engine");
        engine.setAccessible(true);
        var initiative = EncounterAuthority.class.getDeclaredField("random");
        initiative.setAccessible(true);
        ((Random) initiative.get(engine.get(runtime))).setSeed(seed);
        if (encounter != null) {
            runtime.state(encounter);
            var damage = EncounterRuntime.class.getDeclaredField("damageResolution");
            damage.setAccessible(true);
            ((DamageResolution) damage.get(runtime)).seed(encounter, new Random(seed));
        }
    }
}

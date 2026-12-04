package cc.sighs.tactiweave.platform.server.effect.vanilla;

import cc.sighs.tactiweave.domain.encounter.time.RoundTime;
import net.minecraft.world.entity.LivingEntity;

public final class EffectClockTestAccess {
    private EffectClockTestAccess() {}

    public static void bind(LivingEntity actor, int ticks) {
        new EncounterEffectClock().bind(actor, new RoundTime(ticks));
    }
}

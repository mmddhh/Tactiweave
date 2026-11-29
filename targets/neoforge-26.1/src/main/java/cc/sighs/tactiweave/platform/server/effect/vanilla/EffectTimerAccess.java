package cc.sighs.tactiweave.platform.server.effect.vanilla;

import java.util.UUID;
import net.minecraft.world.effect.MobEffectInstance;

/** Native timer fields; no execution permission. */
public interface EffectTimerAccess {
    UUID tactiweave$timerInstance();
    MobEffectInstance tactiweave$hiddenEffect();
    void tactiweave$duration(int ticks);
    boolean tactiweave$promoteHidden();
    void tactiweave$suppressLifecycle(boolean value);
}

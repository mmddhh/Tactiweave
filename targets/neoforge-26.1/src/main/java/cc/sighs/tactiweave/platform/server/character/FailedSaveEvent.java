package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.Ability;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.bus.api.Event;

/** Posted once a paid action has rolled a failed save, before its damage is determined. */
public final class FailedSaveEvent extends Event {
    public final LivingEntity target;
    public final EncounterContent content;
    public final UUID operation;
    public final String source;
    public final Ability ability;
    public final int dc;
    private boolean resisted;

    FailedSaveEvent(LivingEntity target, EncounterContent content, UUID operation, String source, Ability ability, int dc) {
        this.target = target;
        this.content = content;
        this.operation = operation;
        this.source = source;
        this.ability = ability;
        this.dc = dc;
    }
    public boolean resisted() { return resisted; }
    public void resist() { resisted = true; }
}

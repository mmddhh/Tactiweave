package cc.sighs.tactiweave.platform.mixin.server.lifecycle;

import cc.sighs.tactiweave.platform.projection.PresentationIdentity;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Entity.class)
public abstract class PresentationIdentityMixin implements PresentationIdentity {
    @Unique private final UUID tactiweave$presentationInstance = UUID.randomUUID();
    @Override public UUID tactiweave$presentationInstance() { return tactiweave$presentationInstance; }
}

package cc.sighs.tactiweave.platform.mixin.client.ui;

import com.sighs.apricityui.render.Operation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Operation.class, remap = false)
public interface AuiPointerStateAccessor {
    @Accessor("mouseButtons") static void tactiweave$buttons(int buttons) { throw new AssertionError("mixin"); }
}

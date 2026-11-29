package cc.sighs.tactiweave.platform.mixin.client.ui;

import cc.sighs.tactiweave.platform.client.ui.TacticalOverlay;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatScreen.class)
public abstract class TacticalChatScreenMixin extends Screen {
    @Shadow protected EditBox input;
    @Shadow private CommandSuggestions commandSuggestions;

    protected TacticalChatScreenMixin(Component title) { super(title); }

    @Inject(method = "init", at = @At("HEAD"))
    private void tactiweave$chatHeight(CallbackInfo ci) {
        height = tactiweave$availableHeight();
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void tactiweave$refreshChatHeight(CallbackInfo ci) {
        int available = tactiweave$availableHeight();
        if (height == available) return;
        height = available;
        input.setY(height - 12);
        commandSuggestions.updateCommandInfo();
    }

    @Unique
    private int tactiweave$availableHeight() {
        return minecraft.getWindow().getGuiScaledHeight() - TacticalOverlay.chatBottomInset();
    }
}

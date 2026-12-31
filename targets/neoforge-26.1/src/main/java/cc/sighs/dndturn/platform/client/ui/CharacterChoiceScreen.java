package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.sighs.apricityui.screen.ApricityScreen;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public abstract class CharacterChoiceScreen extends ApricityScreen {
    private final CharacterProtocol.Page page;
    private UUID pending;

    CharacterChoiceScreen(String path, CharacterProtocol.Page page) {
        super(path);
        this.page = page;
    }

    final void submit(CharacterProtocol.Intent intent) {
        if (pending != null || Minecraft.getInstance().getConnection() == null) return;
        pending = UUID.randomUUID();
        ClientPacketDistributor.sendToServer(new CharacterProtocol.Submit(page, pending, intent));
    }

    public static void receiveReply(CharacterProtocol.Reply payload, IPayloadContext context) {
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            var game = Minecraft.getInstance();
            if (!(game.screen instanceof CharacterChoiceScreen current) || game.player == null
                    || !current.page.equals(payload.page()) || !payload.operationId().equals(current.pending)) return;
            current.pending = null;
            game.gui.setOverlayMessage(Component.literal(payload.result()), false);
            if (payload.result().equals("COMPLETED")) game.setScreen(null);
        });
    }
}

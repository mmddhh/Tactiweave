package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.screen.ApricityScreen;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public abstract class CharacterChoiceScreen extends ApricityScreen {
    private final CharacterProtocol.Page page;
    private UUID pending;
    private Document bound;
    private long refresh;

    CharacterChoiceScreen(String path, CharacterProtocol.Page page) {
        super(path);
        this.page = page;
    }

    abstract void bind(Document document);

    @Override
    public final void tick() {
        super.tick();
        var document = getLinkedDocument();
        if (document == null || !document.isActive() || bound == document && refresh == document.getRefreshGeneration()) return;
        bound = document;
        refresh = document.getRefreshGeneration();
        try (var ignored = Document.withContext(document)) {
            bind(document);
            if (pending != null) showResult("waiting");
        } catch (com.google.gson.JsonParseException | IllegalArgumentException | IllegalStateException failure) {
            com.mojang.logging.LogUtils.getLogger().warn("Unable to display character choices", failure);
            showResult("invalid");
        }
    }

    final void submit(CharacterProtocol.Intent intent) {
        if (pending != null || Minecraft.getInstance().screen != this || Minecraft.getInstance().getConnection() == null) return;
        pending = UUID.randomUUID();
        showResult("waiting");
        ClientPacketDistributor.sendToServer(new CharacterProtocol.Submit(page, pending, intent));
    }

    private void showResult(String key) {
        var document = getLinkedDocument();
        if (document == null) return;
        var result = document.getElementById("choice-result");
        if (result == null) return;
        OverlayUi.text(result, Component.translatable("screen.dndclasses.result." + key).getString());
        result.setAttribute("class", pending == null ? "choice-error" : "choice-waiting");
    }

    public static void receiveReply(CharacterProtocol.Reply payload, IPayloadContext context) {
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            var game = Minecraft.getInstance();
            if (!(game.screen instanceof CharacterChoiceScreen current) || game.player == null
                    || !current.page.equals(payload.page()) || !payload.operationId().equals(current.pending)) return;
            current.pending = null;
            switch (payload.result()) {
                case "COMPLETED" -> {
                    game.setScreen(null);
                    game.gui.setOverlayMessage(Component.translatable("screen.dndclasses.result.saved"), false);
                }
                case "INVALID_CHOICE" -> current.showResult("invalid");
                case "PARTIAL" -> current.showResult("partial");
                case "PLAYER_UNAVAILABLE" -> current.showResult("player");
                case "STALE_GENERATION", "STALE_SELECTION", "STALE_ACTOR", "STALE_CONTENT" -> current.showResult("stale");
                default -> current.showResult("failed");
            }
        });
    }
}

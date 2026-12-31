package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Ability Score Improvement page migrated from classes. */
public final class CharacterAsiScreen extends CharacterChoiceScreen {
    private static final String PAGE = "dndturn/asi.html";
    private final String json;

    public CharacterAsiScreen(CharacterProtocol.Page page, String json) {
        super(PAGE, page);
        this.json = json;
    }

    public static void receiveOpen(CharacterProtocol.AsiOpen payload, IPayloadContext context) {
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null && minecraft.level != null) {
                minecraft.setScreen(new CharacterAsiScreen(payload.page(), payload.json()));
            }
        });
    }

    @Override
    public void tick() {
        super.tick();
        Document document = getLinkedDocument();
        if (document == null) return;
        Element data = document.getElementById("choice-data");
        if (data != null && (data.getValue() == null || data.getValue().isBlank())) {
            data.setValue(json);
        }
        Element payload = document.getElementById("choice-payload");
        if (payload == null) return;
        String value = payload.getValue();
        if (value == null || value.isBlank()) return;
        payload.setValue("");
        if (Minecraft.getInstance().getConnection() != null) {
            var array = com.google.gson.JsonParser.parseString(value).getAsJsonObject().getAsJsonArray("abilities");
            submit(new CharacterProtocol.Improve(array.asList().stream()
                    .map(v -> cc.sighs.dndturn.domain.character.Ability.byId(v.getAsString())).toList()));
        }
    }
}

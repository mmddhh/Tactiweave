package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** The classes-owned creation page, kept as a normal AUI screen instead of a second overlay stack. */
public final class CharacterCreationScreen extends CharacterChoiceScreen {
    private static final String PAGE = "dndturn/class_creation.html";
    private static final String PAYLOAD = "class-payload";
    private static final String STATE = "page-state";

    public CharacterCreationScreen(CharacterProtocol.Page page) {
        super(PAGE, page);
    }

    public static void receiveOpen(CharacterProtocol.Open payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null || minecraft.level == null) return;
            minecraft.setScreen(new CharacterCreationScreen(payload.page()));
        });
    }

    @Override
    public void tick() {
        super.tick();
        Document document = getLinkedDocument();
        if (document == null) return;
        Element state = document.getElementById(STATE);
        if (state != null && (state.getValue() == null || !state.getValue().contains("\"mode\":\"create\""))) {
            state.setValue("{\"mode\":\"create\"}");
        }
        Element payload = document.getElementById(PAYLOAD);
        if (payload == null) return;
        String value = payload.getValue();
        if (value == null || value.isBlank()) return;
        payload.setValue("");
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null) return;
        var root = com.google.gson.JsonParser.parseString(value).getAsJsonObject();
        var abilities = root.getAsJsonObject("abilities");
        var scores = new cc.sighs.dndturn.domain.character.AbilityScores(abilities.get("str").getAsInt(),
                abilities.get("dex").getAsInt(), abilities.get("con").getAsInt(), abilities.get("int").getAsInt(),
                abilities.get("wis").getAsInt(), abilities.get("cha").getAsInt());
        var picks = root.getAsJsonArray("picks").asList().stream()
                .map(v -> cc.sighs.dndturn.domain.character.Ability.byId(v.getAsString())).toList();
        submit(new CharacterProtocol.Create(new cc.sighs.dndturn.domain.character.CharacterCreation.Choice(
                root.get("class").getAsString(), root.get("race").getAsString(), root.get("subrace").getAsString(),
                root.get("subclass").getAsString(), scores, picks, root.get("kit").getAsInt())));
    }
}

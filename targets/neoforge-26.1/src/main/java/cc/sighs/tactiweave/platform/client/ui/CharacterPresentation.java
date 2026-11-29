package cc.sighs.tactiweave.platform.client.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.Map;
import net.minecraft.client.Minecraft;

/** Local display metadata supplements the server's offered options when a character screen opens. */
final class CharacterPresentation {
    private CharacterPresentation() {}

    static String page(JsonObject state) {
        var packs = new JsonArray();
        var resources = Minecraft.getInstance().getResourceManager().listResources("tactiweave",
                id -> id.getPath().equals("tactiweave/character_display.json"));
        for (var entry : resources.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            try (var reader = entry.getValue().openAsReader()) {
                packs.add(JsonParser.parseReader(reader).getAsJsonObject());
            } catch (IOException | RuntimeException error) {
                LogUtils.getLogger().warn("Cannot read character presentation {}", entry.getKey(), error);
            }
        }
        var page = state.deepCopy();
        page.add("presentation", packs);
        return page.toString();
    }
}

package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.character.ContentSnapshot;
import com.mojang.logging.LogUtils;
import java.nio.file.Path;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

/** Current creator content. Reload creates a new immutable snapshot; encounters must pin it when they start. */
public final class CharacterContentService {
    private static final Logger LOGGER = LogUtils.getLogger();
    private ContentSnapshot current = ContentSnapshot.empty();
    private String lastFailure = "";
    private final Path root;

    public CharacterContentService(MinecraftServer server) {
        root = server.getWorldPath(LevelResource.ROOT).resolve("dndturn-content");
        try {
            current = CharacterContentLoader.load(root);
            lastFailure = "";
            LOGGER.info("DNDTurn character content loaded: {} classes, {} races, {} mobs (revision {})",
                current.classes().size(), current.races().size(), current.mobs().size(), current.revision());
        } catch (RuntimeException failure) {
            lastFailure = failure.getMessage();
            current = ContentSnapshot.empty();
            LOGGER.error("DNDTurn character content rejected; character creation disabled until fixed: {}", lastFailure, failure);
        }
    }

    /** Admin reload. A failed revision leaves the previous content active and reports the reason. */
    public ContentSnapshot reload() {
        if (root == null) throw new IllegalStateException("character content is not loaded");
        ContentSnapshot next = CharacterContentLoader.load(root);
        current = next;
        lastFailure = "";
        return next;
    }

    public ContentSnapshot current() { return current; }
    public String lastFailure() { return lastFailure; }
}

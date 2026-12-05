package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.RulesCatalog;
import com.mojang.logging.LogUtils;
import java.util.Map;
import java.lang.ref.WeakReference;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.server.level.ServerPlayer;
import java.util.WeakHashMap;
import java.nio.file.Path;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

/** Current creator content. Reload creates a new immutable snapshot; encounters must pin it when they start. */
public final class CharacterContentService {
    private static final Logger LOGGER = LogUtils.getLogger();
    private RulesCatalog current = RulesCatalog.empty();
    private String lastFailure = "";
    private final Path root;
    private final Map<ServerPlayer, WeakReference<BlockEntity>> stations =
        new WeakHashMap<>();

    void useStation(ServerPlayer player, BlockEntity station) {
        stations.put(player, new WeakReference<>(station));
    }

    public boolean canUseStation(ServerPlayer player) {
        var reference = stations.get(player);
        var station = reference == null ? null : reference.get();
        return station != null && !station.isRemoved() && station.getLevel() == player.level()
            && player.isAlive() && !player.isSpectator() && player.isWithinBlockInteractionRange(station.getBlockPos(), 0);
    }

    public CharacterContentService(MinecraftServer server) {
        root = server.getWorldPath(LevelResource.ROOT).resolve("dndturn-content");
        try {
            current = CharacterContentLoader.load(root);
            lastFailure = "";
            LOGGER.info("Tactiweave character content loaded: {} classes, {} races, {} mobs (revision {})",
                current.classes().size(), current.races().size(), current.mobs().size(), current.revision());
        } catch (RuntimeException failure) {
            lastFailure = failure.getMessage();
            current = RulesCatalog.empty();
            LOGGER.error("Tactiweave character content rejected; character creation disabled until fixed: {}", lastFailure, failure);
        }
    }

    /** Admin reload. A failed revision leaves the previous content active and reports the reason. */
    public RulesCatalog reload() {
        RulesCatalog next = CharacterContentLoader.load(root);
        current = next;
        lastFailure = "";
        return next;
    }

    public RulesCatalog current() { return current; }
    public String lastFailure() { return lastFailure; }
}

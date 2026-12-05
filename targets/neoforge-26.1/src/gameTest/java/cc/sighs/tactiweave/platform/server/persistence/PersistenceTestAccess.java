package cc.sighs.tactiweave.platform.server.persistence;

public final class PersistenceTestAccess {
    public static java.nio.file.Path directory(net.minecraft.gametest.framework.GameTestHelper helper) {
        var world = helper.getLevel().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
        try { return java.nio.file.Files.createTempDirectory(world, "actor-test-"); }
        catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }
    public static java.nio.file.Path live(net.minecraft.server.MinecraftServer server) {
        return server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("data/dndturn/actors");
    }
    private PersistenceTestAccess() {}
    public static CombatSavedData saved() { return new CombatSavedData(); }
    public static CombatSavedData saved(String json) { return new CombatSavedData(json); }
}

package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.platform.network.EncounterProtocol;
import cc.sighs.dndturn.platform.projection.PresentationState;
import cc.sighs.dndturn.platform.server.damage.MeleeAdapters;
import java.nio.file.Files;
import java.util.Set;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;

public final class RoundTimeChecks {
    public static void run(GameTestHelper helper) {
        try {
            var directory = Files.createTempDirectory("dndturn-round-config-");
            var file = directory.resolve("world.properties");
            try {
                var first = ServerCombatConfig.load(file);
                helper.assertTrue(first.roundTicks() == 30 && first.regionRadius() == 35, "incorrect defaults");
                Files.writeString(file, Files.readString(file).replace("roundTicks=30", "roundTicks=17"));
                helper.assertTrue(ServerCombatConfig.load(file).roundTicks() == 17, "nondefault time ignored");
                Files.writeString(file, Files.readString(file).replace("roundTicks=17", "roundTicks=0"));
                var invalid = Files.readString(file);
                try { ServerCombatConfig.load(file); helper.fail("invalid round length accepted"); }
                catch (IllegalArgumentException expected) {
                    helper.assertTrue(Files.readString(file).equals(invalid), "invalid config changed");
                }
                Files.writeString(file, "roundTicks=17\n");
                var before = Files.readString(file);
                boolean rejected = false;
                try { ServerCombatConfig.load(file); } catch (IllegalArgumentException expected) { rejected = true; }
                helper.assertTrue(rejected && Files.readString(file).equals(before), "invalid config was overwritten");
            } finally { Files.deleteIfExists(file); Files.deleteIfExists(directory); }
            var registry = new MeleeAdapters();
            var zombie = EntityType.ZOMBIE.create(helper.getLevel(), EntitySpawnReason.COMMAND);
            var base = new MeleeAdapters.Attacker("test:base", 1, e -> true);
            var specific = new MeleeAdapters.Attacker("test:specific", 1, e -> true, e -> 7, 10, Set.of("test:base"));
            registry.register(specific); registry.register(base); registry.freeze();
            helper.assertTrue(registry.attacker(zombie) == specific, "explicit coverage depends on registration order");
            var ambiguous = new MeleeAdapters();
            ambiguous.register(base); ambiguous.register(new MeleeAdapters.Attacker("test:other", 1, e -> true));
            boolean rejected = false;
            try { ambiguous.attacker(zombie); } catch (IllegalStateException expected) { rejected = true; }
            helper.assertTrue(rejected, "equal priority ambiguity accepted");
            var facts = new PresentationState.Facts(null, java.util.UUID.randomUUID(), "CANDIDATE", true,
                PresentationState.Use.STOPPED, 30);
            var packet = new EncounterProtocol.EntitySimulation(java.util.UUID.randomUUID(), 1, java.util.UUID.randomUUID(), 1,
                java.util.UUID.randomUUID(), "minecraft:overworld", true, facts, null);
            var buffer = io.netty.buffer.Unpooled.buffer();
            try {
                EncounterProtocol.EntitySimulation.STREAM_CODEC.encode(buffer, packet);
                helper.assertTrue(EncounterProtocol.EntitySimulation.STREAM_CODEC.decode(buffer).equals(packet), "committed phase evidence wire mismatch");
            } finally { buffer.release(); }
            helper.succeed();
        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }
}

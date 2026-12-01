package cc.sighs.tactiweave.gametest;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server players connected through an embedded GameTest channel. */
public final class TestPlayers {
    private TestPlayers() {}
    public static ServerPlayer creative(GameTestHelper helper) {
        return create(helper, UUID.randomUUID(), GameType.CREATIVE);
    }

    public static ServerPlayer survival(GameTestHelper helper) {
        return survival(helper, UUID.randomUUID());
    }
    public static ServerPlayer survival(GameTestHelper helper, UUID actor) {
        return create(helper, actor, GameType.SURVIVAL);
    }

    private static ServerPlayer create(GameTestHelper helper, UUID actor, GameType mode) {
        var level = helper.getLevel();
        String name = mode == GameType.CREATIVE ? "test-mock-player" : "tactical-test";
        var cookie = CommonListenerCookie.createInitial(new GameProfile(actor, name), false);
        // NeoForge recognizes GameTest players by their subclass during configuration sync.
        var player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation()) {
            // The creative fixture historically reports creative mode with normal player abilities.
            @Override public GameType gameMode() {
                return mode == GameType.CREATIVE ? GameType.CREATIVE : super.gameMode();
            }
        };
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        NetworkRegistry.configureMockConnection(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        if (mode == GameType.SURVIVAL) {
            player.setGameMode(mode);
            player.connection.markClientLoaded();
        }
        return player;
    }
}

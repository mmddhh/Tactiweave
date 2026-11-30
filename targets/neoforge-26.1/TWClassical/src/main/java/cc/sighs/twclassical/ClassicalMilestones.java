package cc.sighs.twclassical;

import cc.sighs.tactiweave.platform.server.character.PlayerCharacterService;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

final class ClassicalMilestones {
    private record Milestone(String advancement, int experience) {}
    private static final List<Milestone> MILESTONES = List.of(
        new Milestone("adventure/kill_a_mob", 300), new Milestone("story/mine_diamond", 600),
        new Milestone("story/enter_the_nether", 1800), new Milestone("story/enter_the_end", 3800));

    static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("tactiweave").then(Commands.literal("milestones")
            .executes(c -> claim(c.getSource().getPlayerOrException()))));
    }

    private static int claim(ServerPlayer player) {
        var server = player.level().getServer();
        var runtime = ServerRuntime.encounters(server);
        var actors = runtime.actorStates();
        if (runtime.isMember(player.getUUID()) || actors.unavailable(player.getUUID()) != null
                || !actors.state(player.getUUID()).persistent().character().created() || player.isDeadOrDying()) {
            player.sendSystemMessage(Component.translatable("milestones.twclassical.unavailable"));
            return 0;
        }
        var character = actors.state(player.getUUID()).persistent().character();
        var definition = ServerRuntime.content(server).current().classes().get(character.progression().classId());
        if (definition == null || !ClassicalDefaults.POLICY.equals(definition.policy())) {
            player.sendSystemMessage(Component.translatable("milestones.twclassical.unavailable"));
            return 0;
        }
        int total = 0;
        for (var milestone : MILESTONES) {
            var advancement = server.getAdvancements().get(Identifier.withDefaultNamespace(milestone.advancement()));
            if (advancement == null || !player.getAdvancements().getOrStartProgress(advancement).isDone()) continue;
            var key = player.getUUID() + "/twclassical:milestone/" + milestone.advancement();
            var operation = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
            boolean alreadyClaimed = actors.receipt(operation) != null;
            PlayerCharacterService.awardExperience(player, operation, milestone.experience());
            if (!alreadyClaimed) total += milestone.experience();
        }
        player.sendSystemMessage(Component.translatable("milestones.twclassical.claimed", total));
        return total;
    }
}

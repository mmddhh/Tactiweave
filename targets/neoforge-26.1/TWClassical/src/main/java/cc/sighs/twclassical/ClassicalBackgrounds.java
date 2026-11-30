package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.character.CharacterState;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

final class ClassicalBackgrounds {
    record Skill(String id, Ability ability) {}
    static final Map<String, Skill> BACKGROUNDS = Map.of("acolyte", new Skill("religion", Ability.INT),
        "soldier", new Skill("athletics", Ability.STR));
    static void commands(RegisterCommandsEvent event) {
        var background = Commands.literal("background");
        var check = Commands.literal("check");
        check.then(Commands.literal("stealth").executes(c -> roll(c.getSource().getPlayerOrException(), new Skill("stealth", Ability.DEX))));
        BACKGROUNDS.forEach((id, skill) -> {
            background.then(Commands.literal(id).executes(c -> choose(c.getSource().getPlayerOrException(), id)));
            check.then(Commands.literal(skill.id()).executes(c -> roll(c.getSource().getPlayerOrException(), skill)));
        });
        event.getDispatcher().register(Commands.literal("tactiweave").then(background).then(check));
    }
    private static int choose(ServerPlayer player, String background) {
        var server = player.level().getServer();
        var runtime = ServerRuntime.encounters(server);
        var actors = runtime.actorStates();
        if (actors.unavailable(player.getUUID()) != null) return 0;
        var current = actors.state(player.getUUID());
        var state = current.persistent().character();
        var definition = state.created() ? ServerRuntime.content(server).current().classes().get(state.progression().classId()) : null;
        if (runtime.isMember(player.getUUID()) || !player.isAlive() || definition == null
                || !ClassicalDefaults.POLICY.equals(definition.policy()) || state.extension() != null) {
            player.sendSystemMessage(Component.translatable("background.twclassical.unavailable"));
            return 0;
        }
        var extension = new CharacterState.Extension(ClassicalDefaults.POLICY, Map.of("background", background));
        actors.command(actors.context(player), new ActorStates.Command(UUID.randomUUID(), player.getUUID(), current.revision(),
            List.of(new ActorStates.Character(new CharacterState(state.progression(), state.abilities(), extension)))));
        player.sendSystemMessage(Component.translatable("background.twclassical.chosen", background, BACKGROUNDS.get(background).id()));
        return 1;
    }
    private static int roll(ServerPlayer player, Skill skill) {
        var runtime = ServerRuntime.encounters(player.level().getServer());
        var actors = runtime.actorStates();
        if (runtime.isMember(player.getUUID()) || actors.unavailable(player.getUUID()) != null) return 0;
        var state = actors.state(player.getUUID()).persistent().character();
        if (!state.created() || !player.isAlive() || state.extension() == null || !ClassicalDefaults.POLICY.equals(state.extension().policy())) {
            player.sendSystemMessage(Component.translatable("background.twclassical.required"));
            return 0;
        }
        boolean trained = skill.equals(BACKGROUNDS.get(state.extension().values().get("background")));
        int bonus = state.modifier(skill.ability()) + (trained ? state.proficiencyBonus() : 0);
        int die = 1 + player.getRandom().nextInt(20);
        if (skill.id().equals("stealth")) {
            var catalog = ServerRuntime.content(player.level().getServer()).current();
            var armor = cc.sighs.tactiweave.platform.server.character.PlayerArmorRules.wornArmor(player, catalog);
            if (armor != null && armor.stealth()) die = Math.min(die, 1 + player.getRandom().nextInt(20));
        }
        player.sendSystemMessage(Component.translatable("background.twclassical.check", skill.id(), die, bonus, die + bonus));
        return die + bonus;
    }
}

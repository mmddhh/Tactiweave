package cc.sighs.tactiweave.platform.bootstrap;

import cc.sighs.tactiweave.platform.server.character.CharacterResources;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class ResourceCommands {
    private ResourceCommands() {}
    static LiteralArgumentBuilder<CommandSourceStack> tree() {
        var root = Commands.literal("resources").executes(c -> run(c, account ->
                account.pools().entrySet().stream().map(e -> e.getKey() + " " + e.getValue().available()
                        + "/" + e.getValue().capacity()).collect(java.util.stream.Collectors.joining(", "))
                        + (account.reservations().isEmpty() ? "" : " | reservations " + account.reservations())));
        for (String action : List.of("reserve", "spend")) root.then(Commands.literal(action)
                .then(Commands.argument("costs", StringArgumentType.greedyString()).executes(c -> run(c, account -> {
                    var costs = new LinkedHashMap<String, Integer>();
                    for (String item : StringArgumentType.getString(c, "costs").trim().split("\\s+")) {
                        String[] parts = item.split("=", -1);
                        if (parts.length != 2 || costs.putIfAbsent(parts[0], Integer.parseInt(parts[1])) != null)
                            throw new IllegalArgumentException("expected distinct resource=amount entries");
                    }
                    var id = account.reserve(costs);
                    if (action.equals("reserve")) return "Reserved " + costs + " (" + id + ")";
                    account.settle(id, true);
                    return "Spent " + costs;
                }))));
        for (String action : List.of("confirm", "cancel")) root.then(Commands.literal(action)
                .then(Commands.argument("id", UuidArgument.uuid()).executes(c -> run(c, account -> {
                    account.settle(UuidArgument.getUuid(c, "id"), action.equals("confirm"));
                    return "Reservation " + action;
                }))));
        return root;
    }
    private static int run(CommandContext<CommandSourceStack> c,
                           java.util.function.Function<CharacterResources, String> command) throws CommandSyntaxException {
        ServerPlayer player = c.getSource().getPlayerOrException();
        try {
            String message = command.apply(new CharacterResources(player));
            c.getSource().sendSuccess(() -> Component.literal(message), false);
            return 1;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            c.getSource().sendFailure(Component.literal(failure.getMessage()));
            return 0;
        }
    }
}

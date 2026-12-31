package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.character.CharacterState;
import cc.sighs.dndturn.domain.character.CharacterState.Delivery;
import cc.sighs.dndturn.domain.character.CharacterState.Equipment;
import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.domain.character.CharacterCreation.Choice;
import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Server-owned starting choices. Only identifiers and ordered ability picks cross the wire. */
final class CharacterEquipment {
    private record Catalogue(Map<String, List<List<String>>> kits,
                             Map<String, Map<String, List<Integer>>> races) {}
    private static final Catalogue CONTENT = load();
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("dndturn-character");

    private static Catalogue load() {
        try (var in = Objects.requireNonNull(CharacterEquipment.class.getResourceAsStream("/dndturn-content/creation.json"))) {
            return new Gson().fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), Catalogue.class);
        } catch (IOException error) {
            throw new IllegalStateException("cannot load character choices", error);
        }
    }

    static Choice commandChoice(String profession, String race, AbilityScores scores) {
        String key = profession.replaceFirst("^dndturn:", "");
        String ancestry = race.replaceFirst("^dndturn:", "");
        var options = CONTENT.races().get(ancestry);
        if (options == null) throw new IllegalArgumentException("unknown race");
        var base = options.entrySet().iterator().next();
        return new Choice(key, ancestry, base.getKey(), CharacterSubclass.initial(key), scores,
                List.of(Ability.values()).subList(0, base.getValue().size()), 0);
    }

    static List<Integer> bonuses(Choice choice) {
        CharacterSubclass.validateInitial(choice.classId(), choice.subclass());
        var bonuses = CONTENT.races().getOrDefault(choice.raceId(), Map.of()).get(choice.subrace());
        if (bonuses == null) throw new IllegalArgumentException("invalid subrace");
        return bonuses;
    }

    static List<ItemStack> prepare(Choice choice) {
        var kits = CONTENT.kits().get(choice.classId());
        if (kits == null || choice.kit() >= kits.size()) throw new IllegalArgumentException("invalid equipment kit");
        return kits.get(choice.kit()).stream().map(id -> {
            var item = BuiltInRegistries.ITEM.getOptional(Identifier.parse(id))
                    .orElseThrow(() -> new IllegalStateException("unregistered equipment " + id));
            int count = id.endsWith("_arrow") || id.endsWith("_bolt") ? 20 : 1;
            var stack = new ItemStack(item, count);
            if (item == Items.AIR || count > stack.getMaxStackSize()) throw new IllegalStateException("invalid equipment");
            return stack;
        }).toList();
    }

    static CharacterState.Creation reserve(UUID operation, int kit, List<ItemStack> stacks) {
        return new CharacterState.Creation(operation, kit, stacks.stream().map(stack -> new Equipment(
                BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), 0, 0, Delivery.UNKNOWN)).toList());
    }

    static void grant(ServerPlayer player, UUID operation, List<ItemStack> kit, List<Equipment> observations) {
        for (int i = 0; i < kit.size(); i++) {
            var stack = kit.get(i);
            var expected = observations.get(i);
            int count = expected.count();
            int inserted = 0, dropped = 0;
            Delivery result = Delivery.UNKNOWN;
            try {
                player.getInventory().add(stack);
                inserted = count - stack.getCount();
                if (stack.isEmpty()) result = Delivery.INVENTORY;
                else {
                    var drop = player.drop(stack, false);
                    if (drop == null || drop.isRemoved()) {
                        result = Delivery.REJECTED;
                        throw new IllegalStateException("equipment drop rejected");
                    }
                    dropped = drop.getItem().getCount();
                    if (dropped != count - inserted) throw new IllegalStateException("equipment drop changed");
                    result = Delivery.DROPPED_REMAINDER;
                }
            } finally {
                var receipt = new Equipment(expected.item(), count, inserted,
                        result == Delivery.DROPPED_REMAINDER ? dropped : 0, result);
                observations.set(i, receipt);
                LOGGER.info("character op={} slot={} observed={}", operation, i, receipt);
            }
        }
    }
}

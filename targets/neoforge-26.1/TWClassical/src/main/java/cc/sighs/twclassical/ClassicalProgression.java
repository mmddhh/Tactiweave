package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.character.ClassEconomy;
import java.util.*;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;

/** Single-class 2024 resource tables. A negative recovery amount restores the whole pool. */
final class ClassicalProgression {
    private ClassicalProgression() {}

    private static final String[] FULL_SLOTS = {
        "2","3","42","43","432","433","4331","4332","43331","43332",
        "433321","433321","4333211","4333211","43332111","43332111",
        "433321111","433331111","433332111","433332211"
    };
    private static final Set<String> FULL = Set.of("bard","cleric","druid","sorcerer","wizard");
    private static final Set<String> EXTRA = Set.of("barbarian","fighter","monk","paladin","ranger");
    static Map<String, ClassEconomy> classes() {
        var result = new LinkedHashMap<String, ClassEconomy>();
        for (String id : List.of("barbarian","bard","cleric","druid","fighter","monk","paladin","ranger","rogue","sorcerer","warlock","wizard")) {
            var pools = new LinkedHashMap<String, ClassEconomy.Pool>();
            add(pools, "hit_dice", l -> l, 0);
            if (FULL.contains(id) || id.equals("ranger") || id.equals("paladin")) {
                for (int rank = 1; rank <= 9; rank++) {
                    int slot = rank;
                    add(pools, "spell_slot_" + slot, l -> {
                        String row = FULL_SLOTS[(FULL.contains(id) ? l : (l + 1) / 2) - 1];
                        return slot > row.length() ? 0 : row.charAt(slot - 1) - '0';
                    }, 0);
                }
            }
            switch (id) {
                case "bard" -> pools.put("twclassical:bardic_inspiration", new ClassEconomy.Pool(curve(l -> 0),
                        -1, -1, cc.sighs.tactiweave.domain.character.Ability.CHA, 5));
                case "wizard" -> add(pools, "arcane_recovery", l -> 1, 0);
                case "rogue" -> add(pools, "stroke_of_luck", l -> l == 20 ? 1 : 0, -1);
                case "ranger" -> add(pools, "favored_enemy", l -> l < 5 ? 2 : l < 9 ? 3 : l < 13 ? 4 : l < 17 ? 5 : 6, 0);
                case "monk" -> add(pools, "focus", l -> l < 2 ? 0 : l, -1);
                case "barbarian" -> add(pools, "rage", l -> l < 3 ? 2 : l < 6 ? 3 : l < 12 ? 4 : l < 17 ? 5 : 6, 1);
                case "fighter" -> {
                    add(pools, "action_surge", l -> l < 2 ? 0 : l < 17 ? 1 : 2, -1);
                    add(pools, "second_wind", l -> l < 4 ? 2 : l < 10 ? 3 : 4, 1);
                    add(pools, "indomitable", l -> l < 9 ? 0 : l < 13 ? 1 : l < 17 ? 2 : 3, 0);
                }
                case "warlock" -> {
                    pools.put("twclassical:pact_slot", new ClassEconomy.Pool(
                            curve(l -> l < 2 ? 1 : l < 11 ? 2 : l < 17 ? 3 : 4),
                            -1, -1, null, 1, curve(l -> Math.min(5, (l + 1) / 2))));
                    for (int rank = 6; rank <= 9; rank++) {
                        int required = 2 * rank - 1;
                        add(pools, "mystic_arcanum_" + rank, l -> l < required ? 0 : 1, 0);
                    }
                }
                case "paladin" -> {
                    add(pools, "lay_on_hands", l -> l * 5, 0);
                    add(pools, "channel_divinity", l -> l < 3 ? 0 : l < 11 ? 2 : 3, 1);
                }
                case "cleric" -> add(pools, "channel_divinity", l -> l < 2 ? 0 : l < 6 ? 2 : l < 18 ? 3 : 4, 1);
                case "druid" -> add(pools, "wild_shape", l -> l < 2 ? 0 : l < 6 ? 2 : l < 17 ? 3 : 4, 1);
                case "sorcerer" -> {
                    add(pools, "sorcerous_restoration", l -> l < 5 ? 0 : 1, 0);
                    add(pools, "innate_sorcery", l -> 2, 0);
                    add(pools, "sorcery_points", l -> l < 2 ? 0 : l, 0);
                }
                default -> { }
            }
            result.put("dndturn:" + id, new ClassEconomy(curve(l -> !EXTRA.contains(id) || l < 5 ? 1
                    : id.equals("fighter") && l >= 11 ? (l >= 20 ? 4 : 3) : 2), pools));
        }
        return Map.copyOf(result);
    }
    private static void add(Map<String, ClassEconomy.Pool> pools, String name, IntUnaryOperator curve, int shortRest) {
        pools.put("twclassical:" + name, new ClassEconomy.Pool(curve(curve), shortRest, -1));
    }
    private static List<Integer> curve(IntUnaryOperator function) {
        return IntStream.rangeClosed(1, 20).map(function).boxed().toList();
    }
}

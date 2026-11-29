package cc.sighs.tactiweave.domain.actor;

import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.Map;
import java.util.UUID;

/** A reservation fixes every cost before any of them can be paid. Balances store expended units. */
public final class PoolCosts {
    private PoolCosts() {}

    public static Map<String, Integer> amounts(Map<String, Integer> input) {
        var result = Map.copyOf(input);
        if (result.isEmpty() || result.size() > 64) throw new IllegalArgumentException("resource cost count");
        result.forEach((key, value) -> {
            FactKey.requireId(key);
            if (value < 1 || value > 1000) throw new IllegalArgumentException("invalid resource amount");
        });
        return result;
    }

    static String spentKey(String key) { return "tactiweave:expended/" + key.replace(':', '/'); }

    public static int expended(Map<String, Double> balances, String key) {
        return balances.getOrDefault(spentKey(key), 0.0).intValue();
    }

    public static int available(Map<String, Double> balances, Map<UUID, Map<String, Integer>> holds, String key, int capacity) {
        int held = holds.values().stream().mapToInt(costs -> costs.getOrDefault(key, 0)).sum();
        return Math.max(0, capacity - held - expended(balances, key));
    }
}

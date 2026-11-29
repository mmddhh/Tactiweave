package cc.sighs.tactiweave.domain.character;

import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.List;
import java.util.Map;

/** Rules installed by the provider and captured with the catalog. */
public record ClassEconomy(List<Integer> attacks, Map<String, Pool> pools) {
    public record Pool(List<Integer> capacity, int shortRecovery, int longRecovery, Ability abilityModifier, int shortRestFrom, List<Integer> ranks) {
        public Pool(List<Integer> capacity, int shortRecovery, int longRecovery, Ability abilityModifier, int shortRestFrom) {
            this(capacity, shortRecovery, longRecovery, abilityModifier, shortRestFrom, List.of());
        }
        public Pool(List<Integer> capacity, int shortRecovery, int longRecovery) {
            this(capacity, shortRecovery, longRecovery, null, 1);
        }
        public Pool {
            capacity = List.copyOf(capacity);
            ranks = ranks == null ? List.of() : List.copyOf(ranks);
            if (!ranks.isEmpty() && (ranks.size() != 20 || ranks.stream().anyMatch(r -> r < 1 || r > 20)))
                throw new IllegalArgumentException("resource rank progression");
            if (shortRestFrom < 0 || shortRestFrom > 20 || capacity.size() != 20 || capacity.stream().anyMatch(n -> n < 0 || n > 1000)
                    || shortRecovery < -1 || longRecovery < -1) throw new IllegalArgumentException("resource progression");
        }
        public int at(int level, AbilityScores scores) {
            int base = capacity.get(level - 1);
            return abilityModifier == null ? base : Math.max(1, base + scores.modifier(abilityModifier));
        }
        public int recovery(boolean longRest, int level, int maximum) {
            if (!longRest && level < shortRestFrom) return 0;
            int amount = longRest ? longRecovery : shortRecovery;
            return amount == -1 ? maximum : Math.min(maximum, amount);
        }
    }
    public ClassEconomy {
        attacks = List.copyOf(attacks);
        pools = Map.copyOf(pools);
        if (attacks.size() != 20 || attacks.stream().anyMatch(n -> n < 1 || n > 64) || pools.size() > 64)
            throw new IllegalArgumentException("class action progression");
        pools.keySet().forEach(FactKey::requireId);
    }
}

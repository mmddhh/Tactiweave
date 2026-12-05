package cc.sighs.tactiweave.domain.mob;

import cc.sighs.tactiweave.domain.character.Ability;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Authoritative monster design values except HP/AC: those remain native Minecraft values
 * (1:1 max health and armor). Speed values are captured tick budgets, not feet.
 */
public record MobDefinition(String id, Map<Ability, Integer> abilities,
                            Map<Ability, Integer> saveBonuses,
                            Map<MovementMode, Integer> speedTicks,
                            Set<DamageType> resistances, Set<DamageType> immunities,
                            Set<DamageType> vulnerabilities, Set<String> conditionImmunities,
                            List<String> traits, List<MobAction> actions, List<Behavior> behaviors,
                            int multiattack, int rechargeMin, int legendaryResistance, Set<String> requiredPacks) {
    public MobDefinition(String id, Map<Ability, Integer> abilities, Map<Ability, Integer> saveBonuses,
            Map<MovementMode, Integer> speedTicks, Set<DamageType> resistances, Set<DamageType> immunities,
            Set<DamageType> vulnerabilities, Set<String> conditionImmunities, List<String> traits,
            List<MobAction> actions, List<Behavior> behaviors, int multiattack, int rechargeMin, int legendaryResistance) {
        this(id, abilities, saveBonuses, speedTicks, resistances, immunities, vulnerabilities, conditionImmunities,
            traits, actions, behaviors, multiattack, rechargeMin, legendaryResistance, Set.of());
    }
    public record Behavior(String id, Set<String> groups, Set<String> abilities) {
        public Behavior {
            cc.sighs.tactiweave.domain.fact.FactKey.requireId(id);
            groups = Set.copyOf(groups);
            abilities = Set.copyOf(abilities);
            groups.forEach(cc.sighs.tactiweave.domain.fact.FactKey::requireId);
            abilities.forEach(cc.sighs.tactiweave.domain.fact.FactKey::requireId);
            if (groups.size() > 64 || abilities.size() > 64) throw new IllegalArgumentException("behavior size");
        }
    }

    public static final int MAX_ACTIONS = 64;

    public MobDefinition {
        cc.sighs.tactiweave.domain.fact.FactKey.requireId(id);
        requiredPacks = Set.copyOf(requiredPacks);
        if (requiredPacks.size() > 512 || requiredPacks.stream().anyMatch(pack -> !pack.matches("[a-z][a-z0-9_]{1,63}")))
            throw new IllegalArgumentException("mob pack dependency");
        abilities = Map.copyOf(abilities);
        if (abilities.size() != Ability.values().length || abilities.values().stream().anyMatch(value -> value < 0 || value > 30))
            throw new IllegalArgumentException(id + " abilities");
        saveBonuses = Map.copyOf(saveBonuses);
        speedTicks = Map.copyOf(speedTicks);
        resistances = Set.copyOf(resistances);
        immunities = Set.copyOf(immunities);
        vulnerabilities = Set.copyOf(vulnerabilities);
        conditionImmunities = Set.copyOf(conditionImmunities);
        traits = List.copyOf(traits);
        actions = List.copyOf(actions);
        behaviors = List.copyOf(behaviors);
        if (behaviors.size() > 64 || behaviors.stream().map(Behavior::id).distinct().count() != behaviors.size()
                || behaviors.stream().mapToInt(b -> b.abilities().size()).sum() > 64)
            throw new IllegalArgumentException(id + " behaviors");
        if (multiattack < 0 || multiattack > 20
            || rechargeMin < 0 || rechargeMin > 6 || legendaryResistance < 0 || legendaryResistance > 10
            || traits.size() > 64)
            throw new IllegalArgumentException("mob definition bounds");
        if (actions.size() > MAX_ACTIONS) throw new IllegalArgumentException(id + " actions exceed " + MAX_ACTIONS);
        var ids = new java.util.HashSet<String>();
        for (var action : actions) if (!ids.add(action.id()))
            throw new IllegalArgumentException(id + " duplicate actions.id " + action.id());
        for (var entry : speedTicks.entrySet())
            if (entry.getValue() < 0 || entry.getValue() > 10_000)
                throw new IllegalArgumentException("mob speed ticks");
    }

    public MobDefinition forEntity(String entityId) {
        return new MobDefinition(entityId, abilities, saveBonuses, speedTicks, resistances, immunities,
                vulnerabilities, conditionImmunities, traits, actions, behaviors, multiattack, rechargeMin, legendaryResistance, requiredPacks);
    }

    public int modifier(Ability ability) {
        return Math.floorDiv(abilities.get(ability) - 10, 2);
    }

    public int speed(MovementMode mode) {
        return speedTicks.getOrDefault(mode, 0);
    }

}

package cc.sighs.tactiweave.domain.mob;

import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.character.AbilityScores;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Authoritative monster design values except HP/AC: those remain native Minecraft values
 * (1:1 max health and armor). Speed values are captured tick budgets, not feet.
 */
public record MobDefinition(String id, int version, AbilityScores abilities,
                            Map<Ability, Integer> saveBonuses,
                            Map<MovementMode, Integer> speedTicks,
                            Set<DamageType> resistances, Set<DamageType> immunities,
                            Set<DamageType> vulnerabilities, Set<String> conditionImmunities,
                            List<String> traits, List<MobAction> actions,
                            int multiattack, int rechargeMin, int legendaryResistance) {
    public MobDefinition {
        Objects.requireNonNull(id);
        Objects.requireNonNull(abilities);
        saveBonuses = Map.copyOf(saveBonuses);
        speedTicks = Map.copyOf(speedTicks);
        resistances = Set.copyOf(resistances);
        immunities = Set.copyOf(immunities);
        vulnerabilities = Set.copyOf(vulnerabilities);
        conditionImmunities = Set.copyOf(conditionImmunities);
        traits = List.copyOf(traits);
        actions = List.copyOf(actions);
        if (id.isBlank() || id.length() > 128 || version < 1 || multiattack < 0 || multiattack > 20
            || rechargeMin < 0 || rechargeMin > 6 || legendaryResistance < 0 || legendaryResistance > 10
            || traits.size() > 64 || actions.size() > 64)
            throw new IllegalArgumentException("mob definition bounds");
        for (var entry : speedTicks.entrySet())
            if (entry.getValue() < 0 || entry.getValue() > 10_000)
                throw new IllegalArgumentException("mob speed ticks");
    }

    public MobDefinition forEntity(String entityId) {
        return new MobDefinition(entityId, version, abilities, saveBonuses, speedTicks, resistances, immunities,
                vulnerabilities, conditionImmunities, traits, actions, multiattack, rechargeMin, legendaryResistance);
    }

    public int speed(MovementMode mode) {
        return speedTicks.getOrDefault(mode, 0);
    }

}

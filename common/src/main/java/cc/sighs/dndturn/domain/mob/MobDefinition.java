package cc.sighs.dndturn.domain.mob;

import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.character.AbilityScores;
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
                            Set<DamageType> vulnerabilities, Set<DamageType> nonmagicalResistances, Set<String> conditionImmunities,
                            List<String> traits, List<MobAction> actions,
                            Senses senses, Set<Trait> passives, int legendaryResistance) {
    public enum Trait { UNDEAD_FORTITUDE, PACK_TACTICS, STABILIZING_VENOM, GAZE_REQUIRED, MOUNT_ONLY, AQUATIC_ATTACK, NATIVE_MELEE,
        SPLIT, PHASING, FRIGHTFUL_PRESENCE, SPIKES, ELDER_SPIKES, REGENERATION, WATER_COLD, WATER_ACID,
        PROJECTILE_REACTION, ARROW_WARD_BELOW_HALF, SHELL, INFECTION, CHARGE, TUSKS, AVOID_WARPED_FUNGUS }
    public record Senses(int darkvision, int blindsight, int truesight, boolean blindOutside, boolean sound) {
        public Senses {
            if (darkvision < 0 || blindsight < 0 || truesight < 0 || darkvision > 128 || blindsight > 128 || truesight > 128)
                throw new IllegalArgumentException("sense range");
        }
    }
    public static final String CHARGE_USED = "dndturn:charge_used";
    public static final String LEGENDARY_USED = "dndturn:legendary_resistance_used";
    public static final String DAY_PROGRESS = "dndturn:tactical_day_rounds";
    public MobDefinition {
        Objects.requireNonNull(id);
        Objects.requireNonNull(abilities);
        saveBonuses = Map.copyOf(saveBonuses);
        speedTicks = Map.copyOf(speedTicks);
        resistances = Set.copyOf(resistances);
        immunities = Set.copyOf(immunities);
        nonmagicalResistances = Set.copyOf(nonmagicalResistances);
        vulnerabilities = Set.copyOf(vulnerabilities);
        conditionImmunities = Set.copyOf(conditionImmunities);
        Objects.requireNonNull(senses);
        passives = Set.copyOf(passives);
        traits = List.copyOf(traits);
        actions = List.copyOf(actions);
        if (id.isBlank() || id.length() > 128 || version < 1
            || legendaryResistance < 0 || legendaryResistance > 10
            || traits.size() > 64 || actions.size() > 64)
            throw new IllegalArgumentException("mob definition bounds");
        if (actions.stream().map(MobAction::id).distinct().count() != actions.size())
            throw new IllegalArgumentException("duplicate mob action");
        for (var entry : speedTicks.entrySet())
            if (entry.getValue() < 0 || entry.getValue() > 10_000)
                throw new IllegalArgumentException("mob speed ticks");
    }

    public int speed(MovementMode mode) {
        return speedTicks.getOrDefault(mode, 0);
    }

    /** Unknown third-party mobs still participate: 10s in every ability, 30-tick ground speed, 10 bludgeoning. */
    public static MobDefinition fallback(String entityId) {
        return new MobDefinition(entityId, 1,
            new AbilityScores(10, 10, 10, 10, 10, 10), Map.of(),
            Map.of(MovementMode.GROUND, 30), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(),
            List.of(), List.of(new MobAction("melee", MobAction.Kind.ATTACK, 5, 1, 0, 0,
                List.of(new DamageComponent(0, 0, 10, DamageType.BLUDGEONING)),
                null, 0, false, null, 0, 0, 0, null, 0, false, 0, MobAction.Shape.SINGLE, false, List.of(), MobAction.Activation.MAIN)),
            new Senses(0, 0, 0, false, false), Set.of(), 0);
    }
}

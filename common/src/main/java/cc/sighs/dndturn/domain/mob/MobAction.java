package cc.sighs.dndturn.domain.mob;

import cc.sighs.dndturn.domain.character.Ability;
import java.util.List;
import java.util.Objects;

/** Distances are in blocks. Each action has its own recharge resource. */
public record MobAction(String id, Kind kind, int attackBonus, double reach, double range, double longRange,
                        List<DamageComponent> damage, Ability saveAbility, int saveDc,
                        boolean halfOnSave, String condition, int durationRounds,
                        double radius, int rechargeMin, String summonId, int summonCount,
                        boolean magical, int saveFrom, Shape shape, boolean creatures, List<String> combo, Activation activation) {
    public enum Activation { MAIN, BONUS, JUMP, FOLLOW_UP }
    public enum Shape { SINGLE, SPHERE, LINE }
    public enum Kind { ATTACK, SAVE_AREA, SUMMON, CHANNEL, SPECIAL }

    public MobAction {
        Objects.requireNonNull(id);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(shape);
        Objects.requireNonNull(activation);
        if (activation == Activation.JUMP && (!id.equals("jump") || kind != Kind.SPECIAL || rechargeMin != 1))
            throw new IllegalArgumentException("jump must have an independent once-per-turn charge");
        combo = List.copyOf(combo);
        if (combo.size() > 20 || saveFrom < 0 || saveFrom > damage.size()
                || (saveAbility == null) != (saveDc == 0)) throw new IllegalArgumentException("mob action components");
        damage = List.copyOf(damage);
        if (!id.matches("[a-z0-9_./-]{1,100}")) throw new IllegalArgumentException("mob action id");
        if (!Double.isFinite(reach) || !Double.isFinite(range) || !Double.isFinite(radius)
            || !Double.isFinite(longRange) || longRange < 0 || longRange > 512 || longRange > 0 && longRange < range
            || attackBonus < -20 || attackBonus > 50 || reach < 0 || reach > 64
            || range < 0 || range > 512 || saveDc < 0 || saveDc > 40
            || durationRounds < 0 || durationRounds > 10_000 || radius < 0 || radius > 64
            || rechargeMin < 0 || rechargeMin > 6 || summonCount < 0 || summonCount > 64)
            throw new IllegalArgumentException("mob action bounds");
        if (damage.size() > 8) throw new IllegalArgumentException("mob action damage components");
        if (condition != null && (condition.isBlank() || condition.length() > 128))
            throw new IllegalArgumentException("mob action condition");
        if (summonId != null && (summonId.isBlank() || summonId.length() > 128))
            throw new IllegalArgumentException("mob action summon");
    }

    public double maximumRange() {
        return longRange > 0 ? longRange : range > 0 ? range : reach > 0 ? reach : 1;
    }

    public String rechargeKey() { return "dndturn:recharge/" + id; }
}

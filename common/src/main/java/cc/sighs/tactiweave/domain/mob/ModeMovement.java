package cc.sighs.tactiweave.domain.mob;

import java.math.BigInteger;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Bound speeds and confirmed movement ticks for a single turn. */
public record ModeMovement(Map<MovementMode, Integer> speeds, Map<MovementMode, Integer> spent,
                           MovementMode mode, int turns) {
    public ModeMovement {
        speeds = Map.copyOf(speeds);
        spent = Map.copyOf(spent);
        Objects.requireNonNull(mode);
        if (turns < 1 || turns > 65 || speeds.values().stream().anyMatch(s -> s < 0 || s > 10000))
            throw new IllegalArgumentException("movement allowance");
        for (var entry : spent.entrySet())
            if (entry.getValue() <= 0 || speeds.getOrDefault(entry.getKey(), 0) <= 0)
                throw new IllegalArgumentException("movement charge");
        if (available(speeds, spent, turns).signum() < 0) throw new IllegalArgumentException("movement overdrawn");
    }

    // Each positive speed divides this denominator exactly. Four modes of speed 10,000 already exceed int.
    private static BigInteger denominator(Map<MovementMode, Integer> speeds) {
        BigInteger result = BigInteger.ONE;
        for (int speed : speeds.values()) if (speed > 0) {
            var s = BigInteger.valueOf(speed);
            result = result.divide(result.gcd(s)).multiply(s);
        }
        return result;
    }

    private static BigInteger available(Map<MovementMode, Integer> speeds, Map<MovementMode, Integer> spent, int turns) {
        var unit = denominator(speeds);
        var left = unit.multiply(BigInteger.valueOf(turns));
        for (var entry : spent.entrySet()) left = left.subtract(unit.divide(BigInteger.valueOf(speeds.get(entry.getKey())))
                .multiply(BigInteger.valueOf(entry.getValue())));
        return left;
    }

    public int speed() { return speeds.getOrDefault(mode, 0); }
    public int remaining() {
        return available(speeds, spent, turns).multiply(BigInteger.valueOf(speed())).divide(denominator(speeds)).intValueExact();
    }
    public ModeMovement select(MovementMode next) {
        return mode == next ? this : new ModeMovement(speeds, spent, next, turns);
    }
    public ModeMovement spend(int ticks) {
        if (ticks == 0) return this;
        if (ticks < 0 || ticks > remaining()) throw new IllegalArgumentException("invalid movement charge");
        var next = new EnumMap<MovementMode, Integer>(MovementMode.class);
        next.putAll(spent);
        next.merge(mode, ticks, Math::addExact);
        return new ModeMovement(speeds, next, mode, turns);
    }
    public ModeMovement reset() { return new ModeMovement(speeds, Map.of(), mode, 1); }
    public ModeMovement dash() { return new ModeMovement(speeds, spent, mode, turns + 1); }
}

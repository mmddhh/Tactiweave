package cc.sighs.tactiweave.domain.encounter;

import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.Set;

/** Immutable per-turn grants and the ability IDs eligible to share one action. */
public record TurnAllowance(int actions, int reactions, int bonusActions, int steps, Set<String> stepAbilities) {
    public static final TurnAllowance LEGACY = new TurnAllowance(1, 1, 0, 1, Set.of());
    public static final TurnAllowance EMPTY = new TurnAllowance(0, 0, 0, 1, Set.of());
    public TurnAllowance {
        stepAbilities = Set.copyOf(stepAbilities);
        if (actions < 0 || actions > 64 || reactions < 0 || reactions > 64 || bonusActions < 0 || bonusActions > 64
                || steps < 1 || steps > 64 || stepAbilities.size() > 128)
            throw new IllegalArgumentException("invalid turn allowance");
        stepAbilities.forEach(FactKey::requireId);
    }
    public TurnAllowance withSteps(int count) {
        return new TurnAllowance(actions, reactions, bonusActions, count, stepAbilities);
    }
}

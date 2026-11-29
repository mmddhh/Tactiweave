package cc.sighs.tactiweave.domain.encounter;

import java.util.*;

/** Detached immutable encounter read value. */
public record MemberView(UUID id, int initiative, int tieBreak, int movementTicks, boolean action,
                         boolean reaction, boolean dodging, boolean disengaged, long eligibleRound, ActionEconomy.Balance balance) {
    public MemberView(UUID id, int initiative, int tieBreak, int movementTicks, boolean action, boolean reaction,
                      boolean dodging, boolean disengaged, long eligibleRound) {
        this(id, initiative, tieBreak, movementTicks, action, reaction, dodging, disengaged, eligibleRound, null);
    }
    public boolean canStart(String ability) {
        return action || balance != null && balance.stepsLeft() > 0 && balance.allowance().stepAbilities().contains(ability);
    }
}

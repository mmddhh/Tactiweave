package cc.sighs.dndturn.domain.encounter;

/** Resources are spent at one operation boundary, never by a client callback. */
public final class ActionEconomy {
    private int movementTicks;
    private int initialGrant;
    private int dashGrant;
    private java.util.UUID dashOperation;

    public record MovementGrant(int initial, int dash, java.util.UUID operation, int spent) {
        public MovementGrant {
            if (initial < 0 || dash < 0 || spent < 0 || (long) initial + dash > Integer.MAX_VALUE
                    || spent > initial + dash || operation == null && dash != 0)
                throw new IllegalArgumentException("invalid movement grant");
        }
    }

    MovementGrant grant() {
        return new MovementGrant(initialGrant, dashGrant, dashOperation, initialGrant + dashGrant - movementTicks);
    }
    private boolean action = true;
    private boolean bonus;
    private boolean reaction = true;

    public ActionEconomy(int movementTicks) { reset(movementTicks); }

    public void reset(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("negative movement");
        initialGrant = movementTicks = ticks;
        dashGrant = 0;
        dashOperation = null;
        action = true;
        bonus = true;
        reaction = true;
    }

    public int movementTicks() { return movementTicks; }
    public boolean hasAction() { return action; }
    public boolean hasBonus() { return bonus; }

    boolean available(cc.sighs.dndturn.domain.ability.ActionCost cost) {
        return switch (cost.resource()) {
            case ACTION -> action;
            case BONUS -> bonus;
            case REACTION -> reaction;
            case MOVEMENT, FREE -> true;
        };
    }

    void spend(cc.sighs.dndturn.domain.ability.ActionCost cost) {
        if (!available(cost)) throw new IllegalStateException("unavailable action resource");
        switch (cost.resource()) {
            case ACTION -> spendAction();
            case BONUS -> bonus = false;
            case REACTION -> spendReaction();
            case MOVEMENT, FREE -> throw new IllegalArgumentException("not an action resource");
        }
    }

    public boolean hasReaction() { return reaction; }

    public boolean spendMovement(int actualTicks) {
        if (actualTicks < 0 || actualTicks > movementTicks) return false;
        movementTicks -= actualTicks;
        return true;
    }

    void applyPenalty(int ticks) {
        if (ticks < 0 || ticks > movementTicks) throw new IllegalArgumentException("movement penalty");
        initialGrant -= ticks;
        movementTicks -= ticks;
    }

    void grantDash(java.util.UUID operation, int ticks) {
        if (action || dashOperation != null || ticks < 0) throw new IllegalStateException("unpaid or duplicate dash");
        Math.addExact(initialGrant, ticks);
        dashOperation = java.util.Objects.requireNonNull(operation);
        dashGrant = ticks;
        movementTicks += ticks;
    }

    void restoreMovement(int remaining, MovementGrant grant) {
        if (grant == null || grant.initial() > initialGrant || grant.dash() > initialGrant
                || remaining != grant.initial() + grant.dash() - grant.spent()
                || grant.operation() != null && action)
            throw new IllegalArgumentException("invalid movement evidence");
        initialGrant = grant.initial();
        dashGrant = grant.dash();
        dashOperation = grant.operation();
        movementTicks = remaining;
    }

    public boolean spendAction() {
        if (!action) return false;
        action = false;
        return true;
    }

    /** Return a spent action after an interrupted sustained use; never stacks above one. */
    public boolean refundAction() {
        if (action) return false;
        action = true;
        return true;
    }

    public boolean spendReaction() {
        if (!reaction) return false;
        reaction = false;
        return true;
    }
}

package cc.sighs.tactiweave.domain.encounter;

/** Resources are spent at one operation boundary, never by a client callback. */
public final class ActionEconomy {
    private int movementTicks;
    private final TurnAllowance allowance;
    private int actions, reactions, bonusActions, stepsLeft;
    private final java.util.Set<String> usedThisTurn = new java.util.HashSet<>();

    public record Sequence(java.util.UUID action, java.util.List<java.util.UUID> steps) {
        public Sequence {
            java.util.Objects.requireNonNull(action);
            steps = java.util.List.copyOf(steps);
            if (steps.isEmpty() || steps.size() > 64 || !action.equals(steps.get(0))
                    || java.util.Set.copyOf(steps).size() != steps.size()) throw new IllegalArgumentException("invalid action steps");
        }
    }
    private Sequence sequence;
    public record Balance(TurnAllowance allowance, int actions, int reactions, int bonusActions, int stepsLeft, java.util.Set<String> usedThisTurn, Sequence sequence) {
        public Balance {
            java.util.Objects.requireNonNull(allowance);
            usedThisTurn = usedThisTurn == null ? java.util.Set.of() : java.util.Set.copyOf(usedThisTurn);
            if (stepsLeft > 0 && (sequence == null || stepsLeft + sequence.steps().size() != allowance.steps()))
                throw new IllegalArgumentException("unbound continuation");
            if (usedThisTurn.size() > 128) throw new IllegalArgumentException("feature use limit");
            if (actions < 0 || actions > 64 || reactions < 0 || reactions > 64 || bonusActions < 0
                    || bonusActions > 64 || stepsLeft < 0 || stepsLeft >= allowance.steps())
                throw new IllegalArgumentException("invalid remaining turn allowance");
        }
    }

    public ActionEconomy(int movementTicks) { this(movementTicks, TurnAllowance.LEGACY); }
    public ActionEconomy(int movementTicks, TurnAllowance allowance) {
        this.allowance = java.util.Objects.requireNonNull(allowance);
        reset(movementTicks);
    }

    public Balance balance() { return new Balance(allowance, actions, reactions, bonusActions, stepsLeft, usedThisTurn, sequence); }
    void restore(Balance value) {
        if (!allowance.equals(value.allowance())) throw new IllegalArgumentException("allowance changed");
        actions = value.actions(); reactions = value.reactions(); bonusActions = value.bonusActions(); stepsLeft = value.stepsLeft(); sequence = value.sequence();
        usedThisTurn.clear(); usedThisTurn.addAll(value.usedThisTurn());
    }
    public boolean canStart(String ability) { return actions > 0 || canContinue(ability); }
    private boolean canContinue(String ability) {
        return stepsLeft > 0 && ability != null && allowance.stepAbilities().contains(ability);
    }
    public boolean spendStep(String ability, java.util.UUID operation) {
        if (canContinue(ability)) {
            var steps = new java.util.ArrayList<>(sequence.steps());
            steps.add(operation);
            sequence = new Sequence(sequence.action(), steps);
            stepsLeft--;
            return true;
        }
        if (!spendAction()) return false;
        if (ability != null && allowance.stepAbilities().contains(ability)) {
            sequence = new Sequence(operation, java.util.List.of(operation));
            stepsLeft = allowance.steps() - 1;
        }
        return true;
    }
    boolean hasBonus() { return bonusActions > 0; }
    boolean used(String id) { return usedThisTurn.contains(id); }
    void markUsed(String id) { usedThisTurn.add(id); }
    public boolean addAction() { if (actions == 64) return false; actions++; return true; }
    public boolean spendBonus() { if (bonusActions == 0) return false; bonusActions--; return true; }

    public void reset(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("negative movement");
        movementTicks = ticks;
        usedThisTurn.clear(); sequence = null;
        actions = allowance.actions(); reactions = allowance.reactions(); bonusActions = allowance.bonusActions(); stepsLeft = 0;
    }

    void resetWithOpeningDebt(int movement) {
        var opening = sequence;
        int remaining = stepsLeft;
        reset(movement);
        spendAction();
        sequence = opening;
        stepsLeft = remaining;
    }

    public int movementTicks() { return movementTicks; }
    public boolean hasAction() { return actions > 0; }
    public boolean hasReaction() { return reactions > 0; }

    public boolean spendMovement(int actualTicks) {
        if (actualTicks < 0 || actualTicks > movementTicks) return false;
        movementTicks -= actualTicks;
        return true;
    }

    public void addMovement(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("negative movement");
        movementTicks = Math.addExact(movementTicks, ticks);
    }

    /** Restore the remaining movement of a persisted member without changing its turn budget. */
    public void restoreMovement(int ticks) {
        if (ticks < 0 || ticks > movementTicks) throw new IllegalArgumentException("invalid remaining movement");
        movementTicks = ticks;
    }

    public boolean spendAction() {
        if (actions == 0) return false;
        actions--;
        return true;
    }

    /** Return a spent action after an interrupted sustained use; never stacks above one. */
    public boolean refundAction() {
        if (actions >= allowance.actions()) return false;
        actions++;
        return true;
    }

    public boolean spendReaction() {
        if (reactions == 0) return false;
        reactions--;
        return true;
    }
}

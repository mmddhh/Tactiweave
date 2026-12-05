package cc.sighs.tactiweave.domain.encounter;

import cc.sighs.tactiweave.domain.ability.ActionCost;

/** Resources are spent at one operation boundary, never by a client callback. */
public final class ActionEconomy {
    private int movementTicks;
    private cc.sighs.tactiweave.domain.mob.ModeMovement modes;

    cc.sighs.tactiweave.domain.mob.ModeMovement modes() { return modes; }
    void bind(cc.sighs.tactiweave.domain.mob.ModeMovement value) { modes = value; }
    int speed(int base) { return modes == null ? base : modes.speed(); }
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
    public enum Spent { ACTION, STEP, BONUS, REACTION }
    public record Debit(java.util.UUID operation, Spent spent, Sequence previous, int stepsBefore) {
        public Debit {
            java.util.Objects.requireNonNull(operation);
            java.util.Objects.requireNonNull(spent);
            if (stepsBefore < 0 || stepsBefore >= 64 || stepsBefore > 0 && previous == null)
                throw new IllegalArgumentException("invalid step debit");
        }
    }
    private Debit interruptible;
    private ActionCost.Resource openingResource;
    private java.util.UUID openingOperation;
    public record Balance(TurnAllowance allowance, int actions, int reactions, int bonusActions, int stepsLeft, java.util.Set<String> usedThisTurn, Sequence sequence, Debit interruptible, ActionCost.Resource openingResource, java.util.UUID openingOperation) {
        public Balance(TurnAllowance allowance, int actions, int reactions, int bonusActions, int stepsLeft,
                       java.util.Set<String> usedThisTurn, Sequence sequence) {
            this(allowance, actions, reactions, bonusActions, stepsLeft, usedThisTurn, sequence, null, null, null);
        }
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

    public Balance balance() { return new Balance(allowance, actions, reactions, bonusActions, stepsLeft, usedThisTurn, sequence, interruptible, openingResource, openingOperation); }
    void restore(Balance value) {
        if (!allowance.equals(value.allowance())) throw new IllegalArgumentException("allowance changed");
        actions = value.actions(); reactions = value.reactions(); bonusActions = value.bonusActions(); stepsLeft = value.stepsLeft(); sequence = value.sequence();
        usedThisTurn.clear(); usedThisTurn.addAll(value.usedThisTurn());
        interruptible = value.interruptible();
        openingResource = value.openingResource();
        openingOperation = value.openingOperation();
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
    boolean spendAbilityCost(cc.sighs.tactiweave.domain.ability.ActionCost cost, String sequenceAbility, java.util.UUID operation) {
        return switch (cost.resource()) {
            case ACTION -> spendStep(sequenceAbility, operation);
            case REACTION -> spendReaction();
            case BONUS -> spendBonus();
            default -> throw new IllegalArgumentException("not a discrete ability cost");
        };
    }
    boolean used(String id) { return usedThisTurn.contains(id); }
    void markUsed(String id) { usedThisTurn.add(id); }
    public boolean addAction() { if (actions == 64) return false; actions++; return true; }
    public boolean spendBonus() { if (bonusActions == 0) return false; bonusActions--; return true; }

    public void reset(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("negative movement");
        movementTicks = ticks;
        if (modes != null) modes = modes.reset();
        usedThisTurn.clear(); sequence = null; interruptible = null;
        openingCost(null, null);
        actions = allowance.actions(); reactions = allowance.reactions(); bonusActions = allowance.bonusActions(); stepsLeft = 0;
    }

    void openingCost(ActionCost.Resource resource, java.util.UUID operation) {
        openingResource = resource;
        openingOperation = operation;
    }
    boolean clearOpeningCost(java.util.UUID operation) {
        if (!operation.equals(openingOperation)) return false;
        openingCost(null, null);
        return true;
    }
    void resetWithOpeningDebt(int movement) {
        var opening = sequence;
        int remaining = stepsLeft;
        var resource = openingResource == null ? ActionCost.Resource.ACTION : openingResource;
        reset(movement);
        switch (resource) {
            case ACTION -> spendAction();
            case BONUS -> spendBonus();
            case REACTION -> spendReaction();
            default -> { }
        }
        sequence = opening;
        stepsLeft = remaining;
    }

    public int movementTicks() { return modes == null ? movementTicks : modes.remaining(); }
    public boolean hasAction() { return actions > 0; }
    public boolean hasReaction() { return reactions > 0; }

    public boolean spendMovement(int actualTicks) {
        if (actualTicks < 0 || actualTicks > movementTicks()) return false;
        if (modes == null) movementTicks -= actualTicks;
        else modes = modes.spend(actualTicks);
        return true;
    }

    public void addMovement(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("negative movement");
        if (modes == null) movementTicks = Math.addExact(movementTicks, ticks);
        else modes = modes.dash();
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

    boolean spendManualCost(cc.sighs.tactiweave.domain.ability.ActionCost cost, String ability, java.util.UUID operation) {
        Spent spent = switch (cost.resource()) {
            case ACTION -> canContinue(ability) ? Spent.STEP : Spent.ACTION;
            case BONUS -> Spent.BONUS;
            case REACTION -> Spent.REACTION;
            default -> throw new IllegalArgumentException("not a discrete ability cost");
        };
        var debit = new Debit(operation, spent, sequence, stepsLeft);
        if (!spendAbilityCost(cost, ability, operation)) return false;
        interruptible = debit;
        return true;
    }

    boolean refund(java.util.UUID operation) {
        var debit = interruptible;
        if (debit == null || !debit.operation().equals(operation)) return false;
        switch (debit.spent()) {
            case ACTION -> { if (!addAction()) return false; }
            case BONUS -> bonusActions++;
            case REACTION -> reactions++;
            case STEP -> { }
        }
        if (sequence != null && sequence.steps().get(sequence.steps().size() - 1).equals(operation)) {
            sequence = debit.previous();
            stepsLeft = debit.stepsBefore();
        }
        interruptible = null;
        return true;
    }

    public boolean spendReaction() {
        if (reactions == 0) return false;
        reactions--;
        return true;
    }
}

package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.ability.*;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.character.CharacterResources;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** Self features use the same discovery and legal execution path as an ordinary action. */
final class ClassFeatures extends MinecraftAbilityAdapter {
    private final String pool;
    private final TurnBenefit benefit;
    private final boolean healing;
    private ClassFeatures(String name, String label, String pool, ActionCost actionCost, TurnBenefit benefit, boolean healing) {
        super(new AbilityDefinition("twclassical:" + name, 1, label, ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.MANUAL, actionCost,
                RuleFacts.AVAILABILITY, "twclassical:" + name, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
                AbilityDefinition.Learning.UNAVAILABLE));
        this.pool = "twclassical:" + pool;
        this.benefit = benefit;
        this.healing = healing;
    }
    static void register() {
        register(new ClassFeatures("action_surge", "Action Surge", "action_surge", ActionCost.FREE,
                new TurnBenefit(true, false, false, true), false));
        register(new ClassFeatures("second_wind", "Second Wind", "second_wind", ActionCost.BONUS,
                new TurnBenefit(false, false, false, false), true));
        register(new ClassFeatures("patient_defense", "Patient Defense", "focus", ActionCost.BONUS,
                new TurnBenefit(false, true, true, false), false));
    }
    private static void register(ClassFeatures feature) {
        AbilityExecutors.register(feature.definition(), feature, feature);
    }
    @Override public TurnBenefit turnBenefit() { return benefit; }
    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
        if (!(actor.body() instanceof ServerPlayer player) || hand != null) return null;
        var resource = new CharacterResources(player).pools().get(pool);
        return resource == null ? null : GrantEvidence.intrinsic(id(), version(), actor.id(), actor.instance());
    }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
        if (!(actor.body() instanceof ServerPlayer player)) return "player class required";
        var resource = new CharacterResources(player).pools().get(pool);
        if (resource == null || resource.available() < 1) return "class resource exhausted";
        var member = state.members().get(actor.id());
        if (member == null || benefit.oncePerTurn() && member.balance().usedThisTurn().contains(id()))
            return "feature unavailable this turn";
        return null;
    }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) {
        return intent.target().kind() == ActionIntent.TargetKind.SELF;
    }
    public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        var player = actor.requirePlayer();
        var resources = new CharacterResources(player);
        var reservation = resources.reserve(Map.of(pool, 1));
        try {
            actions.beginStep(player, execution);
            actions.acceptTurnBenefit(execution);
        } catch (RuntimeException failure) {
            resources.settle(reservation, false);
            throw failure;
        }
        resources.settle(reservation, true);
        if (healing) player.heal(1 + player.getRandom().nextInt(10) + actor.state().persistent().character().progression().level());
        actions.finishAction(player, execution, OperationRecord.Outcome.COMPLETED, label());
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("instantaneous class feature already resolved");
    }
}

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
    static final String CHAMPION_RALLY = "twclassical:champion_rally";
    private final String pool;
    private final TurnBenefit benefit;
    private final boolean healing;
    private ClassFeatures(String name, String label, String pool, ActionCost actionCost, TurnBenefit benefit, boolean healing) {
        super(new AbilityDefinition("twclassical:" + name, 1, label, ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.MANUAL, actionCost,
                RuleFacts.AVAILABILITY, "twclassical:" + name, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
                AbilityDefinition.Learning.IMMEDIATE));
        this.pool = "twclassical:" + pool;
        this.benefit = benefit;
        this.healing = healing;
    }
    static void register() {
        var health = cc.sighs.tactiweave.domain.fact.ActorFacts.HEALTH;
        var maxHealth = cc.sighs.tactiweave.domain.fact.ActorFacts.MAX_HEALTH;
        var reads = new cc.sighs.tactiweave.domain.fact.ReadContract(Set.of(RuleFacts.SOURCE_VALID, health, maxHealth));
        var rally = new AbilityDefinition(CHAMPION_RALLY, 1, "Champion's Rally", ActionIntent.Capability.USE_ITEM,
            Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.TRIGGERED, ActionCost.FREE, reads,
            CHAMPION_RALLY, AbilityDefinition.TargetPolicy.NATIVE_INTERACTION, AbilityDefinition.Learning.IMMEDIATE);
        cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry.registerActorEffect(rally,
            new ActivationSpec(AbilityDefinition.Activation.TRIGGERED, ActivationSpec.Event.TURN_START, null, 0),
            input -> input.facts().read(reads, health) * 2 < input.facts().read(reads, maxHealth)
                ? java.util.List.of(new cc.sighs.tactiweave.domain.actor.ActorStates.RecoverPools(Map.of("twclassical:second_wind", 1)))
                : java.util.List.of());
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
    @Override public boolean supportsPersistentSource() { return true; }
    @Override public boolean discoversNativeSources() { return false; }
    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) {
        return null;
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
        actions.acceptWithResources(player, execution, Map.of(pool, 1));
        if (healing) actions.finishHealing(player, execution, player, java.util.List.of(1 + player.getRandom().nextInt(10)),
            actor.state().persistent().character().progression().level());
        else actions.finishAction(player, execution, OperationRecord.Outcome.COMPLETED, label());
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("instantaneous class feature already resolved");
    }
}

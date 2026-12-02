package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.ability.*;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.domain.mob.DamageType;
import cc.sighs.tactiweave.domain.mob.DefenseProfile;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.character.SaveService;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

final class SacredFlame extends MinecraftAbilityAdapter {
    static final String ID = "twclassical:sacred_flame";
    private static final int RANGE = 12;
    SacredFlame() {
        super(new AbilityDefinition(ID, 1, "Sacred Flame", ActionIntent.Capability.USE_ITEM, Set.of(ActionIntent.TargetKind.ENTITY),
            AbilityDefinition.Activation.MANUAL, ActionCost.USE, RuleFacts.AVAILABILITY, ID,
            AbilityDefinition.TargetPolicy.NON_PLAYER_LIVING_MEMBER, AbilityDefinition.Learning.IMMEDIATE));
    }
    public boolean supportsPersistentSource() { return true; }
    public boolean discoversNativeSources() { return false; }
    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return null; }
    public int approachRadius() { return RANGE; }
    public ActionProtocol.EntityGeometry entityGeometry(LiveActorContext actor) { return new ActionProtocol.EntityGeometry(RANGE, 0, true); }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
        return state.members().containsKey(intent.target().entity()) ? null : "living encounter target required";
    }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) {
        return actor.level().getEntity(intent.target().entity()) instanceof LivingEntity target && target.isAlive()
            && HealingWord.inSight(actor, feet, target, RANGE);
    }
    public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        actions.worldOutcome(() -> cast(actions, actor, execution));
    }
    private void cast(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        var root = execution.snapshot();
        var service = ServerRuntime.encounters(actor.level().getServer());
        var content = service.contentCache().find(root.encounterId());
        var caster = content.require(actor.id()).character();
        if (!(actor.level().getEntity(root.intent().target().entity()) instanceof LivingEntity target)
                || !service.state(root.encounterId()).members().containsKey(target.getUUID())
                || !canExecute(actor, root.intent(), actor.body().position())) throw new IllegalStateException("target changed");
        actions.beginStep(actor.body(), execution);
        actions.accept(actor.body(), execution, label());
        var random = service.combat().random(root.encounterId());
        var save = SaveService.roll(target, Ability.DEX, 8 + caster.progression().proficiencyBonus() + caster.modifier(Ability.WIS), ID, content, random, execution.actionOperation());
        var dice = new ArrayList<Integer>();
        dice.add(save.die());
        int level = caster.progression().level();
        int count = 1 + (level >= 5 ? 1 : 0) + (level >= 11 ? 1 : 0) + (level >= 17 ? 1 : 0);
        int rolled = 0;
        for (int i = 0; i < count; i++) { int die = 1 + random.nextInt(8); rolled += die; dice.add(die); }
        var catalog = content.contentFor(target.getUUID());
        var id = content.require(target.getUUID()).definitionId();
        if (!catalog.mobs().containsKey(id)) id = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString();
        var mob = catalog.mobOrFallback(id);
        var defense = new DefenseProfile(mob.resistances(), mob.immunities(), mob.vulnerabilities());
        int afterSave = save.success() ? 0 : rolled;
        var result = actions.numericalStep(actor.body(), execution, target, "sacred_flame", "minecraft:magic", "dndturn:radiant",
            actor.body().position(), RANGE, dice, save.bonus(), save.dc(), save.success(), rolled, afterSave, defense.apply(DamageType.RADIANT, afterSave));
        actions.finishAction(actor.body(), execution, result.outcome(), label());
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("instantaneous spell already resolved");
    }
}

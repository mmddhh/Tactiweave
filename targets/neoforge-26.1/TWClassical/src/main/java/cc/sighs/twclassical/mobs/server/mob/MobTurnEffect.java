package cc.sighs.twclassical.mobs.server.mob;

import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.effect.EffectDefinition;
import cc.sighs.tactiweave.domain.effect.EffectInstance;
import cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** A content-owned timer advanced by the existing actor turn clock. */
public record MobTurnEffect(EffectDefinition definition) {
    public MobTurnEffect(String id) {
        this(new EffectDefinition(id, 1, EffectDefinition.Clock.TURN_START, EffectDefinition.Stacking.REJECT,
            1, false, true, List.of(), List.of(), Set.of(), EffectDefinition.InstancePolicy.SINGLE_PER_TARGET,
            EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.KEEP));
    }

    public void register() { AbilityAdapterRegistry.effects().register(definition); }

    public EffectInstance find(LiveActorContext actor) {
        return ServerRuntime.encounters(actor.level().getServer()).actorStates().state(actor.id())
            .runtime().effects().values().stream().filter(e -> e.definition().id().equals(definition.id())).findFirst().orElse(null);
    }

    public void apply(LiveActorContext actor, UUID cause, String ability, EffectInstance.TargetBinding target, int turns) {
        var states = ServerRuntime.encounters(actor.level().getServer()).actorStates();
        var revision = states.state(actor.id()).revision();
        var operation = UUID.nameUUIDFromBytes((cause + "/" + definition.id()).getBytes(StandardCharsets.UTF_8));
        var instance = new EffectInstance(operation, cause, definition, 1, turns, revision + 1,
            1, actor.id(), ability, revision + 1, target);
        states.command(actor, new ActorStates.Command(operation, actor.id(), revision,
            List.of(new ActorStates.Apply(instance)), cause));
    }

    public void remove(LiveActorContext actor, UUID cause, EffectInstance instance) {
        var states = ServerRuntime.encounters(actor.level().getServer()).actorStates();
        var operation = UUID.nameUUIDFromBytes((cause + "/remove/" + instance.id()).getBytes(StandardCharsets.UTF_8));
        states.command(actor, new ActorStates.Command(operation, actor.id(), states.state(actor.id()).revision(),
            List.of(new ActorStates.Remove(instance.id())), cause));
    }
}

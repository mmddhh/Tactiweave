package cc.sighs.tactiweave.platform.bootstrap;
import cc.sighs.tactiweave.platform.server.action.AbilityExecutors;

import cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.tactiweave.platform.server.actor.ActorDefinitions;
import cc.sighs.tactiweave.platform.server.actor.ActorLifecycleAdapters;
import cc.sighs.tactiweave.platform.server.fact.MinecraftFactProviders;
import cc.sighs.tactiweave.platform.server.effect.GroupEffects;
import cc.sighs.tactiweave.platform.server.damage.RangedAdapters;
import cc.sighs.tactiweave.platform.server.world.WorldOutcomeHooks;
import cc.sighs.tactiweave.platform.server.world.CloudOrigins;
import java.util.ArrayList;

/**
 * Register builtins and extensions during mod construction or common setup (including its queued work).
 * Load-complete queued work closes all registration before any server starts. Do not register at load complete.
 * Executors are bound to definition IDs; their executor ID is checked metadata, not a shared lookup key.
 */
public final class RegistrationLifecycle {
    private RegistrationLifecycle() {}
    public static synchronized void freeze() {
        cc.sighs.tactiweave.platform.server.character.CharacterContentLoader.freezeEquipment();
        AbilityExecutors.validate();
        cc.sighs.tactiweave.platform.server.entity.MinecraftProjectiles.freeze();
        WorldOutcomeHooks.freeze();
        cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.freeze();
        CloudOrigins.freeze();
        var modifiers = new ArrayList<>(AbilityAdapterRegistry.continuous().registeredModifiers());
        AbilityAdapterRegistry.effects().definitions().forEach(value -> modifiers.addAll(value.modifiers()));
        for (var modifier : modifiers) if (MinecraftFactProviders.owns(modifier.stat().fact()))
            throw new IllegalArgumentException("rule modifiers cannot overwrite native-owned facts");
        AbilityAdapterRegistry.continuous().freeze(AbilityAdapterRegistry.definitions()); AbilityAdapterRegistry.effects().freeze(AbilityAdapterRegistry.definitions()); 
        AbilityAdapterRegistry.inspection().freeze(); AbilityAdapterRegistry.equipmentEffects().freeze(); GroupEffects.freeze(); RangedAdapters.freeze();
        MinecraftFactProviders.freeze(); ActorDefinitions.freeze(); ActorLifecycleAdapters.freeze(); AbilityAdapterRegistry.activations().freeze();
        AbilityAdapterRegistry.freeze();
        cc.sighs.tactiweave.platform.server.action.AbilityExecutors.freeze();
        cc.sighs.tactiweave.platform.server.ai.MobTurnStrategies.freeze();
        cc.sighs.tactiweave.platform.server.damage.MeleeAdapters.server().freeze();
        cc.sighs.tactiweave.platform.server.damage.BodyTargets.freeze();
        cc.sighs.tactiweave.platform.server.ability.NativeObservations.REGISTRY.freeze();
    }
}

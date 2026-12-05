package cc.sighs.tactiweave.platform.server.actor;
import cc.sighs.tactiweave.platform.server.fact.MinecraftFactProviders;

import cc.sighs.tactiweave.domain.actor.ActorDefinition;
import cc.sighs.tactiweave.domain.fact.FactKey;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;

/** Native matching is confined to this capture boundary. Equal priorities are conflicts. */
public final class ActorDefinitions {
    public interface Provider {
        String id();
        int priority();
        boolean matches(LiveActorContext actor);
        ActorDefinition definition(LiveActorContext actor);
    }
    private static final Map<String, Provider> providers = new LinkedHashMap<>();
    private static boolean frozen;
    private ActorDefinitions() {}
    public static synchronized void register(Provider provider) {
        Objects.requireNonNull(provider); FactKey.requireId(provider.id());
        if (frozen || providers.size() >= 128 || providers.containsKey(provider.id()))
            throw new IllegalStateException("actor definition registration conflict or closed");
        providers.put(provider.id(), provider);
    }
    public static synchronized void freeze() { frozen = true; }
    public static boolean hasProviders() { return !providers.isEmpty(); }
    public static ActorDefinition capture(LiveActorContext actor) {
        actor.verifyCurrent(); Provider selected = null; boolean conflict = false;
        for (var candidate : providers.values()) if (candidate.matches(actor)) {
            if (selected == null || candidate.priority() > selected.priority()) { selected = candidate; conflict = false; }
            else if (candidate.priority() == selected.priority()) conflict = true;
        }
        if (conflict) throw new IllegalStateException("ambiguous actor definition");
        ActorDefinition definition;
        if (selected != null) {
            definition = Objects.requireNonNull(selected.definition(actor));
            if (definition.defaults().keys().stream().anyMatch(MinecraftFactProviders::owns))
                throw new IllegalArgumentException("actor definition cannot replace native-owned facts");
        } else definition = new ActorDefinition(BuiltInRegistries.ENTITY_TYPE.getKey(actor.body().getType()).toString(),
                Set.of(), new FactSlice(Map.of(), Map.of()), List.of(), ActorDefinition.Classification.unspecified(), Map.of());
        if (!(actor.body() instanceof net.minecraft.world.entity.Mob)) return definition;
        var species = mob(actor);
        if (species == null || species.behaviors().isEmpty()) return definition;
        return new ActorDefinition(definition.id(), definition.groups(), definition.defaults(), definition.intrinsicGrants(),
                definition.classification(), definition.resources(), species.behaviors());
    }

    public static cc.sighs.tactiweave.domain.mob.MobDefinition mob(LiveActorContext actor) {
        String type = BuiltInRegistries.ENTITY_TYPE.getKey(actor.body().getType()).toString();
        if (actor.admissionCatalog() != null) return actor.admissionCatalog().mobs().get(type);
        var server = actor.level().getServer();
        var runtime = cc.sighs.tactiweave.platform.server.runtime.ServerRuntime.existingEncounter(server);
        var encounter = runtime == null ? null : runtime.encounterOf(actor.id());
        var catalog = encounter == null ? cc.sighs.tactiweave.platform.server.runtime.ServerRuntime.content(server).current()
                : Objects.requireNonNull(runtime.contentCache().find(encounter)).contentFor(actor.id());
        return catalog.mobs().get(type);
    }
}
